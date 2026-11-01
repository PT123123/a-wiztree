package com.mediaguardian.feature.filemanager.browser

import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.FileKind
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.common.util.PathUtils
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.data.repository.TrashResult
import com.mediaguardian.core.storage.delete.ConfirmationKind
import com.mediaguardian.core.storage.delete.ConfirmationQueue
import com.mediaguardian.core.storage.delete.PendingConfirmation
import com.mediaguardian.core.storage.delete.TrashIntentFactory
import com.mediaguardian.core.storage.files.DirectoryListing
import com.mediaguardian.core.storage.files.DirectoryUsage
import com.mediaguardian.core.storage.files.FileBrowserRepository
import com.mediaguardian.core.storage.files.FileOperationRepository
import com.mediaguardian.core.storage.files.FileOpBatch
import com.mediaguardian.core.storage.files.FileOpResult
import com.mediaguardian.core.storage.permission.StorageAccessManager
import com.mediaguardian.core.storage.volume.StorageVolume
import com.mediaguardian.core.storage.volume.VolumeProvider
import com.mediaguardian.feature.filemanager.navigation.BrowserArgs
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the real-file list is ordered by. Folders keep their own group regardless. */
enum class BrowserSort(val label: String) {
    NAME("名称"),
    SIZE("大小"),
    TIME("时间"),
}

enum class ClipboardMode { CUT, COPY }

/** The staged cut/copy set. CUT only becomes real when [FileBrowserViewModel.paste] runs. */
data class BrowserClipboard(val mode: ClipboardMode, val paths: List<String>)

/** One clickable segment of the address bar. */
data class PathCrumb(val path: String, val name: String)

/** Which text-input dialog is open, so the prompt and the action cannot drift apart. */
sealed interface BrowserDialog {
    data object NewFolder : BrowserDialog
    data class Rename(val entry: FileEntry) : BrowserDialog
}

data class BrowserUiState(
    val path: String = "",
    val listing: DirectoryListing = DirectoryListing(),
    val crumb: List<PathCrumb> = emptyList(),
    val volumes: List<StorageVolume> = emptyList(),
    val mode: AccessMode = AccessMode.NONE,
    val sort: BrowserSort = BrowserSort.NAME,
    val ascending: Boolean = true,
    val kindFilter: FileKind? = null,
    val query: String = "",
    val marked: Set<String> = emptySet(),
    val selected: FileEntry? = null,
    val detailOpen: Boolean = false,
    val dialog: BrowserDialog? = null,
    val clipboard: BrowserClipboard? = null,
    /** Recursive size of [usageFor], computed on demand because listing never walks the subtree. */
    val usageFor: String? = null,
    val usage: DirectoryUsage? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
) {
    /** True on the volume picker: no directory has been chosen yet. */
    val pickingVolume: Boolean get() = path.isEmpty()

    val folderName: String get() = PathUtils.name(path).ifEmpty { path }

    val entries: List<FileEntry>
        get() {
            val needle = query.trim().lowercase()
            val filtered = listing.entries
                .let { all -> if (kindFilter == null) all else all.filter { FileKind.of(it) == kindFilter } }
                .let { some -> if (needle.isEmpty()) some else some.filter { it.name.lowercase().contains(needle) } }
            val byName = compareBy(String.CASE_INSENSITIVE_ORDER) { entry: FileEntry -> entry.name }
            val key = when (sort) {
                BrowserSort.NAME -> byName
                BrowserSort.SIZE -> compareByDescending<FileEntry> { it.sizeBytes }.then(byName)
                BrowserSort.TIME -> compareByDescending<FileEntry> { it.lastModifiedMillis }.then(byName)
            }
            // Folders lead regardless of the key: this is a tree being navigated, not a results table.
            return filtered.sortedWith(if (ascending) key else key.reversed()).sortedByDescending { it.isDirectory }
        }

    val dirCount: Int get() = listing.entries.count { it.isDirectory }
    val fileCount: Int get() = listing.entries.count { !it.isDirectory }
    val fileBytes: Long get() = listing.entries.filter { !it.isDirectory }.sumOf { it.sizeBytes }
    val markedBytes: Long get() = listing.entries.filter { it.path in marked }.sumOf { it.sizeBytes }
    val selectionCount: Int get() = marked.size
    val hasSelection: Boolean get() = marked.isNotEmpty()
    val availableKinds: List<FileKind>
        get() = FileKind.entries.filter { kind -> listing.entries.any { FileKind.of(it) == kind } }

    /** Whether the address bar can offer writes at all, per the last real listing. */
    val canWriteHere: Boolean get() = listing.writable && !pickingVolume
}

/**
 * The real file manager: unlike the indexed explorer it reads what is on disk *now*, and it can
 * rename, create, move and copy — not only delete. Deletion still goes through [TrashRepository] and
 * ADR-0003's policy, because this screen must never become a way to lose bytes outright.
 */
