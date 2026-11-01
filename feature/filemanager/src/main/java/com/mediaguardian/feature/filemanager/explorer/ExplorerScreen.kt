package com.mediaguardian.feature.filemanager.explorer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.InsertLink
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mediaguardian.feature.filemanager.browser.FilePreviewDialog
import com.mediaguardian.feature.filemanager.browser.previewKindOf
import com.mediaguardian.feature.filemanager.navigation.browserRoute
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.common.util.FileKind
import com.mediaguardian.core.common.util.TimeFormat
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.ShareBar
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3Api

/**
 * One directory as WizTree shows it: the area map on top, the same children as a sorted list below,
 * and a delete action that always says which recycle bin will hold the bytes.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorerScreen(
    onBack: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    viewModel: ExplorerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var deleteTarget by remember { mutableStateOf<DeleteTarget?>(null) }
    var previewEntry by remember { mutableStateOf<FileEntry?>(null) }

    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onConfirmationResult(result.resultCode == android.app.Activity.RESULT_OK)
    }
    // The dialog is a platform activity, so it is launched from state rather than from a click.
    LaunchedEffect(state.pending) { state.pending?.let { trashLauncher.launch(it.request) } }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = {
                    Column {
                        Text(
                            state.breadcrumb.lastOrNull()
                                ?: state.folderPath.substringAfterLast('/').ifEmpty { "扫描根目录" },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            state.breadcrumb.joinToString(" / ").ifEmpty { state.folderPath.ifEmpty { "/" } },
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (state.breadcrumb.isEmpty()) onBack() else viewModel.upOneLevel() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一层")
                    }
                },
                actions = {
                    // The index is a snapshot; this opens the same path as it exists on disk right now.
                    IconButton(onClick = { onOpenBrowser(browserRoute(state.folderPath)) }) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = "在文件管理器中打开当前目录", tint = Palette.Primary)
                    }
                },
            )
        },
        bottomBar = {
            when {
                state.marked.isNotEmpty() -> Column(Modifier.background(Palette.SurfaceRaised).padding(16.dp)) {
                    Text(
                        "已选 ${state.marked.size} 项 · ${ByteFormat.human(state.markedBytes)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text("媒体文件会走系统回收站，其余先移到应用回收区", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = viewModel::clearMarks) { Text("取消选择") }
                        Button(
                            onClick = { deleteTarget = DeleteTarget.MARKED },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("删除所选")
                        }
                    }
                }

                state.selected != null -> Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Palette.SurfaceRaised)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val node = state.selected!!
                    Column(Modifier.weight(1f)) {
                        Text(node.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${ByteFormat.human(node.sizeBytes)} · " +
                                if (node.isDirectory) "目录会连同内容一起回收" else "删除后可从回收站还原",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                    Button(
                        onClick = { deleteTarget = DeleteTarget.SELECTED },
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("删除")
                    }
                }
            }
        },
    ) { padding ->
        // One scrolling list, header included: the map and the controls scroll away instead of holding
        // the top half of the screen hostage, so the file list gets the full height on a small phone.
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(ByteFormat.human(state.folderBytes), style = MaterialTheme.typography.titleLarge, color = Palette.Primary)
                        if (state.partialIndex) StatusChip("部分索引", Palette.Warning)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    ) {
                        Text("${state.folderDirCount} 个文件夹 · ${state.folderFileCount} 个文件", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
                        if (state.mediaBytes > 0) {
                            Text(
                                "媒体占 ${ByteFormat.percentText(state.mediaBytes, state.folderBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Palette.OnSurfaceMuted,
                            )
                        }
                        if (state.kindFilter != null) {
                            Text("筛选中 · 总计仍按全目录计", style = MaterialTheme.typography.labelSmall, color = Palette.Warning)
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    val kinds = state.availableKinds
                    if (kinds.size > 1) {
                        LazyKindsRow(
                            kinds = kinds,
                            active = state.kindFilter,
                            onPick = viewModel::setKindFilter,
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SingleChoiceSegmentedButtonRow {
                            ExplorerSort.entries.forEachIndexed { index, sort ->
                                SegmentedButton(
                                    selected = state.sort == sort,
                                    onClick = { viewModel.setSort(sort) },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = ExplorerSort.entries.size),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = Palette.SurfaceRaised,
                                        activeContentColor = Palette.Primary,
                                        inactiveContainerColor = Color.Transparent,
                                        inactiveContentColor = Palette.OnSurfaceMuted,
                                    ),
                                ) {
                                    Text(sort.label, fontSize = 12.sp)
                                }
                            }
                        }
                        if (state.sort == ExplorerSort.BY_SIZE) {
                            IconButton(onClick = viewModel::toggleSizeOrder) {
                                Icon(
                                    if (state.sizeAscending) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward,
                                    contentDescription = if (state.sizeAscending) "升序" else "降序",
                                    tint = Palette.OnSurfaceMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    TreemapView(
                        nodes = state.children,
                        selectedPath = state.selected?.path,
                        marked = state.marked,
                        onNodeClick = { node -> if (node.isDirectory) viewModel.open(node) else viewModel.select(node) },
                        onNodeLongClick = viewModel::toggleMark,
                        emptyMessage = if (state.allChildren.isEmpty()) "这个目录是空的，没有可显示的字节" else "当前筛选条件下没有可显示的字节",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(230.dp)
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Palette.SurfaceSunken),
                    )
                    Text(
                        "轻点色块或下方条目：目录进入，文件打开详情。长按可多选",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    TreemapLegend(Modifier.padding(horizontal = 16.dp))

                    if (state.busy) {
                        BusyBar("正在处理")
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }

            items(state.children, key = { it.path }) { node ->
                FileRow(
                    node = node,
                    totalBytes = state.folderBytes,
                    selected = state.selected?.path == node.path,
                    marked = node.path in state.marked,
                    onClick = { if (node.isDirectory) viewModel.open(node) else viewModel.select(node) },
                    onLongClick = { viewModel.toggleMark(node) },
                )
            }
            item(key = "trailing-space") { Spacer(Modifier.height(72.dp)) }
        }
    }

    val detailNode = state.selected
    if (state.detailOpen && detailNode != null) {
        DetailSheet(
            node = detailNode,
            folderBytes = state.folderBytes,
            onDelete = { deleteTarget = DeleteTarget.SELECTED },
            onDismiss = viewModel::closeDetail,
            onCopied = { snackbar.showSnackbar(it) },
            onPreview = previewKindOf(detailNode)?.let { { previewEntry = detailNode } },
        )
    }

    previewEntry?.let { entry ->
        previewKindOf(entry)?.let { kind ->
            FilePreviewDialog(entry = entry, kind = kind, onDismiss = { previewEntry = null })
        }
    }

    deleteTarget?.let { target ->
        val detail = when (target) {
            DeleteTarget.SELECTED -> {
                val node = state.selected ?: run { deleteTarget = null; return@let }
                "${node.name} · ${ByteFormat.human(node.sizeBytes)}。" +
                    if (node.isDirectory) "目录会连同内容一起回收。" else ""
            }
            DeleteTarget.MARKED -> "已选 ${state.marked.size} 项，共 ${ByteFormat.human(state.markedBytes)}。"
        }
        ConfirmAction(
            title = "移入回收站？",
            message = detail + "30 天内可以还原，超期会自动清除。",
            confirmLabel = "移入回收站",
            onConfirm = {
                deleteTarget = null
                when (target) {
                    DeleteTarget.SELECTED -> viewModel.deleteSelected()
                    DeleteTarget.MARKED -> viewModel.deleteMarked()
                }
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

/** Which delete the dialog is confirming, so the prompt text and the action cannot drift apart. */
private enum class DeleteTarget { SELECTED, MARKED }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    node: FileEntry,
    totalBytes: Long,
    selected: Boolean,
    marked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                when {
                    selected -> Palette.SurfaceRaised.copy(alpha = 0.75f)
                    marked -> Palette.Warning.copy(alpha = 0.12f)
                    else -> Color.Transparent
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (node.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                contentDescription = null,
                tint = if (node.isDirectory) Palette.Tertiary else kindIcon(node).second,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                node.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (marked) {
                Icon(Icons.Filled.CheckCircle, contentDescription = "已选", tint = Palette.Warning, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(ByteFormat.human(node.sizeBytes), style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                FileKind.displayLabel(node),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
                maxLines = 1,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                TimeFormat.shortText(node.lastModifiedMillis),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                ByteFormat.percentText(node.sizeBytes, totalBytes),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceMuted,
                modifier = Modifier.weight(1f),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
            if (node.isMedia) StatusChip("媒体库", Palette.Secondary)
        }
        Spacer(Modifier.height(5.dp))
        ShareBar(ByteFormat.percent(node.sizeBytes, totalBytes))
    }
}

/** Icon and tint for a file's family, so the list is scannable without reading names. */
private fun kindIcon(node: FileEntry): Pair<androidx.compose.ui.graphics.vector.ImageVector, Color> = kindIcon(FileKind.of(node))

private fun kindIcon(kind: FileKind): Pair<androidx.compose.ui.graphics.vector.ImageVector, Color> = when (kind) {
    FileKind.IMAGE -> Icons.Filled.Image to Palette.Primary
    FileKind.VIDEO -> Icons.Filled.Videocam to Palette.Secondary
    FileKind.AUDIO -> Icons.Filled.AudioFile to Palette.Success
    FileKind.ARCHIVE -> Icons.Filled.FolderZip to Palette.Tertiary
    FileKind.APP -> Icons.Filled.Android to Palette.Success
    FileKind.DOCUMENT -> Icons.Filled.Description to Palette.OnSurfaceMuted
    FileKind.CODE -> Icons.Filled.Code to Palette.Primary
    FileKind.OTHER -> Icons.Filled.Help to Palette.OnSurfaceFaint
}

/** Type filter: only kinds actually present in this folder get a chip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LazyKindsRow(
    kinds: List<FileKind>,
    active: FileKind?,
    onPick: (FileKind?) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        FilterChip(
            selected = active == null,
            onClick = { onPick(null) },
            label = { Text("全部", fontSize = 12.sp) },
            leadingIcon = if (active == null) {
                { Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp)) }
            } else null,
            colors = chipColors(),
        )
        kinds.filter { it != FileKind.OTHER }.forEach { kind ->
            FilterChip(
                selected = active == kind,
                onClick = { onPick(kind) },
                label = { Text(kind.label, fontSize = 12.sp) },
                leadingIcon = {
                    Icon(kindIcon(kind).first, contentDescription = null, modifier = Modifier.size(15.dp))
                },
                colors = chipColors(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Palette.PrimaryDim,
    selectedLabelColor = Palette.OnSurface,
    containerColor = Palette.SurfaceRaised,
    labelColor = Palette.OnSurfaceMuted,
)

/** The ramp encodes size, so the map ships with a key. */
@Composable
private fun TreemapLegend(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("色块=字节", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
        Palette.treemapRamp.forEach {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(it))
        }
        Text("多→少", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
    }
}

/** Everything the index knows about one entry, plus the delete shortcut. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DetailSheet(
    node: FileEntry,
    folderBytes: Long,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onCopied: suspend (String) -> Unit,
    onPreview: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val sheetScope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.SurfaceBottom) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (node.isDirectory) Icons.Filled.Folder else kindIcon(node).first,
                    contentDescription = null,
                    tint = if (node.isDirectory) Palette.Tertiary else kindIcon(node).second,
                )
                Spacer(Modifier.width(10.dp))
                Text(node.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            MetricRow("大小", "${ByteFormat.human(node.sizeBytes)}（${node.sizeBytes} 字节）")
            Spacer(Modifier.height(8.dp))
            MetricRow("占父目录", ByteFormat.percentText(node.sizeBytes, folderBytes))
            Spacer(Modifier.height(8.dp))
            MetricRow("类型", FileKind.displayLabel(node))
            Spacer(Modifier.height(8.dp))
            MetricRow("修改时间", TimeFormat.fullText(node.lastModifiedMillis))
            Spacer(Modifier.height(8.dp))
            MetricRow(
                "来源",
                if (node.mediaStoreId != null) "媒体库索引" else "文件索引",
                valueColor = if (node.mediaStoreId != null) Palette.Secondary else Palette.OnSurfaceMuted,
            )
            Spacer(Modifier.height(16.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Palette.SurfaceRaised), shape = RoundedCornerShape(10.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        node.path,
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(node.path))
                        sheetScope.launch { onCopied("路径已复制") }
                    }) {
                        Icon(Icons.Filled.InsertLink, contentDescription = "复制路径", tint = Palette.Primary)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            val chips = buildList {
                if (node.isMedia) add("媒体库文件" to Palette.Secondary)
                if (node.isDirectory) add("删除会连同内容一起回收" to Palette.Warning)
                add("删除后可在回收站还原（30 天）" to Palette.Success)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                chips.forEach { (text, color) -> StatusChip(text, color) }
            }
            onPreview?.let { preview ->
                OutlinedButton(onClick = preview, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("预览这个文件")
                }
                Spacer(Modifier.height(10.dp))
            }
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Palette.Danger,
                    contentColor = Color.White,
                ),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("移入回收站")
            }
        }
    }
}
