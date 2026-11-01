package com.mediaguardian.feature.media.cluster

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.ClusterBasis
import com.mediaguardian.core.common.model.JunkThresholds
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.data.db.ClusterGroupEntity
import com.mediaguardian.core.data.repository.MediaRepository
import com.mediaguardian.core.data.repository.TrashRepository
import com.mediaguardian.core.storage.delete.PendingConfirmation
import com.mediaguardian.core.storage.delete.TrashIntentFactory
import com.mediaguardian.feature.media.common.MediaProgress
import com.mediaguardian.feature.media.common.MediaSweeper
import com.mediaguardian.feature.media.common.Sweep
import com.mediaguardian.feature.media.common.label
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Every basis the planner can compute from stored evidence, in the order the chips show them. */
enum class ClusterMode(val basis: ClusterBasis) {
    SIMILAR(ClusterBasis.NEAR_DUPLICATE),
    BURST(ClusterBasis.TIME),
    LOCATION(ClusterBasis.LOCATION),
    ALBUM(ClusterBasis.DEVICE_BUCKET),
}

data class ClusterUiState(
    val mode: ClusterMode = ClusterMode.SIMILAR,
    val groups: List<ClusterGroupEntity> = emptyList(),
    val members: Map<String, List<MediaRef>> = emptyMap(),
    val expanded: Set<String> = emptySet(),
    val marked: Set<Long> = emptySet(),
    val busy: Boolean = false,
    val progress: MediaProgress? = null,
    val analyzedImages: Int = 0,
    val locatedImages: Int = 0,
    val message: String? = null,
    val pending: PendingConfirmation? = null,
) {
    /** Only expanded groups can be marked, so the running total follows them rather than the library. */
    private val markedRefs: List<MediaRef> get() = members.values.flatten().filter { it.id in marked }.distinctBy { it.id }
    val markedBytes: Long get() = markedRefs.sumOf { it.sizeBytes }
    val markedCount: Int get() = markedRefs.size
    val reclaimableBytes: Long get() = groups.sumOf { it.reclaimableBytes }
    val needsAnalysis: Boolean get() = mode == ClusterMode.SIMILAR && analyzedImages == 0

    /**
     * Which precondition this dimension is still missing. A location page that says "还没有分组"
     * sends the user to a 重新聚类 button that cannot possibly help them.
     */
    val emptyHint: String get() = when {
        mode == ClusterMode.LOCATION && locatedImages < MIN_LOCATION_MEMBERS ->
            "带 GPS 的照片只有 $locatedImages 张，凑不成一组。先去「照片分类」页执行「补采定位」——只读 EXIF 头，不解码像素。"
        needsAnalysis -> "还没有感知哈希。请先回到媒体管家首页执行“刷新媒体库”和“分析”。"
        else -> "这个维度下还没有分组，点击“重新聚类”生成。"
    }

    private companion object {
        const val MIN_LOCATION_MEMBERS = 3
    }
}

/**
 * Duplicate and burst review. The keeper rule is what makes bulk cleanup safe here: a group is only
 * ever offered as "everything but the best frame", never as an automatic sweep.
 */
