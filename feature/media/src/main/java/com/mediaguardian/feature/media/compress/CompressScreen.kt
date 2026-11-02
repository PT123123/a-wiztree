package com.mediaguardian.feature.media.compress

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.data.repository.CompressOutcomeState
import com.mediaguardian.core.data.repository.ImageCompressSettings
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.media.common.MediaThumbnail
import kotlin.math.roundToInt

/** Long-edge presets, offered as steps because a free-form pixel target is not a choice people make. */
private val LONG_EDGE_STEPS = listOf(1024, 1280, 1920, 2560, 3840)

/**
 * JPEG quality, labelled by what it trades rather than by the number: the same wording the video
 * side uses for its own quality knob, so the two settings cards read the same way.
 */
private val IMAGE_QUALITY_STEPS = listOf(
    92 to "更清晰",
    82 to "标准",
    70 to "更省空间",
    60 to "最小",
)

/** Video presets: the long edge is what decides whether a clip still looks sharp on the phone. */
private val VIDEO_EDGE_STEPS = listOf(640, 1280, 1920, 2560)

/** Bits per pixel per frame, labelled by what the user is trading rather than by the number. */
private val VIDEO_QUALITY_STEPS = listOf(
    0.04 to "更省空间",
    0.06 to "标准",
    0.10 to "更清晰",
)

/**
 * Frame-rate caps. "跟源" is first because a cap can only lower the rate: asking a 24 fps clip for
 * 30 fps would mean inventing frames it never had.
 */
private val VIDEO_FPS_STEPS = listOf(
    0 to "跟源",
    30 to "30 帧",
    24 to "24 帧",
)

private const val ONE_GB = 1024L * 1024L * 1024L

