package com.mediaguardian.feature.filemanager.live

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanPhase
import com.mediaguardian.core.common.model.ScanProgress
import com.mediaguardian.core.data.db.ScanRunEntity
import com.mediaguardian.core.data.repository.FileIndexRepository
import com.mediaguardian.core.data.repository.LiveTreeRepository
import com.mediaguardian.core.data.repository.LiveTreeSnapshot
import com.mediaguardian.core.data.repository.ScanRepository
import com.mediaguardian.core.storage.permission.StorageAccessManager
import com.mediaguardian.core.storage.volume.StorageVolume
import com.mediaguardian.core.storage.volume.VolumeProvider
import com.mediaguardian.feature.filemanager.navigation.explorerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LiveUiState(
    val tree: LiveTreeSnapshot = LiveTreeSnapshot(),
    val phase: ScanPhase = ScanPhase.Idle,
    /** Folder currently drawn: the walk root at first, then wherever the user drilled to. */
    val folderPath: String = "",
    val children: List<FileEntry> = emptyList(),
    /** Tapping a file pins it here so its share and full path stay readable. */
    val focus: FileEntry? = null,
    val breadcrumb: List<FileEntry> = emptyList(),
    val volumes: List<StorageVolume> = emptyList(),
    val accessMode: AccessMode = AccessMode.NONE,
    val includeAppSpecificDirs: Boolean = false,
    /**
     * Newest persisted index whose root contains the drilled folder — usually a previous run of
     * the same volume while the current walk has not been indexed yet.
     */
    val fallbackSnapshotId: Long? = null,
) {
    val scanning: Boolean get() = tree.running
    val progress: ScanProgress? get() = (phase as? ScanPhase.Walking)?.progress
    val indexedSnapshotId: Long? get() = (phase as? ScanPhase.Indexed)?.snapshotId
    /** What the "在文件管理中打开" button can legally hand to the Explorer, current run first. */
    val openInExplorerSnapshotId: Long? get() = indexedSnapshotId ?: fallbackSnapshotId
    val folderName: String get() = folderPath.substringAfterLast('/').ifEmpty { folderPath }
    val atRoot: Boolean get() = folderPath == tree.rootPath
    val folderBytes: Long get() = children.sumOf { it.sizeBytes }
    val dirCount: Int get() = children.count { it.isDirectory }
    val fileCount: Int get() = children.count { !it.isDirectory }
    val treemapEmptyMessage: String get() = liveTreemapEmptyMessage(tree, children)
}

/**
 * Tells the "no cells" cases apart, mirroring the treemap's own visibility rule — only bytes above
 * zero get a cell. While the walk runs a blank layer is still filling. After the walk a blank layer
 * may claim "empty" **only if the run really walked the whole volume**: a MediaStore/partial run never
 * descends into folders, so there a blank layer means "not covered", not "no bytes" — and the page
 * must send the user to the Explorer to see the truth on disk.
 */
fun liveTreemapEmptyMessage(tree: LiveTreeSnapshot, children: List<FileEntry>): String = when {
    children.any { it.sizeBytes > 0L } -> ""
    tree.running -> "扫描还没走到这里，正在等待字节落地"
    !tree.done -> "还没有扫描数据，请先在上方开始一次扫描"
    tree.mode != AccessMode.WHOLE_VOLUME ->
        "本轮是部分视图，扫描不会走进每个目录，这里只是没被覆盖到；点右上角图标到资源管理器看真实内容"
    else -> "全盘扫描走完过这里且没记录到字节；如需核对真实文件，点右上角图标进资源管理器"
}

/**
 * Drives the live treemap. It owns only the drill position and the pinned file; sizes come from
 * [LiveTreeRepository] (roll-ups streamed while the walk runs) and run state from [ScanRepository].
 * Room is deliberately off the hot path: the same walk writes the index, but its directory rows only
 * land once every descendant has been accounted for. ADR-0004.
 */
