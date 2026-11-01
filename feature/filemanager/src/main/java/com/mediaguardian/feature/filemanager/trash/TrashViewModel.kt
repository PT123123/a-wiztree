package com.mediaguardian.feature.filemanager.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.TrashEntry
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.data.repository.TrashResult
import com.mediaguardian.core.storage.delete.TrashIntentFactory
import com.mediaguardian.core.storage.delete.ConfirmationKind
import com.mediaguardian.core.storage.delete.ConfirmationQueue
import com.mediaguardian.core.storage.delete.PendingConfirmation
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrashUiState(
    val entries: List<TrashEntry> = emptyList(),
    val stagedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val busy: Boolean = false,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
) {
    /** Rows the app cannot bring back by itself: no staging copy, and no system trash on this device. */
    val unrecoverable: List<TrashEntry> get() = entries.filter { !it.isRecoverable && !it.needsConfirmationToRestore }
}

/**
 * The recycle bin screen's state. Restore and empty both leave through a system dialog when the row
 * is a MediaStore item, so the rows stay recorded until that dialog says otherwise.
 */
@HiltViewModel
class TrashViewModel @Inject constructor(
    private val trash: TrashRepository,
    intentFactory: TrashIntentFactory,
) : ViewModel() {

    private val local = MutableStateFlow(LocalState())

    private data class LocalState(
        val busy: Boolean = false,
        val message: String? = null,
        val pending: PendingConfirmation? = null,
    )

    val state: StateFlow<TrashUiState> = combine(
        trash.observeActive(),
        trash.observeActiveBytes(),
        trash.observeStagedBytes(),
        local,
    ) { entries, total, staged, l ->
        TrashUiState(
            entries = entries,
            stagedBytes = staged,
            totalBytes = total,
            busy = l.busy,
            message = l.message,
            pending = l.pending,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrashUiState())

    private val confirmations = ConfirmationQueue(intentFactory)

    init {
        // Retention has to hold even when nobody opens this screen, so the sweep runs on entry too.
        viewModelScope.launch { trash.expireOldEntries() }
    }

    fun restore(entry: TrashEntry) {
        viewModelScope.launch {
            local.update { it.copy(busy = true) }
            finishWith(trash.restore(entry), "已还原：${entry.name}", ConfirmationKind.RESTORE)
        }
    }

    fun purge(entry: TrashEntry) {
        viewModelScope.launch {
            local.update { it.copy(busy = true) }
            finishWith(trash.purge(entry), "已彻底删除：${entry.name}", ConfirmationKind.PERMANENT_DELETE)
        }
    }

    /** Emptying touches every row, so a single refusal must not silently skip the rest. */
    fun emptyBin() {
        viewModelScope.launch {
            local.update { it.copy(busy = true) }
            val batch = trash.empty()
            val message = buildString {
                append("清除了 ${batch.staged} 份回收副本")
                if (batch.deleted > 0) append("，忘记 ${batch.deleted} 条记录")
                if (batch.pendingUris.isNotEmpty()) append("，${batch.pendingUris.size} 项需要系统确认")
                if (batch.reasons.isNotEmpty()) append("；${batch.reasons.first()}")
                append("，释放 ${ByteFormat.human(batch.freedBytes)}")
            }
            local.update { it.copy(busy = false, message = message) }
            requestConfirmations(batch.pendingUris, batch.pendingRows, ConfirmationKind.PERMANENT_DELETE)
        }
    }

    fun onConfirmationResult(approved: Boolean) {
        val current = local.value.pending ?: return
        viewModelScope.launch {
            val queuedRows = if (approved) emptyList() else confirmations.abandonQueue()
            when (current.kind) {
                // A refused trash leaves the file where it was, so its placeholder row is dropped;
                // a refused restore or permanent delete keeps the record, which is still accurate.
                ConfirmationKind.TRASH -> if (approved) trash.confirmationCompleted(current.rowIds) else trash.abandonPending(current.rowIds + queuedRows)
                ConfirmationKind.RESTORE -> if (approved) trash.restoreConfirmed(current.rowIds)
                ConfirmationKind.PERMANENT_DELETE -> if (approved) trash.forgetRows(current.rowIds)
            }
            val next = if (approved) confirmations.next() else null
            local.update {
                it.copy(
                    busy = false,
                    pending = next,
                    message = when {
                        next != null -> "还有剩余项目要确认"
                        approved -> "系统已确认"
                        else -> "已取消，未改动任何文件"
                    },
                )
            }
        }
    }

    fun consumeMessage() {
        local.update { it.copy(message = null) }
    }

    private suspend fun finishWith(result: TrashResult, successMessage: String, kind: ConfirmationKind) {
        when (result) {
            is TrashResult.Restored, is TrashResult.Deleted, is TrashResult.Staged ->
                local.update { it.copy(busy = false, message = successMessage) }
            is TrashResult.NeedsConfirmation -> requestConfirmations(result.uris, result.rowIds, kind)
            is TrashResult.Refused -> local.update { it.copy(busy = false, message = result.reason) }
            is TrashResult.Batch -> local.update { it.copy(busy = false, message = successMessage) }
        }
    }

    private fun requestConfirmations(uris: List<String>, rowIds: List<Long>, kind: ConfirmationKind) {
        if (uris.isEmpty()) {
            local.update { it.copy(busy = false) }
            return
        }
        val first = confirmations.schedule(uris, rowIds, kind)
        local.update {
            it.copy(
                busy = false,
                pending = first,
                message = if (first == null) "系统对话框不可用，回收记录保持不变。" else null,
            )
        }
    }
}