/**
 * Image and video re-encode, one screen.
 *
 * Videos keep their own settings because the knobs differ (a bitrate budget, not a JPEG quality) and
 * because a batch takes minutes rather than seconds — hence the 停止 button next to the selection bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompressScreen(
    onBack: () -> Unit,
    viewModel: CompressViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmCompress by remember { mutableStateOf(false) }
    var confirmTranscode by remember { mutableStateOf(false) }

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
                        Text("压缩与体积", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "已释放约 ${ByteFormat.human(state.savedBytes)}",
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
            val selectedImages = state.markedRefs.size
            val selectedVideos = state.markedVideoRefs.size
            if (selectedImages + selectedVideos > 0) {
                Column(Modifier.background(Palette.SurfaceRaised).padding(16.dp)) {
                    state.progress?.let { progress ->
                        BusyBar(
                            label = progress.stage,
                            detail = if (progress.total > 0) "${progress.done}/${progress.total}" else null,
                            progress = progress.fraction.takeIf { it > 0f },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (selectedImages > 0) {
                        Text(
                            "图片 ${selectedImages} 张 · ${ByteFormat.human(state.markedBytes)}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (state.settings.keepOriginal) "保留原图，压缩副本另存为同名 .mg 文件" else "原图先进回收站，确认效果后再清空",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                    if (selectedVideos > 0) {
                        Text(
                            "视频 ${selectedVideos} 个 · ${ByteFormat.human(state.markedVideoBytes)}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (state.videoSettings.keepOriginal) "保留原片，副本另存为 .mg.mp4" else "原片先进回收站；一个片段要跑几分钟，可随时停止",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                viewModel.clearMarks()
                                viewModel.clearVideoMarks()
                            },
                            enabled = !state.busy,
                        ) { Text("取消选择") }
                        if (state.busy) {
                            Button(onClick = viewModel::cancelWork, modifier = Modifier.weight(1f)) { Text("停止") }
                        } else {
                            if (selectedImages > 0) {
                                Button(onClick = { confirmCompress = true }, modifier = Modifier.weight(1f)) { Text("压缩图片") }
                            }
                            if (selectedVideos > 0) {
                                Button(onClick = { confirmTranscode = true }, modifier = Modifier.weight(1f)) { Text("转码视频") }
                            }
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
                SectionCard(
                    title = "图片重编码设置",
                    subtitle = "生成同名 .mg 副本；旁边已有同名副本时另存编号文件，原图按下方策略处理",
                ) {
                    val edgeIndex = LONG_EDGE_STEPS.indexOf(state.settings.maxLongEdgePx)
                        .let { if (it < 0) 2 else it }
                    Text("长边上限：${LONG_EDGE_STEPS[edgeIndex]} px", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = edgeIndex.toFloat(),
                        onValueChange = { viewModel.setLongEdgePx(LONG_EDGE_STEPS[it.roundToInt().coerceIn(LONG_EDGE_STEPS.indices)]) },
                        valueRange = 0f..(LONG_EDGE_STEPS.size - 1).toFloat(),
                        steps = LONG_EDGE_STEPS.size - 2,
                    )
                    Text("画质", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IMAGE_QUALITY_STEPS.forEach { (quality, name) ->
                            FilterChip(
                                selected = state.settings.jpegQuality == quality,
                                onClick = { viewModel.setQuality(quality) },
                                label = { Text(name) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("保留原图", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = state.settings.keepOriginal, onCheckedChange = viewModel::setKeepOriginal)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "普通照片写成 JPEG；带透明像素的照片保持 PNG（PNG 无损，画质档位对它不生效）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                    )
                }
            }

            item {
                SectionCard(title = "挑选要压缩的图片", subtitle = "按体积从大到小列出最近导入的图片") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.markUntil(ONE_GB) }, enabled = !state.busy) { Text("凑够 1 GB") }
                        TextButton(onClick = { viewModel.markUntil(5 * ONE_GB) }, enabled = !state.busy) { Text("凑够 5 GB") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "照片压完多大取决于画面本身，所以这里只给目标尺寸与质量；实际省下多少在压缩后逐张列出。",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                    )
                    if (state.images.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "媒体库里还没有图片记录，请先回首页执行“刷新媒体库”。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                }
            }

            items(state.images, key = { "img-${it.mediaId}" }) { entity ->
                ImageRow(
                    entity = entity,
                    marked = entity.mediaId in state.marked,
                    job = state.imageJobs[entity.mediaId],
                    settings = state.settings,
                    onClick = { viewModel.toggleMark(entity) },
                )
            }

            if (state.imageResults.isNotEmpty()) {
                item {
                    SectionCard(title = "本轮压缩结果", subtitle = "每张照片各自的去向") {
                        state.imageResults.forEach { result ->
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    result.ref.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    when (result.state) {
                                        CompressOutcomeState.DONE -> "省 ${ByteFormat.human(result.savedBytes)}"
                                        CompressOutcomeState.SKIPPED -> "已跳过"
                                        CompressOutcomeState.FAILED -> "失败"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when (result.state) {
                                        CompressOutcomeState.DONE -> Palette.Success
                                        CompressOutcomeState.SKIPPED -> Palette.OnSurfaceFaint
                                        CompressOutcomeState.FAILED -> Palette.Warning
                                    },
                                )
                            }
                            val detail = when (result.state) {
                                CompressOutcomeState.DONE ->
                                    "${result.widthPx}×${result.heightPx} · ${result.format} · 副本 ${ByteFormat.human(result.outputBytes)}"
                                else -> result.reason
                            }
                            detail?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
                            }
                        }
                    }
                }
            }

            if (state.resultNotes.isNotEmpty()) {
                item {
                    SectionCard(title = "本轮提示") {
                        state.resultNotes.distinct().take(6).forEach {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "视频转码设置",
                    subtitle = "解码后重编码为 .mg.mp4 副本；旁边已有同名副本时另存编号文件，原片按下方策略处理",
                ) {
                    val edgeIndex = VIDEO_EDGE_STEPS.indexOf(state.videoSettings.targetLongEdgePx)
                        .let { if (it < 0) 1 else it }
                    Text("长边上限：${VIDEO_EDGE_STEPS[edgeIndex]} px", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = edgeIndex.toFloat(),
                        onValueChange = {
                            viewModel.setVideoLongEdgePx(VIDEO_EDGE_STEPS[it.roundToInt().coerceIn(VIDEO_EDGE_STEPS.indices)])
                        },
                        valueRange = 0f..(VIDEO_EDGE_STEPS.size - 1).toFloat(),
                        steps = VIDEO_EDGE_STEPS.size - 2,
                    )
                    Text("画质取向", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VIDEO_QUALITY_STEPS.forEach { (bitsPerPixel, name) ->
                            FilterChip(
                                selected = state.videoSettings.bitsPerPixel == bitsPerPixel,
                                onClick = { viewModel.setVideoBitsPerPixel(bitsPerPixel) },
                                label = { Text(name) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("帧率", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VIDEO_FPS_STEPS.forEach { (fps, name) ->
                            FilterChip(
                                selected = state.videoSettings.maxFps == fps,
                                onClick = { viewModel.setVideoMaxFps(fps) },
                                label = { Text(name) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("保留原片", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(
                            checked = state.videoSettings.keepOriginal,
                            onCheckedChange = viewModel::setKeepOriginalVideo,
                        )
                    }
                }
            }

            item {
                SectionCard(
                    title = "视频",
                    subtitle = "读码率与时长，按上面的设置估算目标体积",
                    action = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = viewModel::estimateVideos, enabled = !state.busy) {
                                Text("估算", color = Palette.Primary)
                            }
                            FilterChip(
                                selected = false,
                                onClick = viewModel::markWorthwhileVideos,
                                enabled = !state.busy && state.videos.any { it.estimate?.worthwhile == true },
                                label = { Text("标记值得转码") },
                            )
                        }
                    },
                ) {
                    if (state.videos.isEmpty()) {
                        Text(
                            "媒体库里没有视频记录，请先回首页执行“刷新媒体库”。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.OnSurfaceMuted,
                        )
                    } else {
                        if (state.busy && state.marked.isEmpty() && state.markedVideos.isEmpty()) {
                            // 估算时底栏不出现，进度只能在这里说。
                            BusyBar(state.progress?.stage ?: "处理中")
                            Spacer(Modifier.height(6.dp))
                        }
                        MetricRow("预计可省", ByteFormat.human(state.estimatedVideoSaving), valueColor = Palette.Secondary)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "点一行即可加入待转码；副本不比原片小时会被丢弃，中途停止也会删掉半成品。",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                        )
                    }
                }
            }

            items(state.videos, key = { "vid-${it.ref.id}" }) { row ->
                VideoClipRow(
                    row = row,
                    marked = row.ref.id in state.markedVideos,
                    job = state.videoJobs[row.ref.id],
                    onClick = { viewModel.toggleVideoMark(row) },
                )
            }

            if (state.videoResults.isNotEmpty()) {
                item {
                    SectionCard(title = "本轮转码结果", subtitle = "每个片段各自的去向") {
                        state.videoResults.forEach { result ->
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    result.ref.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    when (result.state) {
                                        CompressOutcomeState.DONE -> "省 ${ByteFormat.human(result.savedBytes)}"
                                        CompressOutcomeState.SKIPPED -> "已跳过"
                                        CompressOutcomeState.FAILED -> "失败"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when (result.state) {
                                        CompressOutcomeState.DONE -> Palette.Success
                                        CompressOutcomeState.SKIPPED -> Palette.OnSurfaceFaint
                                        CompressOutcomeState.FAILED -> Palette.Warning
                                    },
                                )
                            }
                            val detail = when (result.state) {
                                CompressOutcomeState.DONE ->
                                    "${result.widthPx}×${result.heightPx} · ${result.bitrateBps / 1_000} kbps · " +
                                        "${result.fps} 帧 · 副本 ${ByteFormat.human(result.outputBytes)}"
                                else -> result.reason
                            }
                            detail?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmCompress) {
        ConfirmAction(
            title = "压缩所选 ${state.markedRefs.size} 张？",
            message = buildString {
                append("长边 ${state.settings.maxLongEdgePx} px，质量 ${state.settings.jpegQuality}。")
                append("副本写成同名的 .mg 文件；旁边已有同名副本时另存编号文件。")
                append(
                    if (state.settings.keepOriginal) "原图会被保留。" else "原图会先进回收站，看到效果前不要清空回收站。",
                )
                append("压完不比原图小的副本会被丢弃。")
            },
            confirmLabel = "开始压缩",
            onConfirm = {
                confirmCompress = false
                viewModel.compressMarked()
            },
            onDismiss = { confirmCompress = false },
        )
    }

    if (confirmTranscode) {
        ConfirmAction(
            title = "转码所选 ${state.markedVideoRefs.size} 个视频？",
            message = buildString {
                append("长边 ${state.videoSettings.targetLongEdgePx} px，画质取向 ${state.videoSettings.bitsPerPixel} bpp。")
                append(
                    if (state.videoSettings.maxFps <= 0) "帧率跟源片。" else "帧率压到 ${state.videoSettings.maxFps} 帧。",
                )
                append(
                    if (state.videoSettings.keepOriginal) "原片会被保留。" else "原片会先进回收站，看到效果前不要清空回收站。",
                )
                append("一个片段要跑几分钟，屏幕保持点亮。")
            },
            confirmLabel = "开始转码",
            onConfirm = {
                confirmTranscode = false
                viewModel.transcodeMarkedVideos()
            },
            onDismiss = { confirmTranscode = false },
        )
    }
}

/**
 * One photo in the list: what it is, what the settings will make of it, and how its own
 * re-encode went. The target line is a rule, not a measurement — a photo's byte size depends on
 * its content, so the list promises a size and a quality rather than a fake byte count.
 */
