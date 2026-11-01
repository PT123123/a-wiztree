package com.mediaguardian.feature.media.hub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette

/**
 * The media half of the app. Nothing here edits files: it seeds the library view the other three
 * screens work from, because importing metadata is instant while decoding pixels is not.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaHubScreen(
    onOpenCluster: () -> Unit,
    onOpenCategory: () -> Unit,
    onOpenDetect: () -> Unit,
    onOpenCompress: () -> Unit,
    viewModel: MediaHubViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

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
                title = { Text("媒体管家") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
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

            SectionCard(title = "媒体库", subtitle = "只读取系统已索引的图像与视频") {
                MetricRow("条目", "${state.mediaCount}（图片 ${state.images.size} · 视频 ${state.videos.size}）")
                MetricRow("占用", ByteFormat.human(state.libraryBytes), valueColor = Palette.Primary)
                MetricRow("已分析", "${state.images.size - state.unanalyzed} / ${state.images.size}")
                MetricRow("截图", "${state.screenshots.size} 张", valueColor = Palette.Secondary)
                MetricRow(
                    "疑似废片",
                    "${state.junk.size} 张 · ${ByteFormat.human(state.reclaimableByJunk)}",
                    valueColor = if (state.junk.isEmpty()) Palette.OnSurface else Palette.Warning,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::importLibrary, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                        Text("刷新媒体库")
                    }
                    OutlinedButton(onClick = viewModel::analyze, enabled = !state.busy && state.unanalyzed > 0, modifier = Modifier.weight(1f)) {
                        Text("分析 ${state.unanalyzed} 张")
                    }
                }
                state.progress?.let {
                    if (it.total > 0) {
                        Spacer(Modifier.height(10.dp))
                        BusyBar(label = "${it.stage} ${it.done}/${it.total}", progress = it.done.toFloat() / it.total.toFloat())
                    } else {
                        Spacer(Modifier.height(10.dp))
                        BusyBar(it.stage)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            ToolCard(
                title = "相似照片与连拍",
                body = "感知哈希去重，按连拍时间窗与相册目录聚类，每组保留最好的一张。",
                badge = if (state.clusterCount > 0) "${state.clusterCount} 组已聚类" else "需要先分析",
                badgeColor = if (state.clusterCount > 0) Palette.Success else Palette.OnSurfaceFaint,
                icon = { Icon(Icons.Filled.MergeType, contentDescription = null, tint = Palette.Primary) },
                onOpen = onOpenCluster,
            )
            Spacer(Modifier.height(12.dp))
            ToolCard(
                title = "照片归类",
                body = "按来源分成截图、社交另存、相机拍摄等九类，并从 EXIF 补采定位与机型。",
                badge = when {
                    state.images.isEmpty() -> "需要先刷新媒体库"
                    state.provenancePending > 0 -> "${state.provenancePending} 张待补采"
                    else -> "定位与机型已读齐"
                },
                badgeColor = if (state.provenancePending > 0 && state.images.isNotEmpty()) Palette.Warning else Palette.OnSurfaceFaint,
                icon = { Icon(Icons.Filled.Category, contentDescription = null, tint = Palette.Primary) },
                onOpen = onOpenCategory,
            )
            Spacer(Modifier.height(12.dp))
            ToolCard(
                title = "截图与废片识别",
                body = "模糊、过曝、低分辨率、平铺色直方图判定的截图，都能批量回收。",
                badge = "${state.junk.size + state.screenshots.size} 条待处理",
                badgeColor = Palette.Warning,
                icon = { Icon(Icons.Filled.ImageSearch, contentDescription = null, tint = Palette.Tertiary) },
                onOpen = onOpenDetect,
            )
            Spacer(Modifier.height(12.dp))
            ToolCard(
                title = "图片与视频压缩",
                body = "图片按长边与 JPEG 质量重编码；视频用 MediaCodec 解码再编成更小的副本。原件先进回收站。",
                badge = when {
                    state.videos.isEmpty() -> "需要先刷新媒体库"
                    state.transcodableVideos == 0 -> "视频无文件路径，转不了"
                    else -> "${state.transcodableVideos} 个视频可转码"
                },
                badgeColor = when {
                    state.transcodableVideos > 0 -> Palette.Success
                    else -> Palette.OnSurfaceFaint
                },
                icon = { Icon(Icons.Filled.Compress, contentDescription = null, tint = Palette.Secondary) },
                onOpen = onOpenCompress,
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** TopAppBar is experimental material3 in this BOM; the opt-in is on the screen. */
@Composable
private fun ToolCard(
    title: String,
    body: String,
    badge: String,
    badgeColor: Color,
    icon: @Composable () -> Unit,
    onOpen: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            icon()
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = Palette.OnSurfaceMuted)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusChip(badge, badgeColor)
                    TextButton(onClick = onOpen) { Text("打开", color = Palette.Primary) }
                }
            }
        }
    }
}