@HiltViewModel
class LiveScanViewModel @Inject constructor(
    private val liveTree: LiveTreeRepository,
    private val scan: ScanRepository,
    private val index: FileIndexRepository,
    private val accessManager: StorageAccessManager,
    private val volumeProvider: VolumeProvider,
) : ViewModel() {

    private val folderPath = MutableStateFlow<String?>(null)
    private val focus = MutableStateFlow<FileEntry?>(null)
    private val fallbackRun = MutableStateFlow<ScanRunEntity?>(null)
    private val device = MutableStateFlow(
        Device(volumes = volumeProvider.detect(), accessMode = accessManager.snapshot().mode),
    )

    val state: StateFlow<LiveUiState> = combine(
        combine(liveTree.snapshot, scan.phase, folderPath) { tree, phase, drill ->
            Triple(tree, phase, drill)
        },
        combine(focus, device, fallbackRun) { pinned, local, run ->
            Triple(pinned, local, run)
        },
    ) { (tree, phase, drill), (pinned, local, run) ->
        // A new run replaces the whole tree, so a drill position from the previous one is dropped.
        val folder = drill?.takeIf { liveTree.nodeAt(it) != null } ?: tree.rootPath
        val children = liveTree.childrenOf(folder)
        LiveUiState(
            tree = tree,
            phase = phase,
            folderPath = folder,
            children = children,
            focus = pinned?.takeIf { keep -> children.any { it.path == keep.path } },
            breadcrumb = liveTree.breadcrumbOf(folder),
            volumes = local.volumes,
            accessMode = local.accessMode,
            includeAppSpecificDirs = local.includeAppSpecificDirs,
            fallbackSnapshotId = run?.id?.takeIf { folder.isNotEmpty() && folder.startsWith(run.rootPath) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LiveUiState())

    /**
     * The Explorer reads a persisted snapshot, but the current walk is only indexed once it ends.
     * Until then the newest finished index whose root contains the drilled folder is the best
     * there is, so "在文件管理中打开" works for a previous scan of the same volume.
     */
    init {
        viewModelScope.launch {
            combine(liveTree.snapshot, folderPath) { tree, drill -> tree to drill }
                .map { (tree, drill) -> drill?.takeIf { liveTree.nodeAt(it) != null } ?: tree.rootPath }
                .distinctUntilChanged()
                .flatMapLatest { path -> flow { emit(index.latestFinishedRunForPath(path)) } }
                .collect { fallbackRun.value = it }
        }
    }

    /** Re-read after the user comes back from the "all files access" settings page. */
    fun refreshAccess() {
        device.value = Device(volumes = volumeProvider.detect(), accessMode = accessManager.snapshot().mode)
    }

    /** A folder cell drills into it live; a file only pins its numbers. */
    fun open(node: FileEntry) {
        if (!node.isDirectory) {
            focus.value = node
            return
        }
        focus.value = null
        folderPath.value = node.path
    }

    /** Breadcrumb taps jump straight to that ancestor rather than stepping up one level at a time. */
    fun jumpTo(node: FileEntry?) {
        focus.value = null
        folderPath.value = node?.path
    }

    fun clearFocus() {
        focus.value = null
    }

    fun cancelScan() = scan.cancel()

    fun startScan(rootPath: String) {
        // begin() wipes the tree; a drill position from the previous run must not linger here,
        // or the fresh root would render as an empty folder of its own.
        folderPath.value = null
        focus.value = null
        scan.start(rootPath, device.value.includeAppSpecificDirs)
    }

    fun setIncludeAppSpecificDirs(include: Boolean) {
        device.value = device.value.copy(includeAppSpecificDirs = include)
    }

    /** Hands off to the persisted Explorer, which is the only place that can delete safely. */
    fun explorerRouteFor(snapshotId: Long): String? {
        val tree = liveTree.snapshot.value
        val folder = folderPath.value?.takeIf { liveTree.nodeAt(it) != null } ?: tree.rootPath
        // A fallback snapshot keeps the access mode it was indexed under, not the live one.
        val run = fallbackRun.value?.takeIf { it.id == snapshotId && folder.startsWith(it.rootPath) }
        val mode = run?.mode?.let { name -> AccessMode.entries.firstOrNull { it.name == name } } ?: tree.mode
        return explorerRoute(
            snapshotId = snapshotId,
            path = folder,
            mode = mode,
            partial = mode != AccessMode.WHOLE_VOLUME,
        )
    }

    private data class Device(
        val volumes: List<StorageVolume>,
        val accessMode: AccessMode,
        val includeAppSpecificDirs: Boolean = false,
    )
}
