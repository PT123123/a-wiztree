package com.mediaguardian.core.storage.compress

import android.content.Context
import android.media.MediaMetadataRetriever
import com.mediaguardian.core.common.compress.VideoBudget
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
) {
    val durationSeconds: Int get() = (durationMillis / 1000).toInt()
}

data class VideoCompressRequest(
    val path: String,
    /** Lower means smaller files; 720p is the default because it survives phone playback fine. */
    val targetLongEdgePx: Int = 1280,
    /** Bits per pixel per frame, the usual quality proxy for H.264 targets. */
    val bitsPerPixel: Double = 0.06,
    val audioBitrateBps: Int = 64_000,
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
    fun estimatedOutputBytes(request: VideoCompressRequest, probe: VideoProbe): Long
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
            VideoProbe(
                durationMillis = duration,
                bitrateBps = if (bitrate > 0L) bitrate else bitrateOf(file.length(), duration),
                widthPx = width,
                heightPx = height,
                sizeBytes = file.length(),
                mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
            )
        }.getOrNull().also { runCatching { retriever.release() } }
    }

    /**
     * The same [VideoBudget] the pipeline encodes against, so the figure shown before a batch is the
     * figure the batch was actually sized for.
     */
    override fun estimatedOutputBytes(request: VideoCompressRequest, probe: VideoProbe): Long {
        val size = VideoBudget.scaledDimensions(probe.widthPx, probe.heightPx, request.targetLongEdgePx)
        val bitrate = VideoBudget.targetBitrateBps(size, VideoBudget.ASSUMED_FPS, request.bitsPerPixel, probe.bitrateBps)
        val bytes = VideoBudget.outputBytesOf(bitrate, request.audioBitrateBps.toLong(), probe.durationMillis)
        // A copy bigger than the source is never kept, so promising that size would be a lie.
        return bytes.coerceAtMost(probe.sizeBytes)
    }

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
        val target = File(source.parent, "${source.nameWithoutExtension}.mg.mp4")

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
                    "${outcome.bitrateBps / 1_000} kbps），副本已丢弃，原片保留。",
            )
        }
        MediaScannerHost.scan(context, target.absolutePath)
        return CompressReport(
            sourceBytes = measured.sizeBytes,
            outputBytes = outputBytes,
            outputPath = target.absolutePath,
            outputUri = mediaUris.forPath(target.absolutePath, MediaKind.VIDEO)?.toString(),
        )
    }

    private fun bitrateOf(sizeBytes: Long, durationMillis: Long): Long =
        if (durationMillis <= 0) 0L else sizeBytes * 8L * 1000L / durationMillis
}
