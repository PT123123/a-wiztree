package com.mediaguardian.feature.filemanager.browser

import android.net.Uri
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertLink
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import coil.compose.AsyncImage
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.common.util.FileKind
import com.mediaguardian.core.common.util.TimeFormat
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.EmptyState
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.ShareBar
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.core.storage.files.ListingAccess
import java.io.File

/**
 * The real file manager: it lists what is on disk right now and can rename, create, move, copy and
 * reclaim entries. Deletes keep going through the recycle bin (ADR-0003), and every write is gated
 * on the access the app actually holds (ADR-0001), which the header states rather than assumes.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FileBrowserScreen(
    onBack: () -> Unit,
    onOpenTrash: () -> Unit,
    viewModel: FileBrowserViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var previewEntry by remember { mutableStateOf<FileEntry?>(null) }

    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onConfirmationResult(result.resultCode == Activity.RESULT_OK)
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshAccess()
    }
    LaunchedEffect(state.pending) { state.pending?.let { trashLauncher.launch(it.request) } }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshAccess() }

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = {
                    Column {
                        Text(if (state.pickingVolume) "文件管理器" else state.folderName.ifEmpty { "/" })
                        Text(
                            state.path.ifEmpty { "选择一个存储位置开始" },
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (state.pickingVolume) onBack() else viewModel.upOneLevel() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (state.pickingVolume) "返回" else "上一层")
                    }
                },
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen }) {
                        Icon(Icons.Filled.Search, contentDescription = "在本目录中查找", tint = if (searchOpen) Palette.Primary else Palette.OnSurfaceMuted)
                    }
                    IconButton(onClick = viewModel::startNewFolder, enabled = state.canWriteHere) {
                        Icon(Icons.Filled.CreateNewFolder, contentDescription = "新建文件夹", tint = if (state.canWriteHere) Palette.Primary else Palette.OnSurfaceFaint)
                    }
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = "重新读取")
                    }
                    IconButton(onClick = onOpenTrash) {
                        Icon(Icons.Filled.Archive, contentDescription = "回收站")
                    }
                },
            )
        },
        bottomBar = {
            if (state.hasSelection) {
                Column(Modifier.background(Palette.SurfaceRaised).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        "已选 ${state.selectionCount} 项 · ${ByteFormat.human(state.markedBytes)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { viewModel.cutSelection(state.marked.toList()) }) {
                            Icon(Icons.Filled.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("剪切", fontSize = 13.sp)
                        }
                        TextButton(onClick = { viewModel.copySelection(state.marked.toList()) }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制", fontSize = 13.sp)
                        }
                        TextButton(
                            onClick = { confirmDelete = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = Palette.Danger, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("删除", color = Palette.Danger)
                        }
                        TextButton(onClick = viewModel::clearMarks) { Text("取消", color = Palette.OnSurfaceMuted) }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            AddressBar(crumb = state.crumb, onJump = viewModel::jumpTo)
            AccessBanner(state = state, onGrantAccess = { viewModel.accessSettingsIntent()?.let(settingsLauncher::launch) })

            if (searchOpen) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::setQuery,
                    placeholder = { Text("在这个目录里按名字查找", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    textStyle = MaterialTheme.typography.bodyMedium,
                )
            }

            if (state.pickingVolume) {
                VolumeList(state = state, onOpen = viewModel::openVolume)
            } else {
                FilterBar(state = state, onSort = viewModel::setSort, onKind = viewModel::setKindFilter)
                if (state.busy && state.listing.entries.isEmpty()) {
                    BusyBar("正在读取目录")
                }
                Body(state = state, onSelect = viewModel::open, onMark = viewModel::toggleMark, onPreview = { previewEntry = it })
            }
        }
    }

    state.clipboard?.let { clipboard ->
        Row(
            Modifier
                .fillMaxWidth()
                .background(Palette.PrimaryDim.copy(alpha = 0.35f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (clipboard.mode == ClipboardMode.CUT) Icons.Filled.ContentCut else Icons.Filled.ContentCopy,
                contentDescription = null,
                tint = Palette.Primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${clipboard.paths.size} 项待${if (clipboard.mode == ClipboardMode.CUT) "剪切" else "复制"}粘贴" +
                    if (state.canWriteHere) "，粘贴到：${state.folderName}" else "，当前位置不可写",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.canWriteHere) {
                TextButton(onClick = viewModel::paste) { Text("粘贴", color = Palette.Primary) }
            }
            TextButton(onClick = viewModel::clearClipboard) { Text("放弃", color = Palette.OnSurfaceMuted) }
        }
    }

    val detail = state.selected
    if (state.detailOpen && detail != null) {
        BrowserDetailSheet(
            state = state,
            entry = detail,
            onOpen = { viewModel.open(detail) },
            onRename = { viewModel.startRename(detail) },
            onCut = { viewModel.cutSelection(listOf(detail.path)); viewModel.closeDetail() },
            onCopy = { viewModel.copySelection(listOf(detail.path)); viewModel.closeDetail() },
            onDelete = { confirmDelete = true },
            onDismiss = viewModel::closeDetail,
            onCopied = { scope.launch { snackbar.showSnackbar(it) } },
            onPreview = previewKindOf(detail)?.let { { previewEntry = detail } },
        )
    }

    state.dialog?.let { dialog ->
        val initial = (dialog as? BrowserDialog.Rename)?.entry?.name.orEmpty()
        NameDialog(
            title = if (dialog is BrowserDialog.NewFolder) "新建文件夹" else "重命名",
            initial = initial,
            onSubmit = { viewModel.submitDialog(it) },
            onDismiss = viewModel::dismissDialog,
        )
    }

    previewEntry?.let { entry ->
        previewKindOf(entry)?.let { kind ->
            FilePreviewDialog(entry = entry, kind = kind, onDismiss = { previewEntry = null })
        }
    }

    if (confirmDelete) {
        val count = if (state.selected != null && state.marked.isEmpty()) 1 else state.selectionCount
        val bytes = if (state.selected != null && state.marked.isEmpty()) state.selected?.sizeBytes ?: 0L else state.markedBytes
        ConfirmAction(
            title = "移入回收站？",
            message = "$count 项 · ${ByteFormat.human(bytes)}。媒体文件走系统回收站，其余先移到应用回收区，30 天内可还原。",
            confirmLabel = "移入回收站",
            onConfirm = {
                confirmDelete = false
                if (state.selected != null && state.marked.isEmpty()) viewModel.deleteSelected() else viewModel.deleteMarked()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** The address bar: every segment is a jump target, which is how one backs out of a deep tree. */
