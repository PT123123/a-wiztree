package com.mediaguardian.feature.media.detect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.JunkReason
import com.mediaguardian.core.common.model.JunkThresholds
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.data.mapper.toMediaRef
import com.mediaguardian.core.data.repository.MediaRepository
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.storage.delete.PendingConfirmation
import com.mediaguardian.core.storage.delete.TrashIntentFactory
import com.mediaguardian.feature.media.common.MediaProgress
import com.mediaguardian.feature.media.common.MediaSweeper
import com.mediaguardian.feature.media.common.Sweep
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetectUiState(
    val junk: List<MediaInsightEntity> = emptyList(),
    val screenshots: List<MediaInsightEntity> = emptyList(),
    /** Reason sets are read from CSV, so they are resolved once per emission for the chips. */
    val reasons: Map<Long, Set<JunkReason>> = emptyMap(),
    val totalImages: Int = 0,
    val unanalyzed: Int = 0,
    val marked: Set<Long> = emptySet(),
    val busy: Boolean = false,
    val progress: MediaProgress? = null,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
) {
    val markedRefs: List<MediaInsightEntity>
        get() = (junk + screenshots).distinctBy { it.mediaId }.filter { it.mediaId in marked }
    val markedBytes: Long get() = markedRefs.sumOf { it.sizeBytes }
    val junkBytes: Long get() = junk.sumOf { it.sizeBytes }
    val screenshotBytes: Long get() = screenshots.sumOf { it.sizeBytes }
}

/**
 * The junk sweep: what the detectors flagged, why, and a batch delete that only ever reaches rows
 * the user can see. Screenshots are listed apart from blur/exposure junk because the action a user
 * takes on them differs — most screenshots are readable, just not photos.
 */
@HiltViewModel
class DetectViewModel @Inject constructor(
    private val media: MediaRepository,
    trash: TrashRepository,
    intentFactory: TrashIntentFactory,
) : ViewModel() {

    private val local = MutableStateFlow(LocalState())
    private val sweeper = MediaSweeper(trash, intentFactory)

    private data class LocalState(
        val images: List<MediaInsightEntity> = emptyList(),
        val marked: Set<Long> = emptySet(),
        val busy: Boolean = false,
        val progress: MediaProgress? = null,
        val message: String? = null,
        val pending: PendingConfirmation? = null,
    )

    val state: StateFlow<DetectUiState> = combine(
        media.observeJunk(),
        media.observeScreenshots(),
        media.observeImages(),
        local,
    ) { junk, shots, images, l ->
        DetectUiState(
            junk = junk,
            screenshots = shots,
            reasons = junk.associate { it.mediaId to media.reasonsOf(it) },
            totalImages = images.size,
            unanalyzed = images.count { it.dHash == null },
            marked = l.marked,
            busy = l.busy,
            progress = l.progress,
            message = l.message,
            pending = l.pending,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetectUiState())

    /** Screenshots are detected from cheap signals too, so this can be useful before any decoding. */
    fun analyzeMore() {
        run("分析像素") {
            val report = media.analyzeImages(limit = ANALYSIS_CHUNK, thresholds = JunkThresholds()) { done, total ->
                local.update { it.copy(progress = MediaProgress(done, total, "计算哈希与画质")) }
            }
            local.update {
                it.copy(
                    progress = null,
                    message = "分析 ${report.analyzed} 张，废片 ${report.junkFlagged} 张，截图 ${report.screenshots} 张",
                )
            }
        }
    }

    fun toggleMark(entity: MediaInsightEntity) {
        local.update {
            it.copy(marked = if (entity.mediaId in it.marked) it.marked - entity.mediaId else it.marked + entity.mediaId)
        }
    }

    fun clearMarks() {
        local.update { it.copy(marked = emptySet()) }
    }

    /** Marks every screenshot: the one sweep most users actually want on this screen. */
    fun markAllScreenshots() {
        val ids = state.value.screenshots.map { it.mediaId }
        local.update { it.copy(marked = it.marked + ids) }
    }

    fun deleteMarked() {
        val refs = state.value.markedRefs.map(MediaInsightEntity::toMediaRef)
        if (refs.isEmpty()) return
        run("正在回收") {
            apply(sweeper.bin(refs, "废片清理"))
            local.update { it.copy(marked = emptySet()) }
        }
    }

    fun onConfirmationResult(approved: Boolean) {
        val current = local.value.pending ?: return
        viewModelScope.launch { apply(sweeper.resolve(approved, current)) }
    }

    fun consumeMessage() {
        local.update { it.copy(message = null) }
    }

    private suspend fun apply(sweep: Sweep) {
        local.update { it.copy(message = sweep.message, pending = sweep.pending) }
    }

    private fun run(stage: String, block: suspend () -> Unit) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, progress = MediaProgress(0, 0, stage)) }
        viewModelScope.launch {
            runCatching { block() }
                .onFailure { error -> local.update { it.copy(message = error.message ?: "处理失败") } }
            local.update { it.copy(busy = false, progress = null) }
        }
    }

    private companion object {
        /** A chunk small enough to finish in the background but large enough to clear a phone's year. */
        const val ANALYSIS_CHUNK = 1_200
    }
}