@Composable
private fun ImageRow(
    entity: MediaInsightEntity,
    marked: Boolean,
    job: CompressJob?,
    settings: ImageCompressSettings,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (marked) Palette.Primary.copy(alpha = 0.14f) else Palette.SurfaceRaised)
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
                    tint = Palette.Primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(14.dp),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(entity.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (entity.path == null) "无文件路径，需要所有文件访问权限" else "${entity.widthPx}x${entity.heightPx}",
                style = MaterialTheme.typography.labelSmall,
                color = if (entity.path == null) Palette.Warning else Palette.OnSurfaceFaint,
            )
            Text(
                imageTargetLine(entity, settings),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceFaint,
            )
            job?.let { current ->
                Text(
                    imageJobLine(current),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (current.stage) {
                        CompressStage.RUNNING -> Palette.Primary
                        CompressStage.DONE -> Palette.Success
                        CompressStage.FAILED -> Palette.Warning
                        else -> Palette.OnSurfaceFaint
                    },
                )
            }
        }
        job?.let { current ->
            StatusChip(
                when (current.stage) {
                    CompressStage.QUEUED -> "排队中"
                    CompressStage.RUNNING -> "重编码中"
                    CompressStage.DONE -> "已完成"
                    CompressStage.SKIPPED -> "已跳过"
                    CompressStage.FAILED -> "失败"
                },
                when (current.stage) {
                    CompressStage.RUNNING -> Palette.Primary
                    CompressStage.DONE -> Palette.Success
                    CompressStage.FAILED -> Palette.Warning
                    else -> Palette.OnSurfaceFaint
                },
            )
        }
        Text(ByteFormat.human(entity.sizeBytes), style = MaterialTheme.typography.bodyMedium)
    }
}

