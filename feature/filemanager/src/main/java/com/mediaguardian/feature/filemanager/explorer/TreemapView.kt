package com.mediaguardian.feature.filemanager.explorer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.treemap.SquarifiedTreemap
import com.mediaguardian.core.common.treemap.TreemapCell
import com.mediaguardian.core.common.treemap.TreemapItem
import com.mediaguardian.core.common.treemap.TreemapRect
import com.mediaguardian.core.common.util.ByteFormat
import com.mediaguardian.core.designsystem.theme.Palette

/**
 * The WizTree picture: every child of the open folder gets an area proportional to the bytes it
 * holds. Layout runs in pixels because only the composable knows its own bounds, while the
 * squaring algorithm itself stays in `core:common` where it is unit-tested.
 */
@Composable
fun TreemapView(
    nodes: List<FileEntry>,
    selectedPath: String?,
    marked: Set<String>,
    onNodeClick: (FileEntry) -> Unit,
    onNodeLongClick: (FileEntry) -> Unit,
    /**
     * What to show when no cell has bytes. The caller owns the difference between "still being
     * filled" and "genuinely empty" — only it knows whether a scan is on its way here.
     */
    emptyMessage: String,
    modifier: Modifier = Modifier,
) {
    val byId = remember(nodes) { nodes.associateBy { it.id } }
    val measurer = rememberTextMeasurer()

    BoxWithConstraints(modifier) {
        // Constraints are already in pixels, so no density conversion is needed for the layout.
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()

        val cells = remember(nodes, widthPx, heightPx) {
            SquarifiedTreemap.layout(
                items = nodes.map { TreemapItem(it.id, it.name, it.sizeBytes) },
                bounds = TreemapRect(0f, 0f, widthPx, heightPx),
            )
        }
        // Hue is a second reading of size, so rank by bytes rather than by placement order.
        val rankById = remember(cells) {
            cells.sortedByDescending { it.sizeBytes }.mapIndexed { index, cell -> cell.id to index }.toMap()
        }

        if (cells.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(emptyMessage, style = MaterialTheme.typography.labelSmall, color = Palette.OnSurfaceFaint)
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(cells, byId) {
                    detectTapGestures(
                        onTap = { offset -> cellAt(cells, offset)?.let { byId[it.id]?.let(onNodeClick) } },
                        onLongPress = { offset -> cellAt(cells, offset)?.let { byId[it.id]?.let(onNodeLongClick) } },
                    )
                },
        ) {
            val gap = 1.5.dp.toPx()
            cells.forEach { cell ->
                val entry = byId[cell.id] ?: return@forEach
                val selected = entry.path == selectedPath
                val markedCell = entry.path in marked
                val fill = when {
                    selected -> Palette.SurfaceTop
                    markedCell -> Palette.Warning
                    else -> Palette.treemapColor(rankById[cell.id] ?: 0, cells.size)
                }
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(cell.rect.x + gap, cell.rect.y + gap),
                    size = Size((cell.rect.w - gap * 2f).coerceAtLeast(0f), (cell.rect.h - gap * 2f).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(gap * 2f, gap * 2f),
                )
                if (selected || markedCell) {
                    drawRect(
                        color = if (selected) Palette.Primary else Palette.OnSurface,
                        topLeft = Offset(cell.rect.x + gap, cell.rect.y + gap),
                        size = Size((cell.rect.w - gap * 2f).coerceAtLeast(0f), (cell.rect.h - gap * 2f).coerceAtLeast(0f)),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = gap * 1.5f),
                    )
                }
                drawCellLabel(measurer, cell, entry, fill)
            }
        }
    }
}

private fun cellAt(cells: List<TreemapCell>, offset: Offset): TreemapCell? =
    cells.firstOrNull { it.rect.contains(offset.x, offset.y) }

/** Labels only appear once there is room for them; a treemap of 300 slivers must not become noise. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCellLabel(
    measurer: TextMeasurer,
    cell: TreemapCell,
    entry: FileEntry,
    fill: Color,
) {
    val textWidth = (cell.rect.w - 12f)
    if (textWidth < 56f || cell.rect.h < 26f) return
    val ink = if (isDark(fill)) Color.White else Palette.SurfaceSunken

    val name = measurer.measure(
        text = entry.name,
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ink),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        constraints = Constraints(maxWidth = textWidth.toInt()),
    )
    drawText(name, color = ink, topLeft = Offset(cell.rect.x + 6f, cell.rect.y + 4f))

    val remaining = cell.rect.h - 8f - name.size.height
    if (remaining > 15f) {
        val sizeInk = ink.copy(alpha = 0.75f)
        val size = measurer.measure(
            text = ByteFormat.compact(entry.sizeBytes),
            style = TextStyle(fontSize = 10.sp, color = sizeInk),
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            constraints = Constraints(maxWidth = textWidth.toInt()),
        )
        drawText(size, color = sizeInk, topLeft = Offset(cell.rect.x + 6f, cell.rect.y + 4f + name.size.height))
    }
}

private fun isDark(color: Color): Boolean =
    0.299f * color.red + 0.587f * color.green + 0.114f * color.blue < 0.6f
