package com.mediaguardian.feature.media.compress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.data.mapper.toMediaRef
import com.mediaguardian.core.data.repository.CompressOutcomeState
import com.mediaguardian.core.data.repository.CompressionRepository
import com.mediaguardian.core.data.repository.ImageBatchItem
import com.mediaguardian.core.data.repository.ImageCompressSettings
import com.mediaguardian.core.data.repository.MediaRepository
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.data.repository.VideoBatchItem
import com.mediaguardian.core.data.repository.VideoCompressSettings
import com.mediaguardian.core.data.repository.VideoEstimate
import com.mediaguardian.core.storage.delete.PendingConfirmation
import com.mediaguardian.core.storage.delete.TrashIntentFactory
import com.mediaguardian.core.storage.di.IoDispatcher
import com.mediaguardian.feature.media.common.MediaProgress
import com.mediaguardian.feature.media.common.MediaSweeper
import com.mediaguardian.feature.media.common.Sweep
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A video plus what a 720p re-encode would save, or null before it has been measured. */
data class VideoRow(val ref: MediaRef, val estimate: VideoEstimate?)

/** Where one file stands inside a batch, so its own row can say so. */
enum class CompressStage { QUEUED, RUNNING, DONE, SKIPPED, FAILED }

/** What a row of the list says about its own file. */
data class CompressJob(
    val stage: CompressStage,
    val ratio: Float = 0f,
    val savedBytes: Long = 0L,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val bitrateBps: Int = 0,
    val fps: Int = 0,
    val format: String? = null,
    val reason: String? = null,
)

data class CompressUiState(
    val images: List<MediaInsightEntity> = emptyList(),
    val videos: List<VideoRow> = emptyList(),
    val settings: ImageCompressSettings = ImageCompressSettings(),
    val videoSettings: VideoCompressSettings = VideoCompressSettings(),
    val marked: Set<Long> = emptySet(),
    /** Kept apart from [marked]: MediaStore image ids and video ids are separate sequences. */
    val markedVideos: Set<Long> = emptySet(),
    /** Per-file state of the last image batch, keyed by media id. */
    val imageJobs: Map<Long, CompressJob> = emptyMap(),
    /** The last image batch's per-file detail, shown as a list rather than a line of notes. */
    val imageResults: List<ImageBatchItem> = emptyList(),
    /** Per-clip state of the last batch, keyed by media id. */
    val videoJobs: Map<Long, CompressJob> = emptyMap(),
    /** The last batch's per-clip detail, shown as a list rather than a line of notes. */
    val videoResults: List<VideoBatchItem> = emptyList(),
    val busy: Boolean = false,
    val progress: MediaProgress? = null,
    val resultNotes: List<String> = emptyList(),
    val savedBytes: Long = 0L,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
) {
    val markedRefs: List<MediaInsightEntity> get() = images.filter { it.mediaId in marked }
    val markedBytes: Long get() = markedRefs.sumOf { it.sizeBytes }
    val markedVideoRefs: List<MediaRef> get() = videos.filter { it.ref.id in markedVideos }.map { it.ref }
    val markedVideoBytes: Long get() = markedVideoRefs.sumOf { it.sizeBytes }
    val estimatedVideoSaving: Long get() = videos.sumOf { it.estimate?.estimatedSaving ?: 0L }
}

/**
 * Compression for both kinds of media the library holds.
 *
 * Images re-encode in a blink, videos take minutes per file, so the video half reports the in-flight
 * ratio of the current clip as well as the batch position. Both halves share one safety rule: the
 * copy is written beside the original, and the original only leaves through the trash flow — see
 * ADR-0003.
 */