/** What the settings will do to this photo, said in one line. */
private fun imageTargetLine(entity: MediaInsightEntity, settings: ImageCompressSettings): String {
    val sourceLongEdge = maxOf(entity.widthPx, entity.heightPx)
    val edge = if (sourceLongEdge > settings.maxLongEdgePx) {
        "长边 $sourceLongEdge → ${settings.maxLongEdgePx} px"
    } else {
        "长边 ≤ ${settings.maxLongEdgePx} px"
    }
    return "$edge · 质量 ${settings.jpegQuality}"
}

/** What a photo's own line says about it, in the words the user would use. */
private fun imageJobLine(job: CompressJob): String = when (job.stage) {
    CompressStage.QUEUED -> "排队中"
    CompressStage.RUNNING -> "重编码中"
    CompressStage.DONE -> "已压缩，省 ${ByteFormat.human(job.savedBytes)} · ${job.widthPx}×${job.heightPx} · ${job.format ?: "JPEG"}"
    CompressStage.SKIPPED -> "已跳过${job.reason?.let { "：$it" } ?: ""}"
    CompressStage.FAILED -> "失败${job.reason?.let { "：$it" } ?: ""}"
}

/**
 * One clip in the video list, saying three things at once: what the source is, what the estimate
 * promises, and where this particular clip stands in the batch.
 */
