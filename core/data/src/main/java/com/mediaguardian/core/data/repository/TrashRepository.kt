package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.TrashEntry
import com.mediaguardian.core.common.model.TrashStrategy
import com.mediaguardian.core.data.db.TrashDao
import com.mediaguardian.core.data.db.TrashItemEntity
import com.mediaguardian.core.data.mapper.TrashState
import com.mediaguardian.core.data.mapper.toDomain
import com.mediaguardian.core.storage.delete.DeletionDecision
import com.mediaguardian.core.storage.delete.DeletionPolicy
import com.mediaguardian.core.storage.delete.TrashCoordinator
import com.mediaguardian.core.storage.delete.TrashOutcome
import com.mediaguardian.core.storage.media.MediaUris
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The four things a delete request can turn into. They are separate cases because the UI owes the
 * user a different promise for each: staged can be restored silently, confirmed needs a dialog,
 * deleted is final, refused has a reason.
 */
sealed interface TrashResult {
    data class Staged(val entry: TrashEntry) : TrashResult

    /** Row ids already recorded as pending, plus the media URIs the UI must confirm. */
    data class NeedsConfirmation(val rowIds: List<Long>, val uris: List<String>) : TrashResult

    data class Deleted(val freedBytes: Long) : TrashResult

    data class Restored(val path: String) : TrashResult

    data class Refused(val reason: String) : TrashResult

    data class Batch(
        val staged: Int,
        val deleted: Int,
        val freedBytes: Long,
        val reasons: List<String>,
        /** Rows recorded but waiting on the system dialog, with the URIs to put in it. */
        val pendingRows: List<Long> = emptyList(),
        val pendingUris: List<String> = emptyList(),
    ) : TrashResult
}

/**
 * Recycle bin. The Room row is written before the bytes move, so a failed operation leaves an
 * honest record rather than an orphaned copy — and a cancelled confirmation leaves no record at all.
 */
