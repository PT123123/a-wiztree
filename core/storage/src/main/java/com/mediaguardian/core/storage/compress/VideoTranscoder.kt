package com.mediaguardian.core.storage.compress

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.mediaguardian.core.common.compress.CopyPlan
import com.mediaguardian.core.common.compress.VideoBudget
import com.mediaguardian.core.common.compress.VideoPlan
import com.mediaguardian.core.common.compress.VideoSource
import com.mediaguardian.core.common.model.MediaKind
import com.mediaguardian.core.storage.di.IoDispatcher
import com.mediaguardian.core.storage.media.MediaUris
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

data class VideoProbe(
    val durationMillis: Long,
    val bitrateBps: Long,
    val widthPx: Int,
    val heightPx: Int,
    val sizeBytes: Long,
    val mime: String?,
    /** The source's own frame rate, read off the video track; zero when the container does not say. */
    val fps: Int = 0,
    /** The video track's rate alone, so a re-encode is capped by the pictures and not by the sound. */
    val videoBitrateBps: Long = 0L,
    /** The audio track's rate; the copy carries the sound over untouched, so this is what it costs. */
    val audioBitrateBps: Long = 0L,
    val hasAudio: Boolean = false,
) {
    val durationSeconds: Int get() = (durationMillis / 1000).toInt()

    /** What the video part of the source was using, which is the ceiling for the new video part. */
    val sourceVideoBitrateBps: Long get() = toSource().videoOnlyBitrateBps

    /** The same facts in the shape the budget reasons about. */
    fun toSource(): VideoSource = VideoSource(
        widthPx = widthPx,
        heightPx = heightPx,
        fps = fps,
        containerBitrateBps = bitrateBps,
        videoBitrateBps = videoBitrateBps,
        audioBitrateBps = audioBitrateBps,
        durationMillis = durationMillis,
        sizeBytes = sizeBytes,
    )
}

data class VideoCompressRequest(
    val path: String,
    /** Lower means smaller files; 720p is the default because it survives phone playback fine. */
    val targetLongEdgePx: Int = 1280,
    /** Bits per pixel per frame, the usual quality proxy for H.264 targets. */
    val bitsPerPixel: Double = 0.06,
    /** A frame-rate cap; 0 keeps the source's own rate. */
    val maxFps: Int = 0,
    /**
     * Only used when the source's audio rate could not be read. The sound is copied, never
     * re-encoded, so this number describes the track that is already there — not a target.
     */
    val audioBitrateBps: Int = 128_000,
)

class TranscodeUnavailable(reason: String) : UnsupportedOperationException(reason)

/**
 * Video compression is the one media feature that cannot be a few lines: it needs a
 * MediaExtractor → MediaCodec(decode) → MediaCodec(encode) → MediaMuxer pipeline with buffer
 * loop handling, and that deserves its own slice rather than a rushed half-pipeline.
 *
 * The pipeline is [VideoTranscodePipeline]; what is here is the decision around it — measure first,
 * write next to the source, and throw the result away when it did not get smaller. Nothing is ever
 * overwritten: the original stays until the user has watched the copy and binned it themselves
 * through the trash flow (ADR-0003).
 */
interface VideoTranscoder {
    fun probe(path: String): VideoProbe?
    fun planFor(request: VideoCompressRequest, probe: VideoProbe): VideoPlan
    suspend fun transcode(
        request: VideoCompressRequest,
        onProgress: (Float) -> Unit,
    ): Result<CompressReport>
}

@Singleton
class MediaCodecVideoTranscoder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mediaUris: MediaUris,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : VideoTranscoder {

