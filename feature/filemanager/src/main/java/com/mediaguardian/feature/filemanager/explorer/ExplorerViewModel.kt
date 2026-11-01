package com.mediaguardian.feature.filemanager.explorer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.FileKind
import com.mediaguardian.core.data.repository.FileIndexRepository
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.data.repository.TrashResult
import com.mediaguardian.core.storage.delete.TrashIntentFactory
import com.mediaguardian.core.storage.delete.ConfirmationKind
import com.mediaguardian.core.storage.delete.ConfirmationQueue
import com.mediaguardian.core.storage.delete.PendingConfirmation
import com.mediaguardian.feature.filemanager.navigation.ExplorerArgs
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExplorerUiState(
    val snapshotId: Long = 0L,
    val mode: AccessMode = AccessMode.WHOLE_VOLUME,
    val partialIndex: Boolean = false,
    val folderPath: String = "",
    val breadcrumb: List<String> = emptyList(),
    /** Every child of the open folder, before sort/filter. Totals read from here. */
    val allChildren: List<FileEntry> = emptyList(),
    val selected: FileEntry? = null,
    /** Long-press marks, so several cells can be reclaimed with one confirmation. */
    val marked: Set<String> = emptySet(),
    val busy: Boolean = false,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
    val sort: ExplorerSort = ExplorerSort.BY_SIZE,
    val sizeAscending: Boolean = false,
    val kindFilter: FileKind? = null,
    val detailOpen: Boolean = false,
) {
    /** What the list and the treemap show: [allChildren] narrowed by the chip, then ordered. */
    val children: List<FileEntry>
        get() {
            val filtered = kindFilter?.let { want -> allChildren.filter { FileKind.of(it) == want } } ?: allChildren
            return when (sort) {
                ExplorerSort.BY_SIZE -> if (sizeAscending) filtered.sortedBy { it.sizeBytes } else filtered.sortedByDescending { it.sizeBytes }
                ExplorerSort.BY_NAME -> filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                ExplorerSort.BY_TIME -> filtered.sortedByDescending { it.lastModifiedMillis }
            }
        }

    val folderBytes: Long get() = allChildren.sumOf { it.sizeBytes }
    val markedBytes: Long get() = allChildren.filter { it.path in marked }.sumOf { it.sizeBytes }
    val canDelete: Boolean get() = selected != null && !busy
    val folderFileCount: Int get() = allChildren.count { !it.isDirectory }
    val folderDirCount: Int get() = allChildren.count { it.isDirectory }
    val mediaBytes: Long get() = allChildren.filter { it.isMedia }.sumOf { it.sizeBytes }

    /** Kinds actually present, in a stable order, so no chip ever filters to an empty list. */
    val availableKinds: List<FileKind>
        get() = FileKind.entries.filter { kind -> allChildren.any { FileKind.of(it) == kind } }
}

/** What the list is ordered by; the treemap always keeps its own byte-rank colouring. */
enum class ExplorerSort(val label: String) {
    BY_SIZE("大小"),
    BY_NAME("名称"),
    BY_TIME("时间"),
}

/**
 * The WizTree pane: one folder's children, sized so the treemap can lay them out, plus the delete
 * action. Layout itself is left to the composable because only it knows the pixel bounds.
 */