@Singleton
class TrashRepository @Inject constructor(
    private val trashDao: TrashDao,
    private val policy: DeletionPolicy,
    private val coordinator: TrashCoordinator,
    private val mediaUris: MediaUris,
    private val index: FileIndexRepository,
) {

    fun observeActive(): Flow<List<TrashEntry>> = trashDao.observeActive().map { it.map(TrashItemEntity::toDomain) }

    fun observeActiveBytes(): Flow<Long> = trashDao.observeActiveBytes()

    /** Only APP_LOCAL_MOVE rows still occupy the device; system-trashed rows do not count twice. */
    fun observeStagedBytes(): Flow<Long> = trashDao.observeActive().map { rows ->
        rows.filter { it.strategy == TrashStrategy.APP_LOCAL_MOVE.name }.sumOf { it.sizeBytes }
    }

    suspend fun trash(node: FileEntry, snapshotId: Long, originLabel: String? = null): TrashResult =
        when (val decision = policy.decide(node.path, node.isDirectory, node.sizeBytes, node.mediaStoreId)) {
            is DeletionDecision.Refused -> TrashResult.Refused(decision.reason)

            is DeletionDecision.HardDelete -> when (coordinator.deleteDirectly(node.path, node.isDirectory)) {
                is TrashOutcome.Purged -> afterDelete(node, snapshotId)
                is TrashOutcome.Failed -> TrashResult.Refused(decision.reason)
                else -> TrashResult.Refused("删除未完成")
            }

            is DeletionDecision.StagedMove -> stageAndRecord(node, snapshotId, originLabel)

            DeletionDecision.SystemTrash -> pendingOrDelete(node, snapshotId, originLabel)
        }

    /**
     * Deletes a treemap selection. Media rows are batched into one confirmation because the system
     * dialog is all-or-nothing; everything else is staged or dropped individually.
     */
    suspend fun trashMany(nodes: List<FileEntry>, snapshotId: Long, originLabel: String? = null): TrashResult.Batch {
        var staged = 0
        var deleted = 0
        var freed = 0L
        val reasons = mutableListOf<String>()
        val pendingRows = mutableListOf<Long>()
        val pendingUris = mutableListOf<String>()

        // Only provider rows can enter the system trash; the rest take the staging path.
        val (media, other) = nodes.partition { it.mediaStoreId != null && policy.systemTrashAvailable() }

        media.forEach { node ->
            when (val result = pendingOrDelete(node, snapshotId, originLabel)) {
                is TrashResult.NeedsConfirmation -> {
                    pendingRows += result.rowIds
                    pendingUris += result.uris
                }
                is TrashResult.Deleted -> {
                    deleted++
                    freed += result.freedBytes
                }
                is TrashResult.Refused -> reasons += result.reason
                else -> Unit
            }
        }

        other.forEach { node ->
            when (val result = trash(node, snapshotId, originLabel)) {
                is TrashResult.Staged -> staged++
                is TrashResult.Deleted -> {
                    deleted++
                    freed += result.freedBytes
                }
                is TrashResult.Refused -> reasons += result.reason
                else -> Unit
            }
        }

        return TrashResult.Batch(staged, deleted, freed, reasons, pendingRows, pendingUris)
    }

    /** The user approved the system dialog, so the placeholder rows become real records. */
    suspend fun confirmationCompleted(rowIds: List<Long>) {
        rowIds.forEach { id ->
            trashDao.byId(id)?.let { trashDao.update(it.copy(state = TrashState.ACTIVE.name)) }
        }
    }

    /** Only after MediaStore says the file came back out of its trash may the row be closed. */
    suspend fun restoreConfirmed(rowIds: List<Long>) {
        rowIds.forEach { id ->
            trashDao.byId(id)?.let { trashDao.update(it.copy(state = TrashState.RESTORED.name)) }
        }
    }

    /** The permanent-delete dialog was approved, so those rows have nothing left to describe. */
    suspend fun forgetRows(rowIds: List<Long>) {
        rowIds.forEach { trashDao.delete(it) }
    }

    /** The user dismissed the system dialog, so the placeholder row must not linger. */
    suspend fun abandonPending(rowIds: List<Long>) {
        rowIds.forEach { trashDao.delete(it) }
    }

    suspend fun restore(entry: TrashEntry): TrashResult {
        val row = trashDao.byId(entry.id) ?: return TrashResult.Refused("回收记录不存在")
        return when (row.strategy) {
            TrashStrategy.APP_LOCAL_MOVE.name -> {
                val staging = row.stagingPath ?: return TrashResult.Refused("回收副本已丢失")
                when (coordinator.restore(staging, row.originalPath, row.isDirectory)) {
                    is TrashOutcome.Restored -> {
                        trashDao.update(row.copy(state = TrashState.RESTORED.name))
                        TrashResult.Restored(row.originalPath)
                    }
                    is TrashOutcome.Failed -> TrashResult.Refused("还原失败")
                    else -> TrashResult.Refused("还原未完成")
                }
            }

            TrashStrategy.SYSTEM_TRASH.name -> {
                val uri = mediaUris.forPath(row.originalPath)
                    ?: return TrashResult.Refused("该媒体已不在 MediaStore 中，无法还原")
                TrashResult.NeedsConfirmation(listOf(row.id), listOf(uri.toString()))
            }

            else -> TrashResult.Refused("直接删除的条目无法还原")
        }
    }

    /**
     * A system-trashed row cannot be purged by this app — only MediaStore holds those bytes — so
     * the request turns into the permanent-delete dialog and the row survives until it is approved.
     */
    suspend fun purgeSystem(entry: TrashEntry): TrashResult {
        val row = trashDao.byId(entry.id) ?: return TrashResult.Refused("回收记录不存在")
        val uri = mediaUris.forPath(row.originalPath)
            ?: return TrashResult.Refused("该媒体已不在 MediaStore 中")
        return TrashResult.NeedsConfirmation(listOf(row.id), listOf(uri.toString()))
    }

    suspend fun purge(entry: TrashEntry): TrashResult {
        val row = trashDao.byId(entry.id) ?: return TrashResult.Refused("回收记录不存在")
        if (row.strategy == TrashStrategy.SYSTEM_TRASH.name) return purgeSystem(entry)
        val outcome = coordinator.purge(row.stagingPath, row.isDirectory)
        trashDao.delete(row.id)
        return if (outcome is TrashOutcome.Purged) TrashResult.Deleted(row.sizeBytes)
        else TrashResult.Refused("无法移除回收副本")
    }

    /**
     * Empties the bin. Staged copies are purged here; system-trashed rows come back as the URIs the
     * UI must confirm for permanent deletion, because only MediaStore can release those bytes.
     */
    suspend fun empty(): TrashResult.Batch {
        var purged = 0
        var forgotten = 0
        var freed = 0L
        val reasons = mutableListOf<String>()
        val pendingRows = mutableListOf<Long>()
        val pendingUris = mutableListOf<String>()

        trashDao.active().forEach { row ->
            when (row.strategy) {
                TrashStrategy.APP_LOCAL_MOVE.name -> {
                    if (coordinator.purge(row.stagingPath, row.isDirectory) is TrashOutcome.Purged) {
                        trashDao.delete(row.id)
                        freed += row.sizeBytes
                        purged++
                    } else {
                        reasons += "无法移除 ${row.name} 的回收副本"
                    }
                }

                TrashStrategy.SYSTEM_TRASH.name -> {
                    val uri = mediaUris.forPath(row.originalPath)
                    if (uri == null) {
                        trashDao.delete(row.id)
                        forgotten++
                    } else {
                        pendingRows += row.id
                        pendingUris += uri.toString()
                    }
                }

                // Direct deletes already freed their bytes, so forgetting the row changes nothing.
                else -> {
                    trashDao.delete(row.id)
                    forgotten++
                }
            }
        }

        return TrashResult.Batch(purged, forgotten, freed, reasons, pendingRows, pendingUris)
    }

    /** Sweeps expired staging folders so retention is enforced even if the user never opens the bin. */
    suspend fun expireOldEntries(nowMillis: Long = System.currentTimeMillis()): Int {
        val expired = trashDao.expired(nowMillis)
        expired.forEach { row ->
            coordinator.purge(row.stagingPath, row.isDirectory)
            trashDao.delete(row.id)
        }
        coordinator.sweepExpired(nowMillis)
        return expired.size
    }

    private suspend fun stageAndRecord(
        node: FileEntry,
        snapshotId: Long,
        originLabel: String?,
    ): TrashResult {
        val runId = System.currentTimeMillis()
        val outcome = coordinator.stage(node.path, node.isDirectory, runId)
        if (outcome !is TrashOutcome.Staged) return TrashResult.Refused("拷贝到回收区失败")

        val entry = entryOf(node, TrashStrategy.APP_LOCAL_MOVE, outcome.stagingPath, runId)
        val id = trashDao.insert(entityOf(entry, snapshotId, originLabel))
        index.forgetEntry(snapshotId, node.path)
        return TrashResult.Staged(entry.copy(id = id))
    }

    /** Records a pending row when the file is a provider row, otherwise degrades to a real delete. */
    private suspend fun pendingOrDelete(
        node: FileEntry,
        snapshotId: Long,
        originLabel: String?,
    ): TrashResult {
        val uri = mediaUris.forPath(node.path) ?: return afterDelete(node, snapshotId)
        val runId = System.currentTimeMillis()
        val entry = entryOf(node, TrashStrategy.SYSTEM_TRASH, null, runId)
        val id = trashDao.insert(entityOf(entry, snapshotId, originLabel))
        index.forgetEntry(snapshotId, node.path)
        return TrashResult.NeedsConfirmation(listOf(id), listOf(uri.toString()))
    }

    private suspend fun afterDelete(node: FileEntry, snapshotId: Long): TrashResult {
        index.forgetEntry(snapshotId, node.path)
        return TrashResult.Deleted(node.sizeBytes)
    }

    private fun entryOf(node: FileEntry, strategy: TrashStrategy, stagingPath: String?, runId: Long) = TrashEntry(
        id = 0L,
        name = node.name,
        originalPath = node.path,
        stagingPath = stagingPath,
        sizeBytes = node.sizeBytes,
        isDirectory = node.isDirectory,
        strategy = strategy,
        deletedAtMillis = runId,
        expiresAtMillis = runId + TimeUnit.DAYS.toMillis(MediaGuardianConfig.TRASH_RETENTION_DAYS),
        mediaStoreId = node.mediaStoreId,
    )

    private fun entityOf(entry: TrashEntry, snapshotId: Long, originLabel: String?) = TrashItemEntity(
        id = entry.id,
        name = entry.name,
        originalPath = entry.originalPath,
        stagingPath = entry.stagingPath,
        sizeBytes = entry.sizeBytes,
        isDirectory = entry.isDirectory,
        strategy = entry.strategy.name,
        state = TrashState.ACTIVE.name,
        deletedAtMillis = entry.deletedAtMillis,
        expiresAtMillis = entry.expiresAtMillis,
        mediaStoreId = entry.mediaStoreId,
        snapshotId = snapshotId,
        originLabel = originLabel,
    )
}
