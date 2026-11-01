package com.mediaguardian.feature.media.cluster

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import com.mediaguardian.core.common.geo.GeoCluster
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.data.db.ClusterGroupEntity
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.media.common.MediaThumbnail
import com.mediaguardian.feature.media.common.label

/**
 * Cluster review: one card per group, collapsed by default because a library produces hundreds of
 * them. The keeper is always shown first and outlined, so "delete the rest" is a decision the user
 * can see the basis of.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClusterScreen(
    onBack: () -> Unit,
    viewModel: ClusterViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }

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
                        Text("相似内容分组", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${state.groups.size} 组 · 约可回收 ${ByteFormat.human(state.reclaimableBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        bottomBar = {
            if (state.markedCount > 0) {
                Column(Modifier.background(Palette.SurfaceRaised).padding(16.dp)) {
                    Text(
                        "已选 ${state.markedCount} 张 · ${ByteFormat.human(state.markedBytes)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text("媒体文件会经系统回收站，确认后仍可还原", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = viewModel::clearMarks) { Text("取消选择") }
                        Button(onClick = { confirmDelete = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("移入回收站")
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClusterMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.mode == mode,
                            onClick = { viewModel.setMode(mode) },
                            label = { Text(mode.basis.label()) },
                        )
                    }
                }
                if (state.mode == ClusterMode.LOCATION) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "两张照片相距 ${GeoCluster.DEFAULT_RADIUS_METERS.toInt()} 米内算同一个地点；" +
                            "组名里的坐标只精确到小数后 3 位（约 100 米），没有地名是因为这台机器无法反查。",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                    )
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = viewModel::recluster, enabled = !state.busy) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text("重新聚类")
                    }
                    TextButton(onClick = viewModel::dropClusters, enabled = !state.busy && state.groups.isNotEmpty()) {
                        Text("清除分组")
                    }
                }
            }

            if (state.busy) {
                item {
                    val p = state.progress
                    BusyBar(
                        label = p?.stage ?: "处理中",
                        progress = if (p != null && p.total > 0) p.done.toFloat() / p.total.toFloat() else null,
                    )
                }
            }

            if (state.groups.isEmpty()) {
                item {
                    SectionCard {
                        Text(
                            state.emptyHint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                }
            }

            items(state.groups, key = { it.id }) { group ->
                GroupCard(
                    group = group,
                    members = state.members[group.id],
                    expanded = group.id in state.expanded,
                    marked = state.marked,
                    onToggle = { viewModel.toggleGroup(group) },
                    onMarkRest = { viewModel.markRestOf(group) },
                    onToggleMark = viewModel::toggleMark,
                )
            }
        }
    }

    if (confirmDelete) {
        ConfirmAction(
            title = "移入回收站？",
            message = "已选 ${state.markedCount} 张，共 ${ByteFormat.human(state.markedBytes)}。系统会逐批确认，30 天内可还原。",
            confirmLabel = "移入回收站",
            onConfirm = {
                confirmDelete = false
                viewModel.deleteMarked()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun GroupCard(
    group: ClusterGroupEntity,
    members: List<MediaRef>?,
    expanded: Boolean,
    marked: Set<Long>,
    onToggle: () -> Unit,
    onMarkRest: () -> Unit,
    onToggleMark: (MediaRef) -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(group.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${group.memberIds.split(',').size} 张 · 可回收 ${ByteFormat.human(group.reclaimableBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.OnSurfaceMuted,
                )
            }
            StatusChip("保留最佳", Palette.Success)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onToggle) { Text(if (expanded) "收起" else "展开") }
            TextButton(onClick = onMarkRest) { Text("选中其余", color = Palette.Primary) }
        }
        if (expanded) {
            if (members == null) {
                BusyBar("读取成员")
            } else {
                MemberGrid(refs = members, keeperId = group.keeperId, marked = marked, onToggleMark = onToggleMark)
            }
        }
    }
}

private const val GRID_COLUMNS = 4

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MemberGrid(
    refs: List<MediaRef>,
    keeperId: Long,
    marked: Set<Long>,
    onToggleMark: (MediaRef) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        refs.chunked(GRID_COLUMNS).forEach { rowRefs ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowRefs.forEach { ref ->
                    val isKeeper = ref.id == keeperId
                    val isMarked = ref.id in marked
                    Box(
                        Modifier
                            .size(84.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Palette.SurfaceSunken)
                            .border(
                                width = if (isKeeper || isMarked) 2.dp else 0.dp,
                                color = when {
                                    isMarked -> Palette.Danger
                                    isKeeper -> Palette.Success
                                    else -> Color.Transparent
                                },
                                shape = RoundedCornerShape(8.dp),
                            )
                            .combinedClickable(
                                onClick = { if (!isKeeper) onToggleMark(ref) },
                                onLongClick = { onToggleMark(ref) },
                            ),
                    ) {
                        MediaThumbnail(
                            uri = ref.uri,
                            modifier = Modifier.matchParentSize(),
                            shape = RoundedCornerShape(8.dp),
                            overlay = if (isKeeper) "保留" else ByteFormat.human(ref.sizeBytes),
                            overlayColor = if (isKeeper) Palette.Success else Palette.OnSurface,
                        )
                        if (isMarked) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                tint = Palette.Danger,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp),
                            )
                        }
                    }
                }
                repeat(GRID_COLUMNS - rowRefs.size) { Spacer(Modifier.size(84.dp)) }
            }
        }
    }
}