@HiltViewModel
class ClusterViewModel @Inject constructor(
    private val media: MediaRepository,
    trash: TrashRepository,
    intentFactory: TrashIntentFactory,
) : ViewModel() {

    private val clusters = MutableStateFlow<List<ClusterGroupEntity>>(emptyList())
    private val local = MutableStateFlow(LocalState())
    private val sweeper = MediaSweeper(trash, intentFactory)

    private data class LocalState(
        val mode: ClusterMode = ClusterMode.SIMILAR,
        val members: Map<String, List<MediaRef>> = emptyMap(),
        val expanded: Set<String> = emptySet(),
        val marked: Set<Long> = emptySet(),
        val busy: Boolean = false,
        val progress: MediaProgress? = null,
        val message: String? = null,
        val pending: PendingConfirmation? = null,
    )

    val state: StateFlow<ClusterUiState> = combine(
        clusters,
        media.observeAnalyzedCount(),
        media.observeLocatedImages(),
        local,
    ) { groups, analyzed, located, l ->
        ClusterUiState(
            mode = l.mode,
            groups = groups.filter { it.basis == l.mode.basis.name }.sortedByDescending { it.reclaimableBytes },
            members = l.members,
            expanded = l.expanded,
            marked = l.marked,
            busy = l.busy,
            progress = l.progress,
            analyzedImages = analyzed,
            locatedImages = located,
            message = l.message,
            pending = l.pending,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ClusterUiState())

    init {
        viewModelScope.launch { media.observeClusters().collect { rows -> clusters.update { rows } } }
    }

    fun setMode(mode: ClusterMode) {
        local.update { it.copy(mode = mode, marked = emptySet()) }
    }

    /** Expanding a group is where its rows are read, so a hundred collapsed groups costs nothing. */
    fun toggleGroup(group: ClusterGroupEntity) {
        val open = group.id in local.value.expanded
        local.update {
            it.copy(
                expanded = if (open) it.expanded - group.id else it.expanded + group.id,
                members = it.members - group.id,
            )
        }
        if (open) {
            local.update { it.copy(marked = it.marked - group.memberIds.toIdList().toSet()) }
            return
        }
        viewModelScope.launch {
            val refs = media.membersOf(group)
            local.update { it.copy(members = it.members + (group.id to refs)) }
        }
    }

    fun toggleMark(ref: MediaRef) {
        local.update {
            it.copy(marked = if (ref.id in it.marked) it.marked - ref.id else it.marked + ref.id)
        }
    }

    fun clearMarks() {
        local.update { it.copy(marked = emptySet()) }
    }

    /** Marks everything in the group except its keeper — the one action that uses the clustering. */
    fun markRestOf(group: ClusterGroupEntity) {
        viewModelScope.launch {
            val refs = local.value.members[group.id] ?: media.membersOf(group)
            local.update {
                it.copy(
                    members = it.members + (group.id to refs),
                    expanded = it.expanded + group.id,
                    marked = it.marked + refs.filter { ref -> ref.id != group.keeperId }.map { ref -> ref.id },
                )
            }
        }
    }

    /** Recomputes the current mode's groups from the analysis that already exists. */
    fun recluster() {
        run("正在聚类") {
            val groups = when (local.value.mode) {
                ClusterMode.SIMILAR -> media.clusterNearDuplicates(JunkThresholds().duplicateHammingDistance)
                ClusterMode.BURST -> media.clusterByTime()
                ClusterMode.LOCATION -> media.clusterByLocation()
                ClusterMode.ALBUM -> media.clusterByFolder()
            }
            val bytes = groups.sumOf { it.reclaimableBytes }
            // Cached members describe groups that no longer exist once the plan is rebuilt.
            local.update { it.copy(members = emptyMap(), expanded = emptySet(), marked = emptySet()) }
            local.update { it.copy(message = "得到 ${groups.size} 组，约可回收 ${bytes / 1024 / 1024} MB") }
        }
    }

    fun dropClusters() {
        run("正在清除分组") {
            media.clearClusters()
            local.update {
                it.copy(members = emptyMap(), expanded = emptySet(), marked = emptySet(), message = "已清除分组，文件未改动")
            }
        }
    }

    fun deleteMarked() {
        val current = state.value
        val refs = current.members.values.flatten().filter { it.id in current.marked }.distinctBy { it.id }
        if (refs.isEmpty()) return
        run("正在回收") {
            apply(sweeper.bin(refs, "${state.value.mode.basis.label()}清理"))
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

    private fun String.toIdList(): List<Long> = split(',').mapNotNull { it.trim().toLongOrNull() }

    private fun run(stage: String, block: suspend () -> Unit) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, progress = MediaProgress(0, 0, stage)) }
        viewModelScope.launch {
            runCatching { block() }
                .onFailure { error -> local.update { it.copy(message = error.message ?: "处理失败") } }
            local.update { it.copy(busy = false, progress = null) }
        }
    }
}
