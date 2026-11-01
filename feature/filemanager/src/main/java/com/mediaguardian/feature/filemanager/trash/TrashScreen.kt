package com.mediaguardian.feature.filemanager.trash

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mediaguardian.core.common.model.TrashEntry
import com.mediaguardian.core.common.model.TrashStrategy
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.EmptyState
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import androidx.compose.material3.ExperimentalMaterial3Api

/**
 * What the bin actually holds. The distinction matters: staged copies still occupy the device and
 * can be restored silently, while system-trashed media needs MediaStore's own dialog both ways.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(
    onBack: () -> Unit,
    viewModel: TrashViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var askEmpty by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onConfirmationResult(result.resultCode == android.app.Activity.RESULT_OK)
    }
    LaunchedEffect(state.pending) { state.pending?.let { launcher.launch(it.request) } }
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
                title = { Text("回收站") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
            )
        },
        bottomBar = {
            if (state.entries.isNotEmpty()) {
                Button(
                    onClick = { askEmpty = true },
                    enabled = !state.busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) { Text("清空回收站") }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            SectionCard(title = "占用情况", subtitle = "系统回收站里的文件不计入本机已释放空间") {
                MetricRow("回收条目", state.entries.size.toString())
                MetricRow("应用回收区占用", ByteFormat.human(state.stagedBytes), valueColor = Palette.Warning)
                Spacer(Modifier.height(10.dp))
                Text(
                    "超过 30 天的副本会自动清除，届时无法还原。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.OnSurfaceFaint,
                )
            }

            Spacer(Modifier.height(12.dp))

            if (state.entries.isEmpty()) {
                EmptyState(title = "回收站是空的", body = "删除文件后可以在这里还原，30 天内有效。")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.entries, key = { it.id }) { entry ->
                        TrashRow(
                            entry = entry,
                            onRestore = { viewModel.restore(entry) },
                            onPurge = { viewModel.purge(entry) },
                        )
                    }
                }
            }
        }
    }

    if (askEmpty) {
        ConfirmAction(
            title = "清空回收站？",
            message = "应用回收区里的 ${ByteFormat.human(state.stagedBytes)} 会立即释放；系统回收站中的媒体需要你在系统对话框里再次确认。",
            confirmLabel = "清空",
            onConfirm = {
                askEmpty = false
                viewModel.emptyBin()
            },
            onDismiss = { askEmpty = false },
        )
    }
}

@Composable
private fun TrashRow(entry: TrashEntry, onRestore: () -> Unit, onPurge: () -> Unit) {
    val (label, color) = when (entry.strategy) {
        TrashStrategy.APP_LOCAL_MOVE -> "应用回收区" to Palette.Primary
        TrashStrategy.SYSTEM_TRASH -> "系统回收站" to Palette.Secondary
        TrashStrategy.DIRECT_DELETE -> "已不可还原" to Palette.Danger
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
            contentDescription = null,
            tint = Palette.OnSurfaceMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                entry.originalPath,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(label, color)
                Text(ByteFormat.human(entry.sizeBytes), style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
            }
        }
        if (entry.isRecoverable || entry.needsConfirmationToRestore) {
            IconButton(onClick = onRestore) {
                Icon(Icons.Filled.RestoreFromTrash, contentDescription = "还原", tint = Palette.Success)
            }
        }
        // A system-trashed row cannot be purged by this app, so that action opens MediaStore's dialog.
        if (entry.strategy != TrashStrategy.DIRECT_DELETE) {
            IconButton(onClick = onPurge) {
                Icon(Icons.Filled.DeleteForever, contentDescription = "彻底删除", tint = Palette.Danger)
            }
        }
    }
}
