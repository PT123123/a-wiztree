package com.mediaguardian.feature.filemanager.browser

import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.SubcomposeAsyncImage
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.common.util.FileKind
import com.mediaguardian.core.designsystem.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File

/** What the app can render on its own, without handing the file to another package. */
enum class PreviewKind { IMAGE, VIDEO }

/**
 * Images and videos open in place; everything else gets no entry point at all. A directory is never
 * previewable — tapping its row already navigates into it.
 */
fun previewKindOf(entry: FileEntry): PreviewKind? = when {
    entry.isDirectory -> null
    FileKind.of(entry) == FileKind.IMAGE -> PreviewKind.IMAGE
    FileKind.of(entry) == FileKind.VIDEO -> PreviewKind.VIDEO
    else -> null
}

/**
 * Full-screen preview. Both branches read the file straight off disk (`file://`), the same channel the
 * row thumbnails already use, so this works wherever the listing works and needs no FileProvider grant.
 * Neither branch pretends a codec exists: an undecodable file says so instead of showing black.
 */
@Composable
fun FilePreviewDialog(entry: FileEntry, kind: PreviewKind, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            when (kind) {
                PreviewKind.IMAGE -> SubcomposeAsyncImage(
                    model = Uri.fromFile(File(entry.path)),
                    contentDescription = entry.name,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.Center,
                    // Tap-away closes a still image, because tapping it does nothing else. A video
                    // owns the same gesture for play/pause, so it keeps the gesture to itself.
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(entry.path) { detectTapGestures(onTap = { onDismiss() }) },
                    loading = { CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White) },
                    error = {
                        PreviewProblem(entry, "这张图片无法解码。", Modifier.align(Alignment.Center))
                    },
                )

                PreviewKind.VIDEO -> VideoSurface(
                    uri = Uri.fromFile(File(entry.path)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    PreviewProblem(entry, "这个视频无法播放：编码器不支持或文件已损坏。", Modifier.align(Alignment.Center))
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        ByteFormat.human(entry.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.7f),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭预览", tint = Color.White)
                }
            }
        }
    }
}

/**
 * `VideoView` rather than a media3 dependency: it is the platform's own decode surface, it costs no new
 * artifact, and this screen asks nothing beyond "play this file, let me move the position" — no subtitles,
 * no background playback. The controls are Compose instead of `MediaController` because the platform
 * bar auto-hides on a timer, and a bar that vanishes while the user is looking for it is worse than none.
 */
@Composable
private fun VideoSurface(uri: Uri, modifier: Modifier = Modifier, onFailed: @Composable () -> Unit) {
    var failed by remember(uri) { mutableStateOf(false) }
    var player by remember(uri) { mutableStateOf<VideoView?>(null) }
    var durationMs by remember(uri) { mutableLongStateOf(0L) }
    var positionMs by remember(uri) { mutableLongStateOf(0L) }
    var playing by remember(uri) { mutableStateOf(false) }
    var scrubbing by remember(uri) { mutableStateOf(false) }
    var scrubFraction by remember(uri) { mutableFloatStateOf(0f) }

    if (failed) {
        onFailed()
        return
    }

    // Poll the decoder for the playhead; stop while dragging so the thumb stays under the finger.
    LaunchedEffect(player, playing, scrubbing) {
        val view = player ?: return@LaunchedEffect
        while (isActive && playing && !scrubbing) {
            positionMs = view.currentPosition.toLong()
            if (durationMs <= 0L && view.duration > 0) durationMs = view.duration.toLong()
            delay(200)
        }
    }

    val togglePlay: () -> Unit = {
        val view = player
        if (view != null) {
            if (view.isPlaying) {
                view.pause()
                playing = false
            } else {
                view.start()
                playing = true
            }
        }
    }

    Column(modifier) {
        AndroidView(
            // Tapping the picture toggles playback, which is why this branch drops tap-to-dismiss.
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures(onTap = { togglePlay() }) },
            factory = { context ->
                VideoView(context).apply {
                    setVideoURI(uri)
                    setOnPreparedListener { mp ->
                        durationMs = mp.duration.coerceAtLeast(0).toLong()
                        player = this
                        playing = true
                        start()
                    }
                    setOnCompletionListener { playing = false }
                    setOnErrorListener { _, _, _ -> failed = true; true }
                }
            },
            onRelease = { view -> view.stopPlayback() },
        )
        VideoControls(
            positionMs = positionMs,
            durationMs = durationMs,
            playing = playing,
            scrubbing = scrubbing,
            scrubFraction = scrubFraction,
            onScrubChange = {
                scrubbing = true
                scrubFraction = it
            },
            onScrubFinish = { fraction ->
                val target = (fraction * durationMs).toLong().coerceIn(0L, durationMs)
                player?.seekTo(target.toInt())
                positionMs = target
                scrubbing = false
            },
            onTogglePlay = togglePlay,
        )
    }
}

@Composable
private fun VideoControls(
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    scrubbing: Boolean,
    scrubFraction: Float,
    onScrubChange: (Float) -> Unit,
    onScrubFinish: (Float) -> Unit,
    onTogglePlay: () -> Unit,
) {
    val total = if (durationMs > 0L) durationMs else 1L
    val shown = if (scrubbing) scrubFraction else (positionMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    // Read the live fraction at release time: the finger can move several frames before the callback runs.
    val latestFraction by rememberUpdatedState(shown)
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onTogglePlay) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (playing) "暂停" else "播放",
                tint = Color.White,
            )
        }
        Text(ByteFormat.duration(positionMs), style = MaterialTheme.typography.labelSmall, color = Color.White)
        Slider(
            value = shown,
            onValueChange = onScrubChange,
            onValueChangeFinished = { onScrubFinish(latestFraction) },
            enabled = durationMs > 0L,
            colors = SliderDefaults.colors(
                thumbColor = Palette.Primary,
                activeTrackColor = Palette.Primary,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            ByteFormat.duration((durationMs - positionMs).coerceAtLeast(0L)),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun PreviewProblem(entry: FileEntry, message: String, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = Color.White)
        Spacer(Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = Color.White)
        Spacer(Modifier.height(4.dp))
        Text(
            entry.name,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.7f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
