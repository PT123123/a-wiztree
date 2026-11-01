package com.mediaguardian.feature.filemanager.live

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.feature.filemanager.navigation.browserRoute
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.EmptyState
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.ShareBar
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.filemanager.explorer.TreemapView
import kotlinx.coroutines.launch

/**
 * The live counterpart of the Explorer: the treemap redraws while the walk is still running, using
 * the in-memory roll-ups rather than the finished index (ADR-0004). Deleting stays in the Explorer,
 * where every byte has been confirmed and persisted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScanScreen(
    onBack: () -> Unit,
    onOpenExplorer: (String) -> Unit,
    onOpenBrowser: (String) -> Unit,
    viewModel: LiveScanViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshAccess()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshAccess() }

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("实时占比图")
                        Text(
                            state.folderPath.ifEmpty { "未开始" },
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(
                        onClick = {
                            val parent = state.breadcrumb.dropLast(1).lastOrNull()
                            if (state.atRoot) onBack() else viewModel.jumpTo(parent)
                        },
                    ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一级") }
                },
                actions = {
                    // The live tree is a roll-up, so it cannot delete: hand the user the real browser
                    // on the same path, which reads the disk as it is now rather than as scanned.
                    IconButton(
                        onClick = {
                            if (state.folderPath.isEmpty()) {
                                scope.launch { snackbar.showSnackbar("还没有进入任何目录") }
                            } else {
                                onOpenBrowser(browserRoute(state.folderPath))
                            }
                        },
                    ) {
                        Icon(
                            Icons.Filled.FolderOpen,
                            contentDescription = "在文件管理器中打开当前目录",
                            tint = if (state.folderPath.isEmpty()) Palette.OnSurfaceFaint else Palette.Primary,
                        )
                    }
                    // The finished index is the secondary jump: it is the only view with restore records.
                    IconButton(
                        onClick = {
                            val snapshotId = state.openInExplorerSnapshotId
                            val route = snapshotId?.let { viewModel.explorerRouteFor(it) }
                            when {
                                route != null -> onOpenExplorer(route)
                                state.scanning -> scope.launch { snackbar.showSnackbar("当前目录尚未写入索引，等本轮扫描结束后可跳转") }
                                else -> scope.launch { snackbar.showSnackbar("这个目录还没有已完成的扫描索引，无法跳转") }
                            }
                        },
                    ) {
                        Icon(
                            Icons.Filled.OpenInFull,
                            contentDescription = "在已索引视图中打开当前目录",
                            tint = if (state.openInExplorerSnapshotId != null) Palette.Primary else Palette.OnSurfaceFaint,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            RunStatusCard(state = state, viewModel = viewModel)

            Spacer(Modifier.height(12.dp))

            if (state.tree.rootPath.isEmpty() && state.children.isEmpty()) {
                EmptyState(
                    title = "还没有正在进行的扫描",
                    body = "在上方选一个卷开始，占比图会在遍历的同时逐块长出来。",
                )
                Spacer(Modifier.height(24.dp))
                return@Column
            }

            Breadcrumb(
                nodes = state.breadcrumb,
                onJump = { node -> viewModel.jumpTo(node) },
            )

            Spacer(Modifier.height(10.dp))

            SectionCard(
                title = state.folderName.ifEmpty { "占比图" },
                subtitle = "${state.dirCount} 个文件夹 · ${state.fileCount} 个下级目录 · 已扫出 ${ByteFormat.human(state.folderBytes)}",
                action = {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (state.folderPath.isNotEmpty()) {
                            TextButton(
                                onClick = { onOpenBrowser(browserRoute(state.folderPath)) },
                            ) { Text("真实目录打开", style = MaterialTheme.typography.labelMedium, color = Palette.Primary) }
                        }
                        state.openInExplorerSnapshotId?.let { snapshotId ->
                            TextButton(
                                onClick = { viewModel.explorerRouteFor(snapshotId)?.let(onOpenExplorer) },
                            ) { Text("索引视图", style = MaterialTheme.typography.labelMedium, color = Palette.OnSurfaceMuted) }
                        }
                    }
                },
            ) {
                TreemapView(
                    nodes = state.children,
                    selectedPath = state.focus?.path,
                    marked = emptySet(),
                    onNodeClick = viewModel::open,
                    onNodeLongClick = viewModel::open,
                    emptyMessage = state.treemapEmptyMessage,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.SurfaceSunken),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "轻点色块即跳转到该目录并展开",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TreemapLegend()
                    }
                }
            }

            state.focus?.let { node ->
                FocusCard(
                    node = node,
                    folderBytes = state.folderBytes,
                    onClear = viewModel::clearFocus,
                    onOpenInBrowser = { onOpenBrowser(browserRoute(node.path)) },
                )
            }

            Spacer(Modifier.height(12.dp))

            SectionCard(title = "本级明细", subtitle = "按已扫出字节倒序") {
                state.children.take(20).forEach { node ->
                    ChildRow(
                        node = node,
                        folderBytes = state.folderBytes,
                        focused = state.focus?.path == node.path,
                        onClick = { viewModel.open(node) },
                    )
                }
                if (state.children.isEmpty()) {
                    Text(
                        state.treemapEmptyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.OnSurfaceMuted,
                    )
                }
                if (state.children.size > 20) {
                    Text(
                        "另有 ${state.children.size - 20} 项未列出，色块面积仍按真实字节计算",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RunStatusCard(state: LiveUiState, viewModel: LiveScanViewModel) {
    SectionCard(
        title = "扫描状态",
        subtitle = when {
            state.scanning -> "遍历进行中，每推进一批文件就重画一次"
            state.tree.done -> "本轮已结束，共 ${state.tree.dirCount} 个目录"
            else -> "选择卷即可开始，无需等待扫描结束"
        },
        action = {
            if (state.scanning) TextButton(onClick = viewModel::cancelScan) { Text("停止", color = Palette.Danger) }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusChip(
                when {
                    state.scanning -> "实时扫描中"
                    state.tree.done -> "已完成"
                    else -> "空闲"
                },
                when {
                    state.scanning -> Palette.Success
                    state.tree.done -> Palette.Primary
                    else -> Palette.OnSurfaceFaint
                },
            )
            StatusChip(
                if (state.tree.mode == AccessMode.WHOLE_VOLUME) "全盘遍历" else "部分视图",
                if (state.tree.mode == AccessMode.WHOLE_VOLUME) Palette.Success else Palette.Warning,
            )
        }

        Spacer(Modifier.height(10.dp))

        state.progress?.let { progress ->
            BusyBar(
                label = "已扫 ${ByteFormat.human(progress.scannedBytes)} · ${progress.visitedFiles} 个文件 · ${progress.visitedDirectories} 个目录",
                detail = progress.currentPath,
            )
            Spacer(Modifier.height(10.dp))
        }

        if (!state.scanning) {
            SwitchRow(
                checked = state.includeAppSpecificDirs,
                onCheckedChange = viewModel::setIncludeAppSpecificDirs,
                label = "包含 Android/data 等应用目录",
            )
            Spacer(Modifier.height(8.dp))
            state.volumes.forEach { volume ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(volume.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            volume.rootPath,
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                        )
                    }
                    TextButton(onClick = { viewModel.startScan(volume.rootPath) }) { Text("扫描并展开", color = Palette.Primary) }
                }
            }
        }
    }
}

@Composable
private fun Breadcrumb(nodes: List<FileEntry>, onJump: (FileEntry?) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        nodes.forEachIndexed { index, node ->
            Text(
                node.name,
                style = MaterialTheme.typography.labelMedium,
                color = if (index == nodes.lastIndex) Palette.Primary else Palette.OnSurfaceMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onJump(node) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            if (index != nodes.lastIndex) {
                Text("/", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
            }
        }
    }
}

@Composable
private fun FocusCard(
    node: FileEntry,
    folderBytes: Long,
    onClear: () -> Unit,
    onOpenInBrowser: () -> Unit,
) {
    Spacer(Modifier.height(12.dp))
    SectionCard(
        title = node.name,
        subtitle = node.path,
        action = { TextButton(onClick = onClear) { Text("关闭", color = Palette.OnSurfaceMuted) } },
    ) {
        MetricRow("字节", ByteFormat.compact(node.sizeBytes))
        MetricRow("占本级", ByteFormat.percentText(node.sizeBytes, folderBytes))
        MetricRow("类型", if (node.isDirectory) "目录（含下级）" else "文件")
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = onOpenInBrowser) { Text("在文件管理器中打开并删除", color = Palette.Primary) }
    }
}

@Composable
private fun ChildRow(node: FileEntry, folderBytes: Long, focused: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (node.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
            contentDescription = null,
            tint = if (node.isDirectory) Palette.Tertiary else Palette.OnSurfaceMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(node.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ShareBar(
                fraction = if (folderBytes <= 0) 0f else node.sizeBytes.toFloat() / folderBytes.toFloat(),
                color = if (focused) Palette.Primary else Palette.Tertiary,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            ByteFormat.human(node.sizeBytes),
            style = MaterialTheme.typography.labelMedium,
            color = Palette.Primary,
        )
    }
}

@Composable
private fun SwitchRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TreemapLegend() {
    Box(
        Modifier
            .width(84.dp)
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(Palette.treemapColor(0, 10), Palette.treemapColor(9, 10)),
                ),
            ),
    )
    Text("多→少", style = MaterialTheme.typography.labelSmall, fontSize = 9.sp, color = Palette.OnSurfaceFaint)
}