@Composable
private fun VideoClipRow(
    row: VideoRow,
    marked: Boolean,
    job: CompressJob?,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (marked) Palette.Primary.copy(alpha = 0.14f) else Palette.SurfaceRaised)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Palette.SurfaceSunken),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Movie, contentDescription = null, tint = Palette.OnSurfaceFaint)
        }
        Column(Modifier.weight(1f)) {
            Text(row.ref.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val width = row.estimate?.probe?.widthPx ?: row.ref.width
            val height = row.estimate?.probe?.heightPx ?: row.ref.height
            Text(
                if (row.ref.path == null) "无文件路径，需要所有文件访问权限" else "${row.ref.durationMillis / 1000} 秒 · ${width}x$height",
                style = MaterialTheme.typography.labelSmall,
                color = if (row.ref.path == null) Palette.Warning else Palette.OnSurfaceFaint,
            )
            val estimate = row.estimate
            if (estimate != null && job == null) {
                Text(
                    "预计 ${estimate.plan.widthPx}×${estimate.plan.heightPx} · ${estimate.plan.bitrateBps / 1_000} kbps · " +
                        "${estimate.plan.fps} 帧 · ${ByteFormat.human(estimate.estimatedBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.OnSurfaceFaint,
                )
            }
            job?.let { current ->
                Text(
                    jobLine(current),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (current.stage) {
                        CompressStage.RUNNING -> Palette.Primary
                        CompressStage.DONE -> Palette.Success
                        CompressStage.FAILED -> Palette.Warning
                        else -> Palette.OnSurfaceFaint
                    },
                )
            }
        }
        when {
            job != null -> StatusChip(
                when (job.stage) {
                    CompressStage.QUEUED -> "排队中"
                    CompressStage.RUNNING -> "${(job.ratio * 100).roundToInt()}%"
                    CompressStage.DONE -> "已完成"
                    CompressStage.SKIPPED -> "已跳过"
                    CompressStage.FAILED -> "失败"
                },
                when (job.stage) {
                    CompressStage.RUNNING -> Palette.Primary
                    CompressStage.DONE -> Palette.Success
                    CompressStage.FAILED -> Palette.Warning
                    else -> Palette.OnSurfaceFaint
                },
            )
            marked -> StatusChip("已选", Palette.Primary)
            row.estimate == null -> StatusChip("未估算", Palette.OnSurfaceFaint)
            row.estimate.worthwhile -> StatusChip("≈省 ${ByteFormat.human(row.estimate.estimatedSaving)}", Palette.Success)
            else -> StatusChip("收益有限", Palette.OnSurfaceFaint)
        }
        Text(ByteFormat.human(row.ref.sizeBytes), style = MaterialTheme.typography.bodyMedium)
    }
}

/** What a clip's own line says about it, in the words the user would use. */
private fun jobLine(job: CompressJob): String = when (job.stage) {
    CompressStage.QUEUED -> "排队中"
    CompressStage.RUNNING -> "转码中 ${(job.ratio * 100).roundToInt()}%"
    CompressStage.DONE -> "已转码，省 ${ByteFormat.human(job.savedBytes)} · ${job.widthPx}×${job.heightPx} · " +
        "${job.bitrateBps / 1_000} kbps · ${job.fps} 帧"
    CompressStage.SKIPPED -> "已跳过${job.reason?.let { "：$it" } ?: ""}"
    CompressStage.FAILED -> "失败${job.reason?.let { "：$it" } ?: ""}"
}