@Composable
private fun AddressBar(crumb: List<PathCrumb>, onJump: (PathCrumb) -> Unit) {
    if (crumb.isEmpty()) return
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        crumb.forEachIndexed { index, node ->
            val last = index == crumb.lastIndex
            Text(
                node.name,
                style = MaterialTheme.typography.labelMedium,
                color = if (last) Palette.Primary else Palette.OnSurfaceMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = !last) { onJump(node) }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
            if (!last) Text("›", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
        }
    }
}

/**
 * Says what the app may actually do here, per ADR-0001: a listing that came back empty because the
 * read was denied must not read as "this folder is empty".
 */
@Composable
private fun AccessBanner(state: BrowserUiState, onGrantAccess: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusChip(
            if (state.mode == AccessMode.WHOLE_VOLUME) "全盘访问" else "部分视图",
            if (state.mode == AccessMode.WHOLE_VOLUME) Palette.Success else Palette.Warning,
        )
        val note = when (state.listing.access) {
            ListingAccess.DENIED -> "没有读取权限，看不到内容"
            ListingAccess.MISSING -> "这个目录已不存在"
            ListingAccess.NOT_A_DIRECTORY -> "这是一个文件，不是目录"
            ListingAccess.OK -> if (!state.listing.writable && state.path.isNotEmpty()) "当前位置只读，无法新建/移动/重命名" else null
        }
        Text(
            note ?: "${state.dirCount} 个文件夹 · ${state.fileCount} 个文件 · ${ByteFormat.human(state.fileBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = if (note != null) Palette.Warning else Palette.OnSurfaceMuted,
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
        if (state.mode != AccessMode.WHOLE_VOLUME) {
            TextButton(onClick = onGrantAccess) { Text("授权", color = Palette.Primary, fontSize = 12.sp) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterBar(state: BrowserUiState, onSort: (BrowserSort) -> Unit, onKind: (FileKind?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BrowserSort.entries.forEach { sort ->
            val active = state.sort == sort
            Text(
                sort.label + if (active) (if (state.ascending) " ↑" else " ↓") else "",
                style = MaterialTheme.typography.labelMedium,
                color = if (active) Palette.Primary else Palette.OnSurfaceMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onSort(sort) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
    val kinds = state.availableKinds
    if (kinds.size > 1) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        ) {
            kinds.forEach { kind ->
                FilterChip(
                    selected = state.kindFilter == kind,
                    onClick = { onKind(kind) },
                    label = { Text(kind.label, fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Palette.PrimaryDim,
                        containerColor = Palette.SurfaceRaised,
                        labelColor = Palette.OnSurfaceMuted,
                    ),
                )
            }
        }
    }
}

@Composable
private fun Body(
    state: BrowserUiState,
    onSelect: (FileEntry) -> Unit,
    onMark: (FileEntry) -> Unit,
    onPreview: (FileEntry) -> Unit,
) {
    when {
        state.listing.access == ListingAccess.DENIED -> EmptyState(
            title = "这个目录读不了",
            body = "未授予「所有文件访问」时，应用只能看到媒体库与自己的目录。授予后即可按真实路径浏览整个存储。",
        )
        state.entries.isEmpty() && state.listing.access == ListingAccess.OK -> EmptyState(
            title = if (state.query.isNotBlank() || state.kindFilter != null) "没有匹配的条目" else "这个目录是空的",
            body = if (state.query.isNotBlank() || state.kindFilter != null) "清除筛选条件就能看到全部内容。" else "在这里新建文件夹，或把别处的文件剪切过来。",
        )
        else -> LazyColumn(Modifier.fillMaxSize()) {
            items(state.entries, key = { it.path }) { entry ->
                BrowserRow(
                    entry = entry,
                    marked = entry.path in state.marked,
                    onClick = { onSelect(entry) },
                    onLongClick = { onMark(entry) },
                    onPreview = previewKindOf(entry)?.let { { onPreview(entry) } },
                )
            }
            if (state.listing.truncated) {
                item(key = "truncated") {
                    Text(
                        "此目录条目过多，仅列出前 ${state.listing.entries.size} 项",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            item(key = "trailing-space") { Spacer(Modifier.height(72.dp)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowserRow(
    entry: FileEntry,
    marked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPreview: (() -> Unit)?,
) {
    val kind = FileKind.of(entry)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (marked) Palette.Warning.copy(alpha = 0.12f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EntryGlyph(entry = entry, kind = kind)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                FileKind.displayLabel(entry) + " · " + TimeFormat.shortText(entry.lastModifiedMillis),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            // A directory's size is unknown without walking it, so the list says how many levels deep
            // it goes rather than inventing a byte count.
            if (entry.isDirectory) "目录" else ByteFormat.human(entry.sizeBytes),
            style = MaterialTheme.typography.labelMedium,
            color = if (marked) Palette.Warning else Palette.OnSurfaceMuted,
        )
        // Tapping a row selects it (that is where rename/cut/delete live), so preview needs its own hit.
        onPreview?.let { preview ->
            IconButton(onClick = preview, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = "预览",
                    tint = Palette.Primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** A real thumbnail where the platform can render one, an icon everywhere else. */
@Composable
private fun EntryGlyph(entry: FileEntry, kind: FileKind) {
    val thumbnailed = !entry.isDirectory && (kind == FileKind.IMAGE || kind == FileKind.VIDEO)
    if (thumbnailed) {
        AsyncImage(
            model = Uri.fromFile(File(entry.path)),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.SurfaceSunken),
        )
    } else {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.SurfaceSunken),
            contentAlignment = Alignment.Center,
        ) {
            Icon(glyphFor(entry), contentDescription = null, tint = tintFor(entry), modifier = Modifier.size(20.dp))
        }
    }
}

/** Folders bypass [FileKind] entirely: a directory has no content type to classify. */
private fun glyphFor(entry: FileEntry): ImageVector = when {
    entry.isDirectory -> Icons.Filled.Folder
    else -> when (FileKind.of(entry)) {
        FileKind.IMAGE -> Icons.Filled.Image
        FileKind.VIDEO -> Icons.Filled.Videocam
        FileKind.AUDIO -> Icons.Filled.AudioFile
        FileKind.ARCHIVE -> Icons.Filled.Archive
        FileKind.APP -> Icons.Filled.Android
        FileKind.DOCUMENT -> Icons.Filled.Description
        FileKind.CODE -> Icons.Filled.Code
        FileKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
}

private fun tintFor(entry: FileEntry): Color = when {
    entry.isDirectory -> Palette.Tertiary
    else -> when (FileKind.of(entry)) {
        FileKind.IMAGE -> Palette.Primary
        FileKind.VIDEO -> Palette.Secondary
        FileKind.AUDIO -> Palette.Success
        FileKind.ARCHIVE -> Palette.Tertiary
        FileKind.APP -> Palette.Success
        FileKind.DOCUMENT -> Palette.OnSurfaceMuted
        FileKind.CODE -> Palette.Primary
        FileKind.OTHER -> Palette.OnSurfaceFaint
    }
}

@Composable
private fun VolumeList(state: BrowserUiState, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (state.volumes.isEmpty()) {
            EmptyState(title = "没有可用的存储位置", body = "设备上没有应用能访问的卷，或存储尚未挂载。")
            return@Column
        }
        state.volumes.forEach { volume ->
            SectionCard(
                modifier = Modifier.padding(bottom = 10.dp),
                title = volume.label,
                subtitle = "${volume.rootPath} · 已用 ${ByteFormat.human(volume.usedBytes)} / ${ByteFormat.human(volume.totalBytes)}",
                action = {
                    IconButton(onClick = { onOpen(volume.rootPath) }) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = "打开", tint = Palette.Primary)
                    }
                },
            ) {
                ShareBar(fraction = volume.usedPercent, color = Palette.Primary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BrowserDetailSheet(
    state: BrowserUiState,
    entry: FileEntry,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onCopied: (String) -> Unit,
    onPreview: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.SurfaceBottom) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(glyphFor(entry), contentDescription = null, tint = tintFor(entry))
                Spacer(Modifier.width(10.dp))
                Text(entry.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            if (entry.isDirectory) {
                MetricRow("名称", entry.name)
                Spacer(Modifier.height(8.dp))
                MetricRow("类型", "文件夹")
                Spacer(Modifier.height(8.dp))
                when {
                    state.usage != null && state.usageFor == entry.path -> {
                        val usage = state.usage!!
                        MetricRow("内容大小", ByteFormat.human(usage.bytes) + if (!usage.complete) "（部分统计）" else "")
                        Spacer(Modifier.height(8.dp))
                        MetricRow("包含", "${usage.files} 个文件 · ${usage.directories} 个子目录")
                    }
                    else -> MetricRow("内容大小", "正在统计…", valueColor = Palette.OnSurfaceFaint)
                }
                if (state.usage?.complete == false) {
                    Spacer(Modifier.height(6.dp))
                    Text("目录过大，统计到上限为止。", style = MaterialTheme.typography.labelSmall, color = Palette.Warning)
                }
            } else {
                MetricRow("大小", "${ByteFormat.human(entry.sizeBytes)}（${entry.sizeBytes} 字节）")
                Spacer(Modifier.height(8.dp))
                MetricRow("类型", FileKind.displayLabel(entry))
                Spacer(Modifier.height(8.dp))
                MetricRow("修改时间", TimeFormat.fullText(entry.lastModifiedMillis))
            }
            Spacer(Modifier.height(16.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Palette.SurfaceRaised), shape = RoundedCornerShape(10.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        entry.path,
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(entry.path))
                        onCopied("路径已复制")
                    }) {
                        Icon(Icons.Filled.InsertLink, contentDescription = "复制路径", tint = Palette.Primary)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(if (state.canWriteHere) "可写入" else "只读位置", if (state.canWriteHere) Palette.Success else Palette.Warning)
                if (entry.isDirectory) StatusChip("双击条目进入下级", Palette.OnSurfaceMuted)
                StatusChip("删除后进回收站，可还原", Palette.Secondary)
            }
            Spacer(Modifier.height(18.dp))
            if (entry.isDirectory) {
                Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("打开这个文件夹")
                }
                Spacer(Modifier.height(8.dp))
            }
            onPreview?.let { preview ->
                OutlinedAction(Icons.Filled.PlayArrow, "预览", Modifier.fillMaxWidth(), onClick = preview)
                Spacer(Modifier.height(10.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedAction(Icons.Filled.ContentCut, "剪切", Modifier.weight(1f), onClick = onCut)
                OutlinedAction(Icons.Filled.ContentCopy, "复制", Modifier.weight(1f), onClick = onCopy)
                OutlinedAction(Icons.Filled.CreateNewFolder, "重命名", Modifier.weight(1f), enabled = state.canWriteHere, onClick = onRename)
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Danger, contentColor = Color.White),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("移入回收站")
            }
        }
    }
}

@Composable
private fun OutlinedAction(icon: ImageVector, label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (enabled) Palette.Primary else Palette.OnSurfaceFaint)
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 12.sp, color = if (enabled) Palette.Primary else Palette.OnSurfaceFaint)
    }
}

/** Single text-input dialog shared by "new folder" and "rename"; the VM owns which one it is. */
@Composable
private fun NameDialog(title: String, initial: String, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text("名称") },
                    placeholder = { Text("不要包含 / 或 ..") },
                )
                Spacer(Modifier.height(6.dp))
                Text("同名条目会自动加序号，不会覆盖任何文件。", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(value) }, enabled = value.isNotBlank()) { Text("确定", color = Palette.Primary) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Palette.OnSurfaceMuted) } },
        containerColor = Palette.SurfaceRaised,
    )
}
