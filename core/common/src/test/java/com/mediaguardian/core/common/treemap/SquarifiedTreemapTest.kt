package com.mediaguardian.core.common.treemap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The treemap is the one place where a wrong number is immediately visible to the user as a wrong
 * picture, so the maths is pinned here rather than eyeballed on a device.
 */
class SquarifiedTreemapTest {

    private val bounds = TreemapRect(0f, 0f, 400f, 300f)

    private fun items(vararg sizes: Long) = sizes.mapIndexed { index, size ->
        TreemapItem(id = index.toLong(), label = "n$index", sizeBytes = size)
    }

    @Test
    fun `cells cover the bounds without leaving a band behind`() {
        val cells = SquarifiedTreemap.layout(items(1_000L, 700L, 500L, 300L, 120L, 40L), bounds)

        assertEquals(6, cells.size)
        val area = cells.sumOf { it.rect.area.toDouble() }.toFloat()
        assertEquals(bounds.area, area, bounds.area * 0.02f)
    }

    @Test
    fun `every cell stays inside the bounds`() {
        SquarifiedTreemap.layout(items(9_000L, 2_000L, 800L, 100L, 50L, 25L, 10L, 5L), bounds).forEach { cell ->
            val rect = cell.rect
            assertTrue("left out of bounds: $rect", rect.x >= -0.01f)
            assertTrue("top out of bounds: $rect", rect.y >= -0.01f)
            assertTrue("right out of bounds: $rect", rect.right <= bounds.right + 0.01f)
            assertTrue("bottom out of bounds: $rect", rect.bottom <= bounds.bottom + 0.01f)
        }
    }

    @Test
    fun `areas follow byte ratios`() {
        val cells = SquarifiedTreemap.layout(items(3_000L, 1_000L), bounds)
        val biggest = cells.first { it.id == 0L }
        val smallest = cells.first { it.id == 1L }

        assertEquals(3f, biggest.rect.area / smallest.rect.area, 0.05f)
    }

    @Test
    fun `the largest file is placed first`() {
        val cells = SquarifiedTreemap.layout(items(10L, 5_000L, 200L), bounds)

        assertEquals(1L, cells.first().id)
    }

    @Test
    fun `zero byte rows are dropped instead of drawn as slivers`() {
        val cells = SquarifiedTreemap.layout(items(0L, 1_000L, 0L), bounds)

        assertEquals(1, cells.size)
        assertEquals(1L, cells.single().id)
    }

    @Test
    fun `empty input or empty bounds produce no cells`() {
        assertTrue(SquarifiedTreemap.layout(emptyList(), bounds).isEmpty())
        assertTrue(SquarifiedTreemap.layout(items(10L), TreemapRect(0f, 0f, 0f, 300f)).isEmpty())
    }

    @Test
    fun `hit testing reads the rect that owns the point`() {
        val cells = SquarifiedTreemap.layout(items(5_000L, 1_000L), bounds)
        val first = cells.first { it.sizeBytes == 5_000L }

        assertTrue(first.rect.contains(first.rect.x + 1f, first.rect.y + 1f))
        assertTrue(!first.rect.contains(bounds.right - 0.5f, bounds.bottom - 0.5f) || first.rect.area > bounds.area / 2f)
    }
}
