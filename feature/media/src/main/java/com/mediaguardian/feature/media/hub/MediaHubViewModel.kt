package com.mediaguardian.feature.media.hub

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.JunkThresholds
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.data.repository.MediaRepository
import com.mediaguardian.feature.media.common.MediaProgress
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MediaHubUiState(
    val images: List<MediaInsightEntity> = emptyList(),
    val videos: List<MediaInsightEntity> = emptyList(),
    val screenshots: List<MediaInsightEntity> = emptyList(),
    val junk: List<MediaInsightEntity> = emptyList(),
    val clusterCount: Int = 0,
    val busy: Boolean = false,
    val progress: MediaProgress? = null,
    val message: String? = null,
) {
    val libraryBytes: Long get() = (images + videos).sumOf { it.sizeBytes }
    val mediaCount: Int get() = images.size + videos.size
    val unanalyzed: Int get() = images.count { it.dHash == null }
    val provenancePending: Int get() = images.count { it.provenanceAtMillis == 0L }
    /** A clip without a filesystem path cannot be re-encoded, whatever the MediaStore row says. */
    val transcodableVideos: Int get() = videos.count { it.path != null }
    val reclaimableByJunk: Long get() = junk.sumOf { it.sizeBytes }
}

/**
 * The media hub's state: what the library holds, and the two steps that produce everything the
 * other screens show — importing metadata, then decoding pixels for hashes and quality signals.
 */
@HiltViewModel
class MediaHubViewModel @Inject constructor(
    private val media: MediaRepository,
) : ViewModel() {

    private val local = MutableStateFlow(LocalState())

    private data class LocalState(
        val busy: Boolean = false,
        val progress: MediaProgress? = null,
        val message: String? = null,
        val clusters: Int = 0,
    )

    val state: StateFlow<MediaHubUiState> = combine(
        media.observeImages(),
        media.observeVideos(),
        media.observeScreenshots(),
        media.observeJunk(),
        local,
    ) { images, videos, shots, junk, l ->
        MediaHubUiState(
            images = images,
            videos = videos,
            screenshots = shots,
            junk = junk,
            clusterCount = l.clusters,
            busy = l.busy,
            progress = l.progress,
            message = l.message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MediaHubUiState())

    init {
        viewModelScope.launch {
            media.observeClusters().collect { groups -> local.update { it.copy(clusters = groups.size) } }
        }
    }

    /** Metadata only, so this is the step that can run on every visit. */
    fun importLibrary() {
        run("读取媒体库") {
            val count = media.importLibrary()
            local.update { it.copy(message = "已导入 $count 条媒体记录") }
        }
    }

    /**
     * Decoding is the expensive step, so [LIMIT_ON_DEMAND] keeps a first run short: the newest and
     * largest frames are hashed first and the tail can follow later.
     */
    fun analyze() {
        run("分析像素") {
            val report = media.analyzeImages(limit = LIMIT_ON_DEMAND, thresholds = JunkThresholds()) { done, total ->
                local.update { it.copy(progress = MediaProgress(done, total, "计算哈希与画质")) }
            }
            local.update {
                it.copy(
                    progress = null,
                    message = buildString {
                        append("分析 ${report.analyzed} 张")
                        if (report.screenshots > 0) append("，截图 ${report.screenshots} 张")
                        if (report.junkFlagged > 0) append("，废片 ${report.junkFlagged} 张")
                        if (report.undecodable > 0) append("，${report.undecodable} 张无法读取")
                    },
                )
            }
        }
    }

    fun consumeMessage() {
        local.update { it.copy(message = null) }
    }

    private fun run(stage: String, block: suspend () -> Unit) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, progress = MediaProgress(0, 0, stage)) }
        viewModelScope.launch {
            runCatching { block() }
                .onFailure { error -> local.update { it.copy(progress = null, message = error.message ?: "处理失败") } }
            local.update { it.copy(busy = false, progress = null) }
        }
    }

    private companion object {
        /** Enough to cover a phone's recent shots without turning a tap into a minutes-long wait. */
        const val LIMIT_ON_DEMAND = 800
    }
}
