package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.compress.VideoPlan
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.common.util.PathUtils
import com.mediaguardian.core.data.db.MediaInsightDao
import com.mediaguardian.core.storage.compress.CompressReport
import com.mediaguardian.core.storage.compress.ImageCompressRequest
import com.mediaguardian.core.storage.compress.ImageCompressor
import com.mediaguardian.core.storage.compress.VideoCompressRequest
import com.mediaguardian.core.storage.compress.VideoProbe
import com.mediaguardian.core.storage.compress.VideoTranscoder
import com.mediaguardian.core.storage.di.IoDispatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

data class ImageCompressSettings(
    val maxLongEdgePx: Int = 2560,
    val jpegQuality: Int = 82,
    /** Keeping the original means the bin has to be emptied by hand later; default is to bin it. */
    val keepOriginal: Boolean = false,
)

data class VideoCompressSettings(
    /** 720p reads fine on a phone and is where the bitrate budget stops looking thin. */
    val targetLongEdgePx: Int = 1280,
    val bitsPerPixel: Double = 0.06,
    /** A frame-rate cap; 0 keeps the source's own rate. */
    val maxFps: Int = 0,
    val keepOriginal: Boolean = false,
)

data class VideoEstimate(
    val probe: VideoProbe,
    val plan: VideoPlan,
) {
    val estimatedBytes: Long get() = plan.estimatedBytes
    val estimatedSaving: Long get() = (probe.sizeBytes - plan.estimatedBytes).coerceAtLeast(0L)
    val worthwhile: Boolean get() = estimatedSaving > probe.sizeBytes / 5
}

/** How one file ended up in a batch, so the list can show it instead of a single line of notes. */
enum class CompressOutcomeState { DONE, SKIPPED, FAILED }

data class VideoBatchItem(
    val ref: MediaRef,
    val state: CompressOutcomeState,
    val outputBytes: Long = 0L,
    val savedBytes: Long = 0L,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val bitrateBps: Int = 0,
    val fps: Int = 0,
    val reason: String? = null,
)

/** The batch's totals plus the per-clip detail behind them. */
data class VideoCompressionSummary(
    val summary: CompressionSummary,
    val items: List<VideoBatchItem>,
)

/** The photo twin of [VideoBatchItem]. */
data class ImageBatchItem(
    val ref: MediaRef,
    val state: CompressOutcomeState,
    val outputBytes: Long = 0L,
    val savedBytes: Long = 0L,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val format: String? = null,
    val reason: String? = null,
)

/** The photo twin of [VideoCompressionSummary]. */
data class ImageCompressionSummary(
    val summary: CompressionSummary,
    val items: List<ImageBatchItem>,
)

data class CompressionSummary(
    val attempted: Int,
    val shrunk: Int,
    val skipped: Int,
    val freedBytes: Long,
    val notes: List<String>,
    /** Originals whose bin entry still needs the MediaStore dialog before those bytes are free. */
    val pendingRows: List<Long> = emptyList(),
    val pendingUris: List<String> = emptyList(),
) {
    val awaitingConfirmation: Int get() = pendingUris.size
}

/**
 * One re-encode plus the disposition of the file it replaced. The pending lists are part of the
 * result rather than a silent side effect: an original sent to the system trash is only really
 * gone once the user approves MediaStore's dialog, and the UI is the one that has to launch it.
 */
data class ImageCompression(
    val report: CompressReport,
    val pendingRows: List<Long> = emptyList(),
    val pendingUris: List<String> = emptyList(),
)

/** The video twin of [ImageCompression]; the copy is written beside the source, never over it. */
data class VideoCompression(
    val report: CompressReport,
    val pendingRows: List<Long> = emptyList(),
    val pendingUris: List<String> = emptyList(),
)

/**
 * Decides what a compress batch is worth and then applies it.
 *
 * The original is binned rather than deleted: compression is lossy, so until the user has looked at
 * the result the previous file has to be recoverable. See ADR-0003.
 */
