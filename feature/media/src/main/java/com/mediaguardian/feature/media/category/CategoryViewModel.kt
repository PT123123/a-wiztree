package com.mediaguardian.feature.media.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.classify.PhotoCategory
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.data.db.CategoryRollup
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private data class LibrarySummary(
    val rollup: List<CategoryRollup>,
    val imageTotal: Int,
    val located: Int,
    val provenancePending: Int,
)

data class CategoryUiState(
    val rollup: List<CategoryRollup> = emptyList(),
    val selected: PhotoCategory? = null,
    val rows: List<MediaInsightEntity> = emptyList(),
    val imageTotal: Int = 0,
    val located: Int = 0,
    val provenancePending: Int = 0,
    val marked: Set<Long> = emptySet(),
    val busy: Boolean = false,
    val progress: MediaProgress? = null,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
) {
    val unlocated: Int get() = (imageTotal - located).coerceAtLeast(0)
    val markedBytes: Long get() = rows.filter { it.mediaId in marked }.sumOf { it.sizeBytes }
    val markedCount: Int get() = rows.count { it.mediaId in marked }
    val libraryBytes: Long get() = rollup.sumOf { it.bytes }

    /** Every category the rules can produce, biggest pile first — an empty bucket still gets a chip. */
    val chips: List<PhotoCategory> get() = PhotoCategory.entries.sortedByDescending { countOf(it) }

    fun countOf(category: PhotoCategory): Int = rollup.firstOrNull { it.category == category.name }?.total ?: 0

    fun bytesOf(category: PhotoCategory): Long = rollup.firstOrNull { it.category == category.name }?.bytes ?: 0L
}

/**
 * Which pile a picture belongs in, and the sentence that says why the rule put it there.
 *
 * Nothing here rewrites a file: the classification reads folder, filename and the EXIF header, which
 * is why a 10 000-photo library sorts on the spot. Removal still runs through the shared sweeper, so
 * a marked batch goes to the system confirmation rather than disappearing (ADR-0003).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CategoryViewModel @Inject constructor(
    private val media: MediaRepository,
    trash: TrashRepository,
    intentFactory: TrashIntentFactory,
) : ViewModel() {

    private val selected = MutableStateFlow<PhotoCategory?>(null)
    private val local = MutableStateFlow(LocalState())
    private val sweeper = MediaSweeper(trash, intentFactory)

    private data class LocalState(
        val marked: Set<Long> = emptySet(),
        val busy: Boolean = false,
        val progress: MediaProgress? = null,
        val message: String? = null,
        val pending: PendingConfirmation? = null,
    )

    private val rows = selected.flatMapLatest { category ->
        if (category == null) media.observeImagePage(PAGE_LIMIT) else media.observeCategory(category.name, PAGE_LIMIT)
    }

    private val summary = combine(
        media.observeCategoryRollup(),
        media.observeImageCount(),
        media.observeLocatedImages(),
        media.observeProvenancePending(),
    ) { rollup, imageTotal, located, provenancePending ->
        LibrarySummary(rollup, imageTotal, located, provenancePending)
    }

    val state: StateFlow<CategoryUiState> = combine(summary, rows, local) { s, pageRows, l ->
        CategoryUiState(
            rollup = s.rollup,
            selected = selected.value,
            rows = pageRows,
            imageTotal = s.imageTotal,
            located = s.located,
            provenancePending = s.provenancePending,
            marked = l.marked,
            busy = l.busy,
            progress = l.progress,
            message = l.message,
            pending = l.pending,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CategoryUiState())

    /** Null clears the filter, so the 全部 chip toggles back to the unfiltered page. */
    fun select(category: PhotoCategory?) {
        selected.update { if (it == category) null else category }
        local.update { it.copy(marked = emptySet()) }
    }

    fun refreshLibrary() {
        run("正在刷新媒体库") {
            val imported = media.importLibrary()
            local.update { it.copy(message = "导入 $imported 条媒体记录，分类已按目录与文件名先行判定") }
        }
    }

    /** Reads EXIF headers only — GPS, capture time and camera model, no pixel decoding. */
    fun collectProvenance() {
        run("正在补采定位与来源") {
            val report = media.enrichProvenance { done, total ->
                local.update { it.copy(progress = MediaProgress(done, total, "读取 EXIF 头")) }
            }
            local.update {
                it.copy(
                    message = "读了 ${report.probed} 张：${report.located} 张带 GPS，${report.photographed} 张有相机型号，" +
                        "${report.unreadable} 张头部没有信息",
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

    fun binMarked() {
        val current = state.value
        val refs: List<MediaRef> = current.rows.filter { it.mediaId in current.marked }.map(MediaInsightEntity::toMediaRef)
        if (refs.isEmpty()) return
        run("正在回收") {
            apply(sweeper.bin(refs, "照片分类清理：${current.selected?.label ?: "全部照片"}"))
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
        const val PAGE_LIMIT = 240
    }
}