@HiltViewModel
class FileBrowserViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val browser: FileBrowserRepository,
    private val ops: FileOperationRepository,
    private val trash: TrashRepository,
    private val intentFactory: TrashIntentFactory,
    private val accessManager: StorageAccessManager,
    private val volumeProvider: VolumeProvider,
) : ViewModel() {

    private val _state = MutableStateFlow(
        BrowserUiState(
            path = savedStateHandle.get<String>(BrowserArgs.PATH).orEmpty().trimEnd('/'),
            volumes = volumeProvider.detect(),
            mode = accessManager.snapshot().mode,
        ),
    )
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    private val confirmations = ConfirmationQueue(intentFactory)

    init {
        viewModelScope.launch { load() }
    }

    fun openVolume(rootPath: String) {
        viewModelScope.launch { go(rootPath.trimEnd('/')) }
    }

    /** null when this ROM has no per-app "all files access" page; the screen then hides the button. */
    fun accessSettingsIntent(): Intent? = accessManager.allFilesAccessIntent()

    /** Re-read after the user returns from the "all files access" settings page. */
    fun refreshAccess() {
        _state.update { it.copy(mode = accessManager.snapshot().mode, volumes = volumeProvider.detect()) }
        // Coming back from settings is exactly when the listing may have become readable.
        if (_state.value.path.isNotEmpty()) refresh()
    }

    fun open(entry: FileEntry) {
        if (entry.isDirectory) {
            viewModelScope.launch { go(entry.path) }
        } else {
            select(entry)
        }
    }

    /** Address-bar jumps: any crumb in the bar, and the up arrow, all land here. */
    fun jumpTo(crumb: PathCrumb) {
        viewModelScope.launch { go(crumb.path) }
    }

    fun upOneLevel() {
        val current = _state.value.path
        if (current.isEmpty()) return
        viewModelScope.launch { go(PathUtils.parent(current)?.trimEnd('/').orEmpty()) }
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    fun select(entry: FileEntry?) {
        _state.update { it.copy(selected = entry, detailOpen = entry != null) }
        if (entry != null && entry.isDirectory && _state.value.usageFor != entry.path) loadUsage(entry)
    }

    fun closeDetail() {
        _state.update { it.copy(detailOpen = false, selected = null, usageFor = null, usage = null) }
    }

    fun toggleMark(entry: FileEntry) {
        _state.update {
            it.copy(marked = if (entry.path in it.marked) it.marked - entry.path else it.marked + entry.path)
        }
    }

    fun markAll() {
        _state.update { it.copy(marked = it.entries.map { entry -> entry.path }.toSet()) }
    }

    fun clearMarks() {
        _state.update { it.copy(marked = emptySet()) }
    }

    fun setSort(sort: BrowserSort) {
        _state.update {
            // Tapping the active key flips the direction; a new key starts the useful way round.
            if (it.sort == sort) it.copy(ascending = !it.ascending)
            else it.copy(sort = sort, ascending = sort == BrowserSort.NAME)
        }
    }

    fun setKindFilter(kind: FileKind?) {
        _state.update { it.copy(kindFilter = if (it.kindFilter == kind) null else kind) }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun startNewFolder() {
        _state.update { it.copy(dialog = BrowserDialog.NewFolder) }
    }

    fun startRename(entry: FileEntry) {
        _state.update { it.copy(dialog = BrowserDialog.Rename(entry)) }
    }

    fun dismissDialog() {
        _state.update { it.copy(dialog = null) }
    }

    /** Confirms whichever dialog is open; the entry it renames is the one the dialog was opened for. */
    fun submitDialog(name: String) {
        val dialog = _state.value.dialog ?: return
        _state.update { it.copy(dialog = null) }
        when (dialog) {
            is BrowserDialog.NewFolder -> viewModelScope.launch {
                val result = ops.createFolder(_state.value.path, name)
                when (result) {
                    is FileOpResult.Done -> report("已创建「${name.trim()}」", reload = true)
                    is FileOpResult.Refused -> report(result.reason, reload = false)
                }
            }

            is BrowserDialog.Rename -> viewModelScope.launch {
                val result = ops.rename(dialog.entry.path, name)
                when (result) {
                    is FileOpResult.Done -> report("已重命名为「${name.trim()}」", reload = true)
                    is FileOpResult.Refused -> report(result.reason, reload = false)
                }
            }
        }
    }

    fun cutSelection(paths: List<String>) {
        if (paths.isEmpty()) return
        _state.update { it.copy(clipboard = BrowserClipboard(ClipboardMode.CUT, paths), marked = emptySet()) }
    }

    fun copySelection(paths: List<String>) {
        if (paths.isEmpty()) return
        _state.update { it.copy(clipboard = BrowserClipboard(ClipboardMode.COPY, paths), marked = emptySet()) }
    }

    fun clearClipboard() {
        _state.update { it.copy(clipboard = null) }
    }

    /** Pastes the staged set into the folder currently open. */
    fun paste() {
        val clipboard = _state.value.clipboard ?: return
        val destination = _state.value.path
        if (destination.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val batch = when (clipboard.mode) {
                ClipboardMode.CUT -> ops.move(clipboard.paths, destination)
                ClipboardMode.COPY -> ops.copy(clipboard.paths, destination)
            }
            val verb = if (clipboard.mode == ClipboardMode.CUT) "移动" else "复制"
            // A half-finished cut keeps the clipboard: the leftovers still need somewhere to go.
            val keepClipboard = clipboard.mode == ClipboardMode.COPY || batch.destinations.size < clipboard.paths.size
            _state.update {
                it.copy(
                    busy = false,
                    clipboard = if (keepClipboard) it.clipboard else null,
                    message = summarize(batch, verb, destination),
                )
            }
            load()
        }
    }

    fun deleteSelected() {
        val entry = _state.value.selected ?: return
        deleteEntries(listOf(entry), fromDetail = true)
    }

    fun deleteMarked() {
        val entries = _state.value.listing.entries.filter { it.path in _state.value.marked }
        if (entries.isEmpty()) return
        _state.update { it.copy(marked = emptySet()) }
        deleteEntries(entries, fromDetail = false)
    }

    private fun deleteEntries(entries: List<FileEntry>, fromDetail: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            if (fromDetail) _state.update { state -> state.copy(selected = null, detailOpen = false) }
            // Live files are tied to no snapshot, so the recycle bin records them like media does.
            val batch = trash.trashMany(entries, MediaGuardianConfig.NO_SNAPSHOT_ID, ORIGIN_LABEL)
            _state.update {
                it.copy(busy = false, message = summarizeTrash(batch))
            }
            load()
            requestConfirmations(batch.pendingUris, batch.pendingRows)
        }
    }

    /** Called with the outcome of the system dialog; mirrors the indexed explorer's rollback. */
    fun onConfirmationResult(approved: Boolean) {
        val current = _state.value.pending ?: return
        viewModelScope.launch {
            if (approved) {
                trash.confirmationCompleted(current.rowIds)
            } else {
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

    private fun loadUsage(entry: FileEntry) {

        _state.update { it.copy(usageFor = entry.path, usage = null) }
        viewModelScope.launch {
            val usage = browser.usage(entry.path)
            _state.update { if (it.usageFor == entry.path) it.copy(usage = usage) else it }
        }
    }

    private suspend fun go(path: String) {
        _state.update {
            it.copy(
                path = path,
                selected = null,
                detailOpen = false,
                marked = emptySet(),
                kindFilter = null,
                query = "",
                usageFor = null,
                usage = null,
            )
        }
        load()
    }

    private suspend fun load() {
        val current = _state.value
        val listing = browser.list(current.path)
        _state.update {
            it.copy(
                listing = listing,
                crumb = crumbsFor(it.path, it.volumes),
                busy = false,
                selected = it.selected?.takeIf { keep -> listing.entries.any { child -> child.path == keep.path } },
                marked = it.marked.filter { path -> listing.entries.any { child -> child.path == path } }.toSet(),
            )
        }
    }

    /**
     * The address bar is built from the volume it belongs to, so `2 号卷` reads as a disk rather than
     * as a chain of anonymous system folders.
     */
    private fun crumbsFor(path: String, volumes: List<StorageVolume>): List<PathCrumb> {
        if (path.isEmpty()) return emptyList()
        val normalized = path.trimEnd('/')
        val volume = volumes.firstOrNull { PathUtils.isUnder(it.rootPath.trimEnd('/'), normalized) }
        val crumb = mutableListOf(PathCrumb(volume?.rootPath?.trimEnd('/') ?: "/", volume?.label ?: "/"))
        if (volume == null) {
            // Outside every known volume (an OTG path that vanished, say): show the raw chain.
            var walked = ""
            normalized.split('/').filter { it.isNotEmpty() }.forEach { segment ->
                walked = "$walked/$segment"
                crumb += PathCrumb(walked, segment)
            }
            return crumb
        }
        normalized.removePrefix(volume.rootPath.trimEnd('/')).split('/').filter { it.isNotEmpty() }.forEach { segment ->
            val previous = crumb.last().path
            crumb += PathCrumb(PathUtils.child(previous, segment), segment)
        }
        return crumb
    }

    private fun report(message: String, reload: Boolean) {
        _state.update { it.copy(message = message, busy = false) }
        if (reload) viewModelScope.launch { load() }
    }

    private fun summarize(batch: FileOpBatch, verb: String, destination: String): String = buildString {
        append(if (batch.performed > 0) "已${verb} ${batch.performed} 项到 $destination" else "没有${verb}任何项目")
        if (batch.failures.isNotEmpty()) append("；${batch.failures.joinToString("；")}")
    }

    private fun summarizeTrash(batch: TrashResult.Batch): String = buildString {
        append("已回收 ${batch.staged} 项，直接删除 ${batch.deleted} 项，共 ${ByteFormat.human(batch.freedBytes)}")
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
        const val ORIGIN_LABEL = "文件管理器"
    }
}
