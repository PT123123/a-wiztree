package com.mediaguardian.feature.filemanager.scan

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanPhase
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.data.db.ScanRunEntity
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.EmptyState
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.filemanager.navigation.explorerRoute
import androidx.compose.material3.ExperimentalMaterial3Api

/**
 * The scan hub: what access the device grants, which volumes exist, how far the current walk got,
 * and what the last index said. Everything downstream reads the snapshot chosen here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(
    onOpenExplorer: (String) -> Unit,
    onOpenLive: () -> Unit,
    onOpenTrash: () -> Unit,
    viewModel: ScanViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // "All files access" is a settings page with no result, so access is re-read on every resume.
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshAccess()
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refreshAccess()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshAccess() }

    // The explorer reads a snapshot id off the route, so the finished run wins over the last one.
    val snapshotId = (state.phase as? ScanPhase.Indexed)?.snapshotId ?: state.lastRun?.id
    val runMode = state.lastRun?.mode?.let { raw -> runCatching { AccessMode.valueOf(raw) }.getOrDefault(state.snapshot.mode) }
        ?: state.snapshot.mode
    val partialRun = state.lastRun?.partial ?: (runMode != AccessMode.WHOLE_VOLUME)

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("文件管理") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                actions = {
                    IconButton(onClick = onOpenTrash) {
                        Icon(Icons.Filled.Delete, contentDescription = "回收站")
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
            Spacer(Modifier.height(8.dp))
            AccessCard(
                state = state,
                onAskAllFiles = { settingsLauncher.launch(viewModel.allFilesAccessIntent()) },
                onAskMedia = { mediaPermissionLauncher.launch(viewModel.missingMediaPermissions().toTypedArray()) },
            )

            Spacer(Modifier.height(14.dp))

            ScanCard(state = state, viewModel = viewModel, onOpenLive = onOpenLive)

            Spacer(Modifier.height(14.dp))

            if (snapshotId != null && state.largestFiles.isNotEmpty()) {
                LastRunCard(
                    run = state.lastRun,
                    onOpen = { onOpenExplorer(explorerRoute(snapshotId, "", runMode, partialRun)) },
                )

                Spacer(Modifier.height(14.dp))

                SectionCard(title = "最大的文件", subtitle = "点击进入该文件所在目录的占比图") {
                    state.largestFiles.take(25).forEach { entry ->
                        LargestRow(
                            entry = entry,
                            totalBytes = state.lastRun?.totalBytes ?: entry.sizeBytes,
                            onClick = {
                                onOpenExplorer(
                                    explorerRoute(
                                        snapshotId = snapshotId,
                                        path = entry.path.substringBeforeLast('/'),
                                        mode = runMode,
                                        partial = partialRun,
                                    ),
                                )
                            },
                        )
                    }
                }
            } else if (state.phase is ScanPhase.Idle) {
                EmptyState(
                    title = "还没有索引",
                    body = if (state.snapshot.mode == AccessMode.NONE) {
                        "先授予存储权限，再选一个卷开始扫描。"
                    } else {
                        "选一个卷开始扫描，结果会保存下来。"
                    },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ScanCard(state: ScanUiState, viewModel: ScanViewModel, onOpenLive: () -> Unit) {
    SectionCard(title = "扫描", subtitle = "索引保存后再次打开无需重扫") {
        SwitchRow(
            checked = state.includeAppSpecificDirs,
            onCheckedChange = viewModel::setIncludeAppSpecificDirs,
            label = "包含 Android/data 等应用目录",
            detail = "部分系统目录即使授权也无法读取，扫描结果会少于设置里的占用",
        )
        Spacer(Modifier.height(10.dp))
        state.volumes.forEach { volume ->
            VolumeRow(
                label = volume.label,
                rootPath = volume.rootPath,
                usedBytes = volume.usedBytes,
                totalBytes = volume.totalBytes,
                enabled = !state.scanning,
                onScan = { viewModel.startScan(volume.rootPath) },
                onScanLive = {
                    viewModel.startScan(volume.rootPath)
                    onOpenLive()
                },
            )
        }
        when (val phase = state.phase) {
            is ScanPhase.Walking -> {
                Spacer(Modifier.height(10.dp))
                BusyBar(
                    label = "正在遍历 ${phase.progress.visitedFiles + phase.progress.visitedDirectories} 项 · ${ByteFormat.human(phase.progress.scannedBytes)}",
                    detail = phase.progress.currentPath,
                )
                Row {
                    TextButton(onClick = viewModel::cancelScan) { Text("停止扫描", color = Palette.Danger) }
                    TextButton(onClick = onOpenLive) { Text("看实时占比图", color = Palette.Primary) }
                }
            }
            is ScanPhase.Failed -> Text(
                phase.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Danger,
                modifier = Modifier.padding(top = 8.dp),
            )
            else -> Unit
        }
    }
}

@Composable
private fun AccessCard(
    state: ScanUiState,
    onAskAllFiles: () -> Unit,
    onAskMedia: () -> Unit,
) {
    val (label, color) = when (state.snapshot.mode) {
        AccessMode.WHOLE_VOLUME -> "全盘可遍历" to Palette.Success
        AccessMode.MEDIA_STORE -> "仅媒体库" to Palette.Warning
        AccessMode.SAF_TREE -> "已选目录" to Palette.Warning
        AccessMode.NONE -> "无存储权限" to Palette.Danger
    }
    SectionCard(title = "访问权限", subtitle = "决定能看到多少文件") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusChip(label, color)
            Text(
                when (state.snapshot.mode) {
                    AccessMode.WHOLE_VOLUME -> "可以像 WizTree 一样遍历每个目录。"
                    AccessMode.MEDIA_STORE -> "只能看到已索引的媒体与下载目录，占比会偏小。"
                    AccessMode.SAF_TREE -> "只能看到你手动授权的子树。"
                    AccessMode.NONE -> "授予“所有文件访问”才能获得真实的全盘占比。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.OnSurfaceMuted,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))
        if (!state.snapshot.hasAllFilesAccess) {
            Button(onClick = onAskAllFiles, modifier = Modifier.fillMaxWidth()) { Text("打开所有文件访问设置") }
            Spacer(Modifier.height(8.dp))
        }
        if (!state.snapshot.hasMediaPermission) {
            OutlinedButton(onClick = onAskMedia, modifier = Modifier.fillMaxWidth()) { Text("允许读取媒体") }
        }
        if (state.snapshot.hasAllFilesAccess) {
            Text(
                "已授权，返回本页会自动刷新。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
            )
        }
    }
}

@Composable
private fun SwitchRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun VolumeRow(
    label: String,
    rootPath: String,
    usedBytes: Long,
    totalBytes: Long,
    enabled: Boolean,
    onScan: () -> Unit,
    onScanLive: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(
                "$rootPath · 已用 ${ByteFormat.human(usedBytes)} / ${ByteFormat.human(totalBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(onClick = onScanLive, enabled = enabled) { Text("实时占比") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onScan, enabled = enabled) { Text("扫描") }
    }
}

@Composable
private fun LastRunCard(run: ScanRunEntity?, onOpen: () -> Unit) {
    if (run == null) return
    SectionCard(
        title = "上次索引",
        subtitle = run.rootPath,
        action = { TextButton(onClick = onOpen) { Text("打开占比图", color = Palette.Primary) } },
    ) {
        MetricRow("总大小", ByteFormat.human(run.totalBytes))
        MetricRow("文件 / 目录", "${run.fileCount} / ${run.directoryCount}")
        MetricRow("遍历方式", if (run.partial) "部分（${run.mode}）" else "全盘（${run.mode}）")
    }
}

@Composable
private fun LargestRow(entry: FileEntry, totalBytes: Long, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
            contentDescription = null,
            tint = if (entry.isDirectory) Palette.Tertiary else Palette.OnSurfaceMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                entry.path,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            "${ByteFormat.human(entry.sizeBytes)} · ${ByteFormat.percentText(entry.sizeBytes, totalBytes)}",
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.Primary,
        )
    }
}