@Singleton
class CompressionRepository @Inject constructor(
    private val images: ImageCompressor,
    private val videos: VideoTranscoder,
    private val insights: MediaInsightDao,
    private val trash: TrashRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) {

    suspend fun compressImage(ref: MediaRef, settings: ImageCompressSettings): Result<ImageCompression> =
        withContext(io) {
            val path = ref.path ?: return@withContext Result.failure(
                IllegalStateException("该图片没有可读的文件路径，需要授予所有文件访问权限。"),
            )
            images.compress(
                ImageCompressRequest(
                    path = path,
                    uri = null,
                    maxLongEdgePx = settings.maxLongEdgePx,
                    jpegQuality = settings.jpegQuality,
                ),
            ).mapCatching { report ->
                val bin = if (report.isWin && !settings.keepOriginal) binOriginal(ref, report, path) else BinResult()
                ImageCompression(report, bin.rowIds, bin.uris)
            }
        }

    /**
     * Batch entry point; a refusal on one file must not stop the rest of the library.
     *
     * The per-file [ImageBatchItem]s come back with the totals: a batch that ends with one line of
     * notes leaves the user guessing which photo was skipped and why.
     */
    suspend fun compressImages(
        refs: List<MediaRef>,
        settings: ImageCompressSettings,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ImageCompressionSummary = withContext(io) {
        var shrunk = 0
        var skipped = 0
        var freed = 0L
        val notes = mutableListOf<String>()
        val pendingRows = mutableListOf<Long>()
        val pendingUris = mutableListOf<String>()
        val items = mutableListOf<ImageBatchItem>()

        refs.forEachIndexed { index, ref ->
            onProgress(index + 1, refs.size)
            val result = compressImage(ref, settings)
            val compression = result.getOrNull()
            if (compression == null) {
                skipped++
                val reason = result.exceptionOrNull()?.message ?: "压缩失败"
                notes += reason
                items += ImageBatchItem(ref, CompressOutcomeState.FAILED, reason = reason)
            } else if (compression.report.isWin) {
                shrunk++
                freed += compression.report.savedBytes
                pendingRows += compression.pendingRows
                pendingUris += compression.pendingUris
                items += ImageBatchItem(
                    ref = ref,
                    state = CompressOutcomeState.DONE,
                    outputBytes = compression.report.outputBytes,
                    savedBytes = compression.report.savedBytes,
                    widthPx = compression.report.outputWidthPx,
                    heightPx = compression.report.outputHeightPx,
                    format = compression.report.outputFormat,
                )
            } else {
                skipped++
                val reason = compression.report.skippedReason ?: "重编码后没有变小，原图保留。"
                notes += reason
                items += ImageBatchItem(ref, CompressOutcomeState.SKIPPED, reason = reason)
            }
        }

        ImageCompressionSummary(
            CompressionSummary(refs.size, shrunk, skipped, freed, notes, pendingRows, pendingUris),
            items,
        )
    }

    fun estimateVideo(path: String, request: VideoCompressRequest): VideoEstimate? {
        val probe = videos.probe(path) ?: return null
        return VideoEstimate(probe, videos.planFor(request.copy(path = path), probe))
    }

    /** One re-encode plus the disposition of the original it would replace. */
    suspend fun transcodeVideo(
        ref: MediaRef,
        settings: VideoCompressSettings,
        onProgress: (Float) -> Unit = {},
    ): Result<VideoCompression> = withContext(io) {
        val path = ref.path ?: return@withContext Result.failure(
            IllegalStateException("该视频没有可读的文件路径，需要授予所有文件访问权限。"),
        )
        videos.transcode(videoRequest(path, settings), onProgress).mapCatching { report ->
            val bin = if (report.isWin && !settings.keepOriginal) binOriginal(ref, report, path) else BinResult()
            VideoCompression(report, bin.rowIds, bin.uris)
        }
    }

    /**
     * Batch entry point for video.
     *
     * A transcode is long-running, so the caller gets the in-flight ratio of the current file as
     * well as which file it is — a counter alone would look like a frozen screen for minutes on a
     * 4K clip. [onProgress] receives a 1-based position.
     *
     * The per-clip [VideoBatchItem]s come back too: a batch that ends with one line of notes leaves
     * the user guessing which clip was skipped and why.
     */
    suspend fun transcodeVideos(
        refs: List<MediaRef>,
        settings: VideoCompressSettings,
        onProgress: (current: Int, total: Int, ratio: Float) -> Unit = { _, _, _ -> },
    ): VideoCompressionSummary = withContext(io) {
        var shrunk = 0
        var skipped = 0
        var freed = 0L
        val notes = mutableListOf<String>()
        val pendingRows = mutableListOf<Long>()
        val pendingUris = mutableListOf<String>()
        val items = mutableListOf<VideoBatchItem>()

        refs.forEachIndexed { index, ref ->
            onProgress(index + 1, refs.size, 0f)
            val result = transcodeVideo(ref, settings) { ratio -> onProgress(index + 1, refs.size, ratio) }
            val compression = result.getOrNull()
            if (compression == null) {
                skipped++
                val reason = result.exceptionOrNull()?.message ?: "转码失败"
                notes += reason
                items += VideoBatchItem(ref, CompressOutcomeState.FAILED, reason = reason)
            } else if (compression.report.isWin) {
                shrunk++
                freed += compression.report.savedBytes
                pendingRows += compression.pendingRows
                pendingUris += compression.pendingUris
                items += VideoBatchItem(
                    ref = ref,
                    state = CompressOutcomeState.DONE,
                    outputBytes = compression.report.outputBytes,
                    savedBytes = compression.report.savedBytes,
                    widthPx = compression.report.outputWidthPx,
                    heightPx = compression.report.outputHeightPx,
                    bitrateBps = compression.report.outputBitrateBps,
                    fps = compression.report.outputFps,
                )
            } else {
                skipped++
                val reason = compression.report.skippedReason ?: "转码后没有变小，原片保留。"
                notes += reason
                items += VideoBatchItem(ref, CompressOutcomeState.SKIPPED, reason = reason)
            }
        }

        VideoCompressionSummary(
            CompressionSummary(refs.size, shrunk, skipped, freed, notes, pendingRows, pendingUris),
            items,
        )
    }

    fun videoRequest(path: String, settings: VideoCompressSettings): VideoCompressRequest =
        VideoCompressRequest(
            path = path,
            targetLongEdgePx = settings.targetLongEdgePx,
            bitsPerPixel = settings.bitsPerPixel,
            maxFps = settings.maxFps,
        )

    private class BinResult(val rowIds: List<Long> = emptyList(), val uris: List<String> = emptyList())

    /** Returns the rows that still need the system dialog, so the caller can never lose them. */
    private suspend fun binOriginal(ref: MediaRef, report: CompressReport, originalPath: String): BinResult {
        val node = FileEntry(
            id = -ref.id,
            parentId = null,
            name = PathUtils.name(originalPath),
            path = originalPath,
            sizeBytes = report.sourceBytes,
            isDirectory = false,
            lastModifiedMillis = ref.dateTakenMillis,
            depth = 1,
            mediaStoreId = ref.id,
        )
        val bin = when (val result = trash.trash(node, MediaGuardianConfig.NO_SNAPSHOT_ID, "压缩后回收")) {
            is TrashResult.NeedsConfirmation -> BinResult(result.rowIds, result.uris)
            else -> BinResult()
        }
        insights.byIds(listOf(ref.id)).firstOrNull()?.let {
            insights.upsert(it.copy(sizeBytes = report.outputBytes))
        }
        return bin
    }
}
