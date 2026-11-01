package com.mediaguardian.feature.media.common

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.common.model.toDeletableEntry
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.data.repository.TrashResult
import com.mediaguardian.core.storage.delete.ConfirmationKind
import com.mediaguardian.core.storage.delete.ConfirmationQueue
import com.mediaguardian.core.storage.delete.PendingConfirmation
import com.mediaguardian.core.storage.delete.TrashIntentFactory

/** A sweep step is done: this is what to tell the user, and the dialog the UI must still launch. */
data class Sweep(val message: String, val pending: PendingConfirmation?)

/**
 * The delete path shared by every media screen, because the ordering rules are not obvious: a row is
 * recorded before the system dialog runs, one dialog covers at most a batch of URIs, and a decline
 * has to roll back both the page the user refused and the pages they never reached.
 */
class MediaSweeper(
    private val trash: TrashRepository,
    intentFactory: TrashIntentFactory,
) {
    private val confirmations = ConfirmationQueue(intentFactory)

    /** Bins the given rows. A row with no filesystem path is reported rather than silently skipped. */
    suspend fun bin(refs: List<MediaRef>, originLabel: String): Sweep {
        val nodes = refs.mapNotNull(MediaRef::toDeletableEntry)
        val missing = refs.size - nodes.size
        if (nodes.isEmpty()) {
            val message = if (missing > 0) "$missing 项没有可读文件路径，需要所有文件访问权限。" else "没有可删除的项目。"
            return Sweep(message, null)
        }
        val batch = trash.trashMany(nodes, MediaGuardianConfig.NO_SNAPSHOT_ID, originLabel)
        return requestTrash(batch.pendingRows, batch.pendingUris, summarize(batch, missing))
    }

    /** Reuses the queue for rows another repository already staged, such as compressed originals. */
    suspend fun requestTrash(rowIds: List<Long>, uris: List<String>, message: String): Sweep {
        if (uris.isEmpty()) return Sweep(message, null)
        val first = confirmations.schedule(uris, rowIds, ConfirmationKind.TRASH)
        if (first != null) return Sweep(message, first)
        // No system trash on this device, so the rows describing those files must not linger.
        trash.abandonPending(rowIds)
        return Sweep("系统回收站不可用，这些文件仍保留在原位置。", null)
    }

    suspend fun resolve(
        approved: Boolean,
        current: PendingConfirmation,
        acceptedMessage: String = "已放入系统回收站",
        declinedMessage: String = "已取消，未删除任何文件",
    ): Sweep {
        if (approved) {
            trash.confirmationCompleted(current.rowIds)
        } else {
            trash.abandonPending(current.rowIds + confirmations.abandonQueue())
        }
        val next = if (approved) confirmations.next() else null
        return Sweep(
            message = when {
                next != null -> "还有剩余项目要确认"
                approved -> acceptedMessage
                else -> declinedMessage
            },
            pending = next,
        )
    }

    private fun summarize(batch: TrashResult.Batch, missing: Int): String = buildString {
        append("已回收 ${batch.staged} 项")
        if (batch.deleted > 0) append("，直接删除 ${batch.deleted} 项")
        if (batch.pendingUris.isNotEmpty()) append("，${batch.pendingUris.size} 项待系统确认")
        if (missing > 0) append("，$missing 项无文件路径已跳过")
        if (batch.reasons.isNotEmpty()) append("；${batch.reasons.first()}")
    }
}