@HiltViewModel
class CompressViewModel @Inject constructor(
    private val media: MediaRepository,
    private val compression: CompressionRepository,
    trash: TrashRepository,
    intentFactory: TrashIntentFactory,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {

    private val local = MutableStateFlow(LocalState())
    private val sweeper = MediaSweeper(trash, intentFactory)
    private var work: Job? = null

    /** Cancelling a transcode mid-clip is normal usage, so the long-running work needs a handle. */
    fun cancelWork() {
        work?.cancel()
    }

    private data class LocalState(
        val settings: ImageCompressSettings = ImageCompressSettings(),
        val videoSettings: VideoCompressSettings = VideoCompressSettings(),
        val marked: Set<Long> = emptySet(),
        val markedVideos: Set<Long> = emptySet(),
        val imageJobs: Map<Long, CompressJob> = emptyMap(),
        val imageResults: List<ImageBatchItem> = emptyList(),
        val videoJobs: Map<Long, CompressJob> = emptyMap(),
        val videoResults: List<VideoBatchItem> = emptyList(),
        val busy: Boolean = false,
        val progress: MediaProgress? = null,
        val notes: List<String> = emptyList(),
        val saved: Long = 0L,
        val message: String? = null,
        val pending: PendingConfirmation? = null,
        val videos: List<VideoRow> = emptyList(),
    )

    val state: StateFlow<CompressUiState> = combine(
        media.observeImages(),
        local,
    ) { images, l ->
        CompressUiState(
            // The biggest frames dominate any reclaim list, so they are the working set.
            images = images.sortedByDescending { it.sizeBytes }.take(WORKING_SET),
            videos = l.videos,
            settings = l.settings,
            videoSettings = l.videoSettings,
            marked = l.marked,
            markedVideos = l.markedVideos,
            imageJobs = l.imageJobs,
            imageResults = l.imageResults,
            videoJobs = l.videoJobs,
            videoResults = l.videoResults,
            busy = l.busy,
            progress = l.progress,
            resultNotes = l.notes,
            savedBytes = l.saved,
            message = l.message,
            pending = l.pending,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CompressUiState())

    init {
        viewModelScope.launch {
            media.observeVideos().collect { rows ->
                local.update { l ->
                    val estimates = l.videos.associate { it.ref.id to it.estimate }
                    l.copy(
                        videos = rows.sortedByDescending { it.sizeBytes }
                            .take(VIDEO_LIMIT)
                            .map { it.toMediaRef() }
                            .map { ref -> VideoRow(ref, estimates[ref.id]) },
                    )
                }
            }
        }
    }

    fun setLongEdgePx(px: Int) {
        local.update { it.copy(settings = it.settings.copy(maxLongEdgePx = px)) }
    }

    fun setQuality(quality: Int) {
        local.update { it.copy(settings = it.settings.copy(jpegQuality = quality)) }
    }

    fun setKeepOriginal(keep: Boolean) {
        local.update { it.copy(settings = it.settings.copy(keepOriginal = keep)) }
    }

    fun setVideoLongEdgePx(px: Int) {
        local.update { it.withVideoSettings(it.videoSettings.copy(targetLongEdgePx = px)) }
    }

    fun setVideoBitsPerPixel(bitsPerPixel: Double) {
        local.update { it.withVideoSettings(it.videoSettings.copy(bitsPerPixel = bitsPerPixel)) }
    }

    fun setVideoMaxFps(fps: Int) {
        local.update { it.withVideoSettings(it.videoSettings.copy(maxFps = fps)) }
    }

    fun setKeepOriginalVideo(keep: Boolean) {
        local.update { it.copy(videoSettings = it.videoSettings.copy(keepOriginal = keep)) }
    }

    /** Dropping the estimates is the honest half: the numbers were measured against the old target. */
    private fun LocalState.withVideoSettings(settings: VideoCompressSettings): LocalState =
        copy(videoSettings = settings, videos = videos.map { it.copy(estimate = null) })

    fun toggleMark(entity: MediaInsightEntity) {
        local.update {
            it.copy(marked = if (entity.mediaId in it.marked) it.marked - entity.mediaId else it.marked + entity.mediaId)
        }
    }

    fun toggleVideoMark(row: VideoRow) {
        local.update {
            it.copy(markedVideos = if (row.ref.id in it.markedVideos) it.markedVideos - row.ref.id else it.markedVideos + row.ref.id)
        }
    }

    /** Selects the largest frames until the marked total reaches [targetBytes]. */
    fun markUntil(targetBytes: Long) {
        var total = 0L
        val ids = mutableListOf<Long>()
        for (entity in state.value.images) {
            if (total >= targetBytes) break
            total += entity.sizeBytes
            ids += entity.mediaId
        }
        local.update { it.copy(marked = it.marked + ids) }
    }

    fun clearMarks() {
        local.update { it.copy(marked = emptySet()) }
    }

    fun clearVideoMarks() {
        local.update { it.copy(markedVideos = emptySet()) }
    }

    /** Marks every clip the measurement says is worth re-encoding, so estimates drive the selection. */
    fun markWorthwhileVideos() {
        local.update { it.copy(markedVideos = it.videos.filter { row -> row.estimate?.worthwhile == true }.map { row -> row.ref.id }.toSet()) }
    }

    /**
     * Runs the image batch, and keeps every photo's own state along the way.
     *
     * A photo re-encodes in a blink, so there is no ratio worth reporting; what matters is that each
     * row ends up saying what happened to it and why, and that a stopped batch says so instead of
     * leaving rows stuck on "compressing".
     */
    fun compressMarked() {
        val refs = state.value.markedRefs.map(MediaInsightEntity::toMediaRef)
        if (refs.isEmpty()) return
        run("正在压缩") {
            val settings = local.value.settings
            local.update {
                it.copy(
                    imageJobs = refs.associate { ref -> ref.id to CompressJob(CompressStage.QUEUED) },
                    imageResults = emptyList(),
                )
            }
            try {
                val result = compression.compressImages(refs, settings) { done, total ->
                    val id = refs.getOrNull(done - 1)?.id
                    local.update { l ->
                        val jobs = l.imageJobs.toMutableMap()
                        if (id != null) {
                            jobs[id] = (jobs[id] ?: CompressJob(CompressStage.QUEUED)).copy(stage = CompressStage.RUNNING)
                        }
                        val ratio = if (total > 0) done.toFloat() / total.toFloat() else 0f
                        l.copy(progress = MediaProgress(done, total, "重编码图片", ratio), imageJobs = jobs)
                    }
                }
                val summary = result.summary
                val message = buildString {
                    append("压缩 ${summary.shrunk}/${summary.attempted} 张，省下 ${megabytes(summary.freedBytes)} MB")
                    if (summary.skipped > 0) append("，跳过 ${summary.skipped} 张")
                    if (summary.awaitingConfirmation > 0) append("，原图待系统确认")
                }
                local.update { l ->
                    val jobs = l.imageJobs.toMutableMap()
                    result.items.forEach { item ->
                        jobs[item.ref.id] = when (item.state) {
                            CompressOutcomeState.DONE -> CompressJob(
                                stage = CompressStage.DONE,
                                ratio = 1f,
                                savedBytes = item.savedBytes,
                                widthPx = item.widthPx,
                                heightPx = item.heightPx,
                                format = item.format,
                            )
                            CompressOutcomeState.SKIPPED -> CompressJob(CompressStage.SKIPPED, reason = item.reason)
                            CompressOutcomeState.FAILED -> CompressJob(CompressStage.FAILED, reason = item.reason)
                        }
                    }
                    l.copy(
                        progress = null,
                        saved = l.saved + summary.freedBytes,
                        notes = summary.notes,
                        imageResults = result.items,
                        imageJobs = jobs,
                        // A finished photo must not stay marked for the next run.
                        marked = l.marked - refs.map(MediaRef::id).toSet(),
                    )
                }
                apply(sweeper.requestTrash(summary.pendingRows, summary.pendingUris, message))
            } finally {
                // A stopped batch leaves photos half-done; say so rather than leaving them "compressing".
                local.update { l ->
                    val jobs = l.imageJobs.mapValues { (_, job) ->
                        if (job.stage == CompressStage.RUNNING || job.stage == CompressStage.QUEUED) {
                            job.copy(stage = CompressStage.SKIPPED, reason = "已停止，这张照片没有压完")
                        } else {
                            job
                        }
                    }
                    l.copy(imageJobs = jobs)
                }
            }
        }
    }

    /**
     * Runs the batch, and keeps every clip's own state along the way.
     *
     * The bar at the bottom says how far the batch has come; each row says how *its* clip is doing,
     * because a four-minute clip next to a ten-second one cannot be judged by the same counter.
     */
    fun transcodeMarkedVideos() {
        val refs = state.value.markedVideoRefs
        if (refs.isEmpty()) return
        run("正在转码") {
            val settings = local.value.videoSettings
            local.update {
                it.copy(
                    videoJobs = refs.associate { ref -> ref.id to CompressJob(CompressStage.QUEUED) },
                    videoResults = emptyList(),
                )
            }
            try {
                val result = compression.transcodeVideos(refs, settings) { current, total, ratio ->
                    val id = refs.getOrNull(current - 1)?.id
                    local.update { l ->
                        val jobs = l.videoJobs.toMutableMap()
                        if (id != null) {
                            jobs[id] = (jobs[id] ?: CompressJob(CompressStage.QUEUED)).copy(stage = CompressStage.RUNNING, ratio = ratio)
                        }
                        l.copy(progress = MediaProgress(current, total, "重编码视频", ratio), videoJobs = jobs)
                    }
                }
                val summary = result.summary
                val message = buildString {
                    append("转码 ${summary.shrunk}/${summary.attempted} 个，省下 ${megabytes(summary.freedBytes)} MB")
                    if (summary.skipped > 0) append("，跳过 ${summary.skipped} 个")
                    if (summary.awaitingConfirmation > 0) append("，原片待系统确认")
                }
                local.update { l ->
                    val jobs = l.videoJobs.toMutableMap()
                    result.items.forEach { item ->
                        jobs[item.ref.id] = when (item.state) {
                            CompressOutcomeState.DONE -> CompressJob(
                                stage = CompressStage.DONE,
                                ratio = 1f,
                                savedBytes = item.savedBytes,
                                widthPx = item.widthPx,
                                heightPx = item.heightPx,
                                bitrateBps = item.bitrateBps,
                                fps = item.fps,
                            )
                            CompressOutcomeState.SKIPPED -> CompressJob(CompressStage.SKIPPED, reason = item.reason)
                            CompressOutcomeState.FAILED -> CompressJob(CompressStage.FAILED, reason = item.reason)
                        }
                    }
                    l.copy(
                        progress = null,
                        saved = l.saved + summary.freedBytes,
                        notes = summary.notes,
                        videoResults = result.items,
                        videoJobs = jobs,
                        // A cancelled or finished clip must not stay marked for the next run.
                        markedVideos = l.markedVideos - refs.map(MediaRef::id).toSet(),
                    )
                }
                apply(sweeper.requestTrash(summary.pendingRows, summary.pendingUris, message))
            } finally {
                // A stopped batch leaves clips half-done; say so rather than leaving them "转码中".
                local.update { l ->
                    val jobs = l.videoJobs.mapValues { (_, job) ->
                        if (job.stage == CompressStage.RUNNING || job.stage == CompressStage.QUEUED) {
                            job.copy(stage = CompressStage.SKIPPED, reason = "已停止，这个片段没有转完")
                        } else {
                            job
                        }
                    }
                    l.copy(videoJobs = jobs)
                }
            }
        }
    }

    /** Probing reads only the header, which is cheap per file but still not free across a library. */
    fun estimateVideos() {
        run("正在估算视频") {
            val settings = local.value.videoSettings
            val rows = withContext(io) {
                local.value.videos.map { row ->
                    val path = row.ref.path
                    row.copy(estimate = path?.let { compression.estimateVideo(it, compression.videoRequest(it, settings)) })
                }
            }
            val worth = rows.count { it.estimate?.worthwhile == true }
            local.update {
                it.copy(
                    videos = rows,
                    message = if (rows.isEmpty()) "媒体库里没有可读取的视频" else "$worth/${rows.size} 个视频值得转码",
                )
            }
        }
    }

    fun onConfirmationResult(approved: Boolean) {
        val current = local.value.pending ?: return
        viewModelScope.launch {
            // The compressed copy already exists, so declining only means the original stays as well.
            apply(
                sweeper.resolve(
                    approved = approved,
                    current = current,
                    declinedMessage = "已取消，原文件与压缩副本都保留在相册里",
                ),
            )
        }
    }

    fun consumeMessage() {
        local.update { it.copy(message = null) }
    }

    private suspend fun apply(sweep: Sweep) {
        local.update { it.copy(message = sweep.message, pending = sweep.pending) }
    }

    private fun megabytes(bytes: Long): Long = bytes / 1024 / 1024

    private fun run(stage: String, block: suspend () -> Unit) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, progress = MediaProgress(0, 0, stage)) }
        work = viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                // Stopping is a user choice, not an error to surface: whatever finished stays, and the
                // video pipeline deletes its half-written file on the way out.
                local.update { it.copy(message = "已停止，已完成的部分保留") }
                throw cancelled
            } catch (error: Throwable) {
                local.update { it.copy(message = error.message ?: "处理失败") }
            } finally {
                local.update { it.copy(busy = false, progress = null) }
            }
        }
    }

    private companion object {
        const val WORKING_SET = 300
        const val VIDEO_LIMIT = 60
    }
}
