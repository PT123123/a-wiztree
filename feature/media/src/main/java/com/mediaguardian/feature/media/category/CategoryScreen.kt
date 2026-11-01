package com.mediaguardian.feature.media.category

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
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
import com.mediaguardian.core.common.classify.PhotoCategory
import com.mediaguardian.core.common.cluster.ClusterPlanner
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.designsystem.component.BusyBar
import com.mediaguardian.core.designsystem.component.ConfirmAction
import com.mediaguardian.core.designsystem.component.MetricRow
import com.mediaguardian.core.designsystem.component.SectionCard
import com.mediaguardian.core.designsystem.component.StatusChip
import com.mediaguardian.core.designsystem.theme.Palette
import com.mediaguardian.feature.media.common.MediaThumbnail

/**
 * Photo classification: one chip row for the source piles, one page of rows for the selected pile,
 * and the rule's own sentence under every filename.
 *
 * The 补采 button is the only thing that touches files, and it only opens their EXIF headers — no
 * pixel decoding, no rewriting. Until it runs, most rows sit in 来源不明 and no GPS exists in the
 * index at all, which is exactly what the header numbers are there to admit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryScreen(
    onBack: () -> Unit,
    viewModel: CategoryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmBin by remember { mutableStateOf(false) }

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
                        Text("照片归类", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${state.imageTotal} 张 · ${ByteFormat.human(state.libraryBytes)} · ${state.located} 张带 GPS",
                            style = MaterialTheme.typography.labelSmall,
                            color = Palette.OnSurfaceFaint,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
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
                    Text("经系统回收站移除，确认后仍可还原", style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceMuted)
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = viewModel::clearMarks) { Text("取消选择") }
                        Button(onClick = { confirmBin = true }, modifier = Modifier.weight(1f), enabled = !state.busy) {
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
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item {
                SectionCard(
                    title = "归类与定位",
                    subtitle = "只读目录、文件名与 EXIF 头；不解码像素，也不改写文件",
                ) {
                    if (state.provenancePending > 0) {
                        Button(onClick = viewModel::collectProvenance, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                            Text("补采 ${state.provenancePending} 张的定位与机型")
                        }
                    } else {
                        Text(
                            "每张都读过 EXIF 头了。再跑一次要去「相似内容分组」点「重新聚类」。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = viewModel::refreshLibrary, enabled = !state.busy) { Text("刷新媒体库") }
                        Text(
                            if (state.unlocated > 0) "${state.unlocated} 张没有 GPS 信息" else "全部照片都带定位",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.unlocated > 0) Palette.OnSurfaceFaint else Palette.Success,
                        )
                    }
                    if (state.busy) {
                        Spacer(Modifier.height(10.dp))
                        val p = state.progress
                        BusyBar(
                            label = p?.stage ?: "处理中",
                            detail = if (p != null && p.total > 0) "${p.done}/${p.total}" else null,
                            progress = if (p != null && p.total > 0) p.done.toFloat() / p.total.toFloat() else null,
                        )
                    }
                }
            }

            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.selected == null,
                        onClick = { viewModel.select(null) },
                        label = { Text("全部 ${state.imageTotal}") },
                    )
                    state.chips.forEach { category ->
                        FilterChip(
                            selected = state.selected == category,
                            onClick = { viewModel.select(category) },
                            label = { Text("${category.label} ${state.countOf(category)}") },
                        )
                    }
                }
            }

            if (state.imageTotal == 0) {
                item {
                    SectionCard {
                        Text(
                            "媒体库里还没有图片记录，点上面的“刷新媒体库”先导入。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.OnSurfaceMuted,
                        )
                    }
                }
            }

            state.selected?.let { category ->
                item {
                    MetricRow(
                        label = category.label,
                        value = "${state.countOf(category)} 张 · ${ByteFormat.human(state.bytesOf(category))}",
                    )
                }
            }

            items(state.rows, key = { it.mediaId }) { entity ->
                CategoryRow(
                    entity = entity,
                    marked = entity.mediaId in state.marked,
                    onClick = { viewModel.toggleMark(entity) },
                )
            }

            if (state.rows.isNotEmpty()) {
                item {
                    Text(
                        "按体积倒序显示前 ${state.rows.size} 张 · 已选 ${state.markedCount} 张",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.OnSurfaceFaint,
                    )
                }
            }
        }
    }

    if (confirmBin) {
        ConfirmAction(
            title = "移入回收站？",
            message = "已选 ${state.markedCount} 张，共 ${ByteFormat.human(state.markedBytes)}。系统会逐批确认，30 天内可还原。",
            confirmLabel = "移入回收站",
            onConfirm = {
                confirmBin = false
                viewModel.binMarked()
            },
            onDismiss = { confirmBin = false },
        )
    }
}

@Composable
private fun CategoryRow(
    entity: MediaInsightEntity,
    marked: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (marked) Palette.Primary.copy(alpha = 0.14f) else Palette.SurfaceRaised)
            .border(
                width = if (marked) 1.dp else 0.dp,
                color = if (marked) Palette.Primary else Color.Transparent,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box {
            MediaThumbnail(uri = entity.uri, modifier = Modifier.size(56.dp))
            if (marked) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = Palette.Primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(14.dp),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(entity.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                entity.categoryReason ?: PhotoCategory.NO_SOURCE.label,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.OnSurfaceMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val provenance = buildList {
                val latitude = entity.latitude
                val longitude = entity.longitude
                if (latitude != null && longitude != null) {
                    add(ClusterPlanner.formatCoordinate(latitude, longitude))
                }
                entity.cameraModel?.takeIf { it.isNotBlank() }?.let(::add)
            }
            if (provenance.isNotEmpty()) {
                Text(
                    provenance.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.OnSurfaceFaint,
                )
            }
        }
        StatusChip(PhotoCategory.valueOf(entity.category).label, Palette.Secondary)
        Text(ByteFormat.human(entity.sizeBytes), style = MaterialTheme.typography.bodyMedium)
    }
}