@HiltViewModel
class ExplorerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val index: FileIndexRepository,
    private val trash: TrashRepository,
    private val intentFactory: TrashIntentFactory,
) : ViewModel() {
    private val _state = MutableStateFlow(
        ExplorerUiState(
            snapshotId = savedStateHandle.get<Long>(ExplorerArgs.SNAPSHOT_ID) ?: 0L,
            folderPath = savedStateHandle.get<String>(ExplorerArgs.PATH).orEmpty(),
            mode = enumOrAccessMode(savedStateHandle.get<String>(ExplorerArgs.MODE)),
            partialIndex = savedStateHandle.get<Boolean>(ExplorerArgs.PARTIAL) ?: false,
        ),
    )
    val state: StateFlow<ExplorerUiState> = _state.asStateFlow()

    /** MediaStore shows one dialog per batch of URIs, so a big selection queues the rest. */
    private val confirmations = ConfirmationQueue(intentFactory)

    init {
        viewModelScope.launch { load() }
    }

    fun select(node: FileEntry?) {
        _state.update { it.copy(selected = node, detailOpen = node != null) }
    }

    /** A folder cell or row drills in; a file does nothing but stay selected. */
    fun open(node: FileEntry) {
        if (!node.isDirectory) {
            select(node)
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(folderPath = node.path, breadcrumb = it.breadcrumb + node.name, selected = null, marked = emptySet(), detailOpen = false, kindFilter = null)
            }
            load()
        }
    }

    fun upOneLevel() {
        val current = _state.value
        if (current.breadcrumb.isEmpty()) return
        viewModelScope.launch {
            val parentPath = current.folderPath.substringBeforeLast('/', "")
            _state.update {
                it.copy(folderPath = parentPath, breadcrumb = it.breadcrumb.dropLast(1), selected = null, marked = emptySet(), detailOpen = false, kindFilter = null)
            }
            load()
        }
    }

    fun toggleMark(node: FileEntry) {
        _state.update {
            it.copy(marked = if (node.path in it.marked) it.marked - node.path else it.marked + node.path)
        }
    }

    fun clearMarks() {
        _state.update { it.copy(marked = emptySet()) }
    }

    fun setSort(sort: ExplorerSort) {
        _state.update { it.copy(sort = sort) }
    }

    /** Size is the only order where "largest first" is the useful default. */
    fun toggleSizeOrder() {
        _state.update {
            if (it.sort == ExplorerSort.BY_SIZE) it.copy(sizeAscending = !it.sizeAscending)
            else it.copy(sort = ExplorerSort.BY_SIZE, sizeAscending = false)
        }
    }

    fun setKindFilter(kind: FileKind?) {
        _state.update { it.copy(kindFilter = if (it.kindFilter == kind) null else kind) }
    }

    /** The detail sheet follows the selection: closing it clears the selection, and vice versa. */
    fun closeDetail() {
        _state.update { it.copy(detailOpen = false, selected = null) }
    }

    /** Deletes the selection, routing through the recycle bin rather than removing bytes outright. */
    fun deleteSelected() {
        val node = _state.value.selected ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            when (val result = trash.trash(node, _state.value.snapshotId)) {
                is TrashResult.Staged -> finish("已移入回收站：${node.name}")
                is TrashResult.Deleted -> finish("已删除：${node.name}")
                is TrashResult.NeedsConfirmation -> requestConfirmations(result.uris, result.rowIds)
                is TrashResult.Refused -> _state.update { it.copy(busy = false, message = result.reason) }
                is TrashResult.Batch -> finish(summarize(result))
                // restore() is the only producer of this case, and this screen never restores
                is TrashResult.Restored -> Unit
            }
        }
    }

    /** Batch delete from the treemap's long-press selection. */
    fun deleteMarked() {
        val nodes = _state.value.children.filter { it.path in _state.value.marked }
        if (nodes.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, marked = emptySet(), selected = null, detailOpen = false) }
            val batch = trash.trashMany(nodes, _state.value.snapshotId)
            _state.update { it.copy(busy = false, message = summarize(batch)) }
            load()
            requestConfirmations(batch.pendingUris, batch.pendingRows)
        }
    }

    /**
     * Called with the outcome of the system dialog. Rows behind dialogs the user never reached are
     * rolled back with the one they declined, because none of them was acted on.
     */
    fun onConfirmationResult(approved: Boolean) {
        val current = _state.value.pending ?: return
        viewModelScope.launch {
            if (approved) {
                trash.confirmationCompleted(current.rowIds)
            } else {
                // Declining one dialog in a multi-page selection cancels the rest of that selection.
                trash.abandonPending(current.rowIds + confirmations.abandonQueue())
            }
            val next = if (approved) confirmations.next() else null
            _state.update {
                it.copy(
                    pending = next,
                    message = when {
                        next != null -> "还有剩余项目要确认"
                        approved -> "已放入系统回收站"
                        else -> "已取消，未删除任何文件"
                    },
                )
            }
            load()
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    private suspend fun load() {
        val current = _state.value
        val node = if (current.folderPath.isEmpty()) null else index.nodeByPath(current.snapshotId, current.folderPath)
        val children = when {
            // The walk root is the synthetic parent 0; everything else needs its row id first.
            current.folderPath.isEmpty() -> index.childrenOf(current.snapshotId, ROOT_PARENT, FileIndexRepository.DEFAULT_CHILD_LIMIT)
            node == null -> emptyList()
            else -> index.childrenOf(current.snapshotId, node.id, FileIndexRepository.DEFAULT_CHILD_LIMIT)
        }
        _state.update {
            it.copy(
                allChildren = children,
                busy = false,
                selected = it.selected?.takeIf { keep -> children.any { child -> child.path == keep.path } },
                detailOpen = it.detailOpen && children.any { child -> child.path == it.selected?.path },
                marked = it.marked.filter { path -> children.any { child -> child.path == path } }.toSet(),
                message = if (current.folderPath.isNotEmpty() && node == null) "索引中找不到该目录，请重新扫描" else it.message,
            )
        }
    }

    private suspend fun finish(message: String) {
        _state.update { it.copy(busy = false, selected = null, detailOpen = false, message = message) }
        load()
    }

    private fun summarize(batch: TrashResult.Batch): String = buildString {
        append("已回收 ${batch.staged} 项，直接删除 ${batch.deleted} 项")
        if (batch.pendingUris.isNotEmpty()) append("，${batch.pendingUris.size} 项待确认")
        if (batch.reasons.isNotEmpty()) append("；${batch.reasons.first()}")
    }

    /** A null from [ConfirmationQueue] means this device has no system trash, so nothing was recorded. */
    private fun requestConfirmations(uris: List<String>, rowIds: List<Long>) {
        if (uris.isEmpty()) return
        val first = confirmations.schedule(uris, rowIds, ConfirmationKind.TRASH)
        if (first != null) {
            _state.update { it.copy(busy = false, pending = first) }
            return
        }
        viewModelScope.launch {
            trash.abandonPending(rowIds)
            _state.update { it.copy(busy = false, message = "系统回收站不可用，这些文件仍保留在原位置。") }
            load()
        }
    }

    private companion object {
        const val ROOT_PARENT = 0L
    }
}

private fun enumOrAccessMode(raw: String?): AccessMode =
    runCatching { AccessMode.valueOf(raw ?: "") }.getOrDefault(AccessMode.WHOLE_VOLUME)
