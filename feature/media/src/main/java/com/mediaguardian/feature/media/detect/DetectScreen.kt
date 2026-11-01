package com.mediaguardian.feature.media.detect

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mediaguardian.core.common.model.JunkReason
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.media.common.MediaThumbnail
import com.mediaguardian.feature.media.common.label
import kotlin.math.roundToInt

/**
 * The junk sweep. Two lists rather than one blended score, because "this is a screenshot" and "this
 * photo is blurry" lead to different decisions, and a user should never have to guess which one a
 * row came from.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetectScreen(
    onBack: () -> Unit,
    viewModel: DetectViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }

    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onConfirmationResult(result.resultCode == android.app.Activity.RESULT_OK)
    }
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
                title = {
                    Column {
                        Text("截图与废片", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "废片 ${state.junk.size} 张 · 截图 ${state.screenshots.size} 张",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        bottomBar = {
            if (state.marked.isNotEmpty()) {
                Column(Modifier.background(Palette.SurfaceRaised).padding(16.dp)) {
                    Text(
                        "已选 ${state.markedRefs.size} 张 · ${ByteFormat.human(state.markedBytes)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text("删除先进回收站，30 天内可还原", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = viewModel::clearMarks) { Text("取消选择") }
                        Button(onClick = { confirmDelete = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("移入回收站")
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item {
                SectionCard(title = "分析覆盖", subtitle = "只有解码过的图片才有画质判定") {
                    Text(
                        "已分析 ${state.totalImages - state.unanalyzed} / ${state.totalImages} 张，未分析的图片不会出现在废片列表里。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.OnSurfaceMuted,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::analyzeMore, enabled = !state.busy && state.unanalyzed > 0) {
                            Text("补齐分析 ${state.unanalyzed} 张")
                        }
                        if (state.busy) BusyBar(state.progress?.stage ?: "处理中")
                    }
                }
            }

            if (state.junk.isEmpty()) {
                item {
                    SectionCard(title = "疑似废片") {
                        Text(
                            "还没有判定结果。补齐分析后会列出模糊、曝光异常与低分辨率的照片。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                }
            } else {
                item {
                    SectionCard(title = "疑似废片", subtitle = "${state.junk.size} 张 · ${ByteFormat.human(state.junkBytes)}") {
                        Text("判定来自画质信号，不是绝对结论，请展开确认后再删除。", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
                    }
                }
                items(state.junk, key = { "junk-${it.mediaId}" }) { entity ->
                    JunkRow(
                        entity = entity,
                        reasons = state.reasons[entity.mediaId].orEmpty(),
                        marked = entity.mediaId in state.marked,
                        onClick = { viewModel.toggleMark(entity) },
                    )
                }
            }

            if (state.screenshots.isNotEmpty()) {
                item {
                    SectionCard(
                        title = "截图",
                        subtitle = "${state.screenshots.size} 张 · ${ByteFormat.human(state.screenshotBytes)}",
                        action = { TextButton(onClick = viewModel::markAllScreenshots) { Text("全选", color = Palette.Primary) } },
                    ) {
                        Text("按路径、文件名与系统标记识别，判定为截图的不算废片。", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
                    }
                }
                items(state.screenshots, key = { "shot-${it.mediaId}" }) { entity ->
                    JunkRow(
                        entity = entity,
                        reasons = state.reasons[entity.mediaId].orEmpty(),
                        marked = entity.mediaId in state.marked,
                        onClick = { viewModel.toggleMark(entity) },
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        ConfirmAction(
            title = "移入回收站？",
            message = "已选 ${state.markedRefs.size} 张，共 ${ByteFormat.human(state.markedBytes)}。系统会逐批确认。",
            confirmLabel = "移入回收站",
            onConfirm = {
                confirmDelete = false
                viewModel.deleteMarked()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun JunkRow(
    entity: MediaInsightEntity,
    reasons: Set<JunkReason>,
    marked: Boolean,
    onClick: () -> Unit,
) {
    val percent = (entity.junkConfidence * 100).roundToInt()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (marked) Palette.Danger.copy(alpha = 0.12f) else Palette.SurfaceRaised)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box {
            MediaThumbnail(uri = entity.uri, modifier = Modifier.size(56.dp))
            if (marked) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = Palette.Danger,
                    modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(14.dp),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(entity.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (reasons.isEmpty()) {
                    StatusChip(if (entity.isScreenshot) "截图" else "画质", if (entity.isScreenshot) Palette.Secondary else Palette.Warning)
                }
                reasons.forEach { reason ->
                    StatusChip(
                        text = reason.label() + if (reason == JunkReason.SCREENSHOT) "" else " ${percent}%",
                        color = if (reason == JunkReason.SCREENSHOT) Palette.Secondary else Palette.Warning,
                    )
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(ByteFormat.human(entity.sizeBytes), style = MaterialTheme.typography.bodyMedium)
            Text(
                "${entity.widthPx}x${entity.heightPx}",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
            )
        }
    }
}