    override fun probe(path: String): VideoProbe? {
        val file = File(path)
        if (!file.canRead()) return null
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(path)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val tracks = trackInfoOf(path)
            VideoProbe(
                durationMillis = duration,
                bitrateBps = if (bitrate > 0L) bitrate else bitrateOf(file.length(), duration),
                widthPx = width,
                heightPx = height,
                sizeBytes = file.length(),
                mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
                fps = tracks.fps,
                videoBitrateBps = tracks.videoBitrateBps,
                audioBitrateBps = tracks.audioBitrateBps,
                hasAudio = tracks.hasAudio,
            )
        }.getOrNull().also { runCatching { retriever.release() } }
    }

    /**
     * The same [VideoBudget] the pipeline encodes against, so the figure shown before a batch is the
     * figure the batch was actually sized for.
     */
    override fun planFor(request: VideoCompressRequest, probe: VideoProbe): VideoPlan = VideoBudget.plan(
        source = probe.toSource(),
        targetLongEdgePx = request.targetLongEdgePx,
        bitsPerPixel = request.bitsPerPixel,
        maxFps = request.maxFps,
        fallbackAudioBitrateBps = request.audioBitrateBps.toLong(),
    )

    override suspend fun transcode(
        request: VideoCompressRequest,
        onProgress: (Float) -> Unit,
    ): Result<CompressReport> = withContext(ioDispatcher) {
        try {
            Result.success(runPipeline(request, onProgress))
        } catch (cancelled: CancellationException) {
            // The pipeline already deleted its partial file; cancellation is not a failure to report.
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
    }

    /**
     * Runs the pipeline and then applies the rule that decides whether the bytes were worth moving:
     * a copy that is not smaller than the source is thrown away, never kept beside it.
     */
    private suspend fun runPipeline(request: VideoCompressRequest, onProgress: (Float) -> Unit): CompressReport {
        val source = File(request.path)
        if (!source.canRead()) {
            throw TranscodeUnavailable("读不到源文件：${request.path}。视频转码需要「所有文件访问」权限。")
        }
        val measured = probe(request.path) ?: throw TranscodeUnavailable("读不到这个视频的元数据。")
        if (measured.durationMillis <= 0L) throw TranscodeUnavailable("这个视频没有可读的时长，无法安排帧时间戳。")
        val directory = source.parentFile ?: throw TranscodeUnavailable("找不到源文件所在的目录。")
        // An earlier run may have left a copy here, and overwriting it would throw away a file the
        // user may still be comparing against, so the next copy is numbered instead.
        val target = File(
            directory,
            CopyPlan.outputName(source.name, ".mp4") { name -> File(directory, name).exists() },
        )
        CopyPlan.blocker(measured.sizeBytes, directory.usableSpace, "转码")?.let { reason ->
            throw TranscodeUnavailable(reason)
        }

        val outcome = VideoTranscodePipeline(source, target, request, measured, onProgress).run()
        val outputBytes = target.length()
        if (outputBytes <= 0L) throw TranscodeUnavailable("编码器没有写出任何数据。")
        if (outputBytes >= measured.sizeBytes) {
            target.delete()
            return CompressReport(
                sourceBytes = measured.sizeBytes,
                outputBytes = outputBytes,
                outputPath = null,
                outputUri = null,
                skippedReason = "转码后反而更大（${outcome.outputWidthPx}×${outcome.outputHeightPx}、" +
                    "${outcome.bitrateBps / 1_000} kbps、${outcome.fps} 帧），副本已丢弃，原片保留。",
                outputWidthPx = outcome.outputWidthPx,
                outputHeightPx = outcome.outputHeightPx,
                outputBitrateBps = outcome.bitrateBps,
                outputFps = outcome.fps,
            )
        }
        MediaScannerHost.scan(context, target.absolutePath)
        return CompressReport(
            sourceBytes = measured.sizeBytes,
            outputBytes = outputBytes,
            outputPath = target.absolutePath,
            outputUri = mediaUris.forPath(target.absolutePath, MediaKind.VIDEO)?.toString(),
            outputWidthPx = outcome.outputWidthPx,
            outputHeightPx = outcome.outputHeightPx,
            outputBitrateBps = outcome.bitrateBps,
            outputFps = outcome.fps,
        )
    }

    /**
     * Reads the tracks themselves, because the container's summary does not say how many frames a
     * second the video runs at or how much of the bitrate belongs to the sound.
     */
    private fun trackInfoOf(path: String): TrackInfo {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(path)
            var fps = 0
            var videoBitrate = 0L
            var audioBitrate = 0L
            var hasAudio = false
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                when {
                    mime.startsWith("video/") -> {
                        if (fps <= 0) fps = format.intOr(MediaFormat.KEY_FRAME_RATE, 0)
                        if (videoBitrate <= 0L) videoBitrate = format.longOr(MediaFormat.KEY_BIT_RATE, 0L)
                    }
                    mime.startsWith("audio/") -> {
                        hasAudio = true
                        if (audioBitrate <= 0L) audioBitrate = format.longOr(MediaFormat.KEY_BIT_RATE, 0L)
                    }
                }
            }
            TrackInfo(fps, videoBitrate, audioBitrate, hasAudio)
        } catch (unreadable: Throwable) {
            TrackInfo(0, 0L, 0L, false)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun bitrateOf(sizeBytes: Long, durationMillis: Long): Long =
        if (durationMillis <= 0) 0L else sizeBytes * 8L * 1000L / durationMillis

    private data class TrackInfo(
        val fps: Int,
        val videoBitrateBps: Long,
        val audioBitrateBps: Long,
        val hasAudio: Boolean,
    )

    private fun MediaFormat.intOr(key: String, fallback: Int): Int = if (containsKey(key)) getInteger(key) else fallback

    private fun MediaFormat.longOr(key: String, fallback: Long): Long = if (containsKey(key)) getLong(key) else fallback
}
