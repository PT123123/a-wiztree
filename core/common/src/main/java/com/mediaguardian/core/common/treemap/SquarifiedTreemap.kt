package com.mediaguardian.core.common.treemap

import kotlin.math.max
import kotlin.math.min

/**
 * Squarified treemap (Bruls, Huizing, van Wijk). Pure geometry so the layout is unit-testable
 * without a device and the UI never re-implements sizing maths.
 */
data class TreemapRect(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
) {
    val area: Float get() = max(0f, w) * max(0f, h)
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val isEmpty: Boolean get() = w <= 0f || h <= 0f

    fun contains(px: Float, py: Float): Boolean = px in x..right && py in y..bottom
}

data class TreemapItem(
    val id: Long,
    val label: String,
    val sizeBytes: Long,
)

data class TreemapCell(
    val id: Long,
    val label: String,
    val sizeBytes: Long,
    val rect: TreemapRect,
)

object SquarifiedTreemap {

    private class Weighted(val item: TreemapItem, val area: Float)

    /** Cells come back ordered by placement; zero-byte items are dropped. */
    fun layout(items: List<TreemapItem>, bounds: TreemapRect): List<TreemapCell> {
        val sorted = items.filter { it.sizeBytes > 0L }.sortedByDescending { it.sizeBytes }
        if (sorted.isEmpty() || bounds.isEmpty) return emptyList()

        val totalBytes = sorted.sumOf { it.sizeBytes }.toDouble()
        val weighted = sorted.map {
            Weighted(it, (it.sizeBytes / totalBytes * bounds.area).toFloat())
        }

        val cells = ArrayList<TreemapCell>(weighted.size)
        var region = bounds
        var index = 0

        while (index < weighted.size) {
            val side = min(region.w, region.h)
            if (side <= 0f) break

            val row = ArrayList<Weighted>()
            var rowArea = 0f
            while (index < weighted.size) {
                val next = weighted[index]
                val candidate = row + next
                val candidateArea = rowArea + next.area
                if (row.isNotEmpty() && worstRatio(candidate, candidateArea, side) > worstRatio(row, rowArea, side)) {
                    break
                }
                row += next
                rowArea = candidateArea
                index++
            }
            if (row.isEmpty()) break

            val placement = placeRow(row, rowArea, region)
            cells += placement.cells
            region = placement.remaining
        }
        return cells
    }

    /** Ratio of the longest to shortest side among the row's cells; lower is better. */
    private fun worstRatio(row: List<Weighted>, rowArea: Float, side: Float): Float {
        if (row.isEmpty() || rowArea <= 0f || side <= 0f) return Float.MAX_VALUE
        var maxArea = 0f
        var minArea = Float.MAX_VALUE
        for (item in row) {
            maxArea = max(maxArea, item.area)
            minArea = min(minArea, item.area)
        }
        if (minArea <= 0f) return Float.MAX_VALUE
        val side2 = side * side
        val area2 = rowArea * rowArea
        return max(side2 * maxArea / area2, area2 / (side2 * minArea))
    }

    private class Placement(val cells: List<TreemapCell>, val remaining: TreemapRect)

    private fun placeRow(row: List<Weighted>, rowArea: Float, region: TreemapRect): Placement {
        val side = min(region.w, region.h)
        val thickness = if (side <= 0f) 0f else rowArea / side
        if (thickness <= 0f) return Placement(emptyList(), region)

        // A row always runs along the region's shorter edge, so the band is as square as possible.
        val layAlongWidth = region.w <= region.h
        val cells = ArrayList<TreemapCell>(row.size)
        var offset = 0f

        for (entry in row) {
            val itemArea = entry.area
            if (layAlongWidth) {
                val itemWidth = itemArea / thickness
                cells += TreemapCell(entry.item.id, entry.item.label, entry.item.sizeBytes,
                    TreemapRect(region.x + offset, region.y, itemWidth, thickness))
                offset += itemWidth
            } else {
                val itemHeight = itemArea / thickness
                cells += TreemapCell(entry.item.id, entry.item.label, entry.item.sizeBytes,
                    TreemapRect(region.x, region.y + offset, thickness, itemHeight))
                offset += itemHeight
            }
        }

        val remaining = if (layAlongWidth) {
            TreemapRect(region.x, region.y + thickness, region.w, max(0f, region.h - thickness))
        } else {
            TreemapRect(region.x + thickness, region.y, max(0f, region.w - thickness), region.h)
        }
        return Placement(cells, remaining)
    }
}
