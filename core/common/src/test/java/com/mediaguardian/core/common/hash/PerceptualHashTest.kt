package com.mediaguardian.core.common.hash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerceptualHashTest {

    private fun gradient(columns: Int, rows: Int, step: Int = 4): IntArray =
        IntArray(columns * rows) { index -> (index % columns) * step }

    @Test
    fun `an increasing ramp sets no bits`() {
        // dHash only sets a bit when the left neighbour is brighter.
        assertEquals(0L, PerceptualHash.dHash(gradient(PerceptualHash.DHASH_COLUMNS, PerceptualHash.DHASH_ROWS)))
    }

    @Test
    fun `a reversed ramp sets every bit`() {
        val decreasing = IntArray(PerceptualHash.DHASH_COLUMNS * PerceptualHash.DHASH_ROWS) { index ->
            (PerceptualHash.DHASH_COLUMNS - 1 - index % PerceptualHash.DHASH_COLUMNS) * 8
        }
        val bits = PerceptualHash.DHASH_COLUMNS.minus(1) * PerceptualHash.DHASH_ROWS

        assertEquals(bits, PerceptualHash.hammingDistance(PerceptualHash.dHash(decreasing), 0L))
    }

    @Test
    fun `hashes survive a uniform brightness shift`() {
        val base = gradient(PerceptualHash.DHASH_COLUMNS, PerceptualHash.DHASH_ROWS, step = 6)
        val brighter = IntArray(base.size) { (base[it] + 40).coerceAtMost(255) }

        assertEquals(PerceptualHash.dHash(base), PerceptualHash.dHash(brighter))
    }

    @Test
    fun `a flat patch has no pixel above its own mean`() {
        val flat = IntArray(PerceptualHash.DHASH_COLUMNS * PerceptualHash.DHASH_ROWS) { 128 }

        assertEquals(0L, PerceptualHash.aHash(flat))
    }

    @Test
    fun `downsampling picks the nearest source column and row`() {
        val src = IntArray(16) { it }
        val out = PerceptualHash.Grid.downsample(src, 4, 4, 2, 2)

        assertEquals(4, out.size)
        assertEquals(0, out[0])
        assertEquals(2, out[1])
        assertEquals(8, out[2])
        assertEquals(10, out[3])
    }

    @Test
    fun `identical hashes group and distant ones stay alone`() {
        val groups = PerceptualHash.groupByDistance(listOf(0L, 0L, 1L, -1L), maxDistance = 0)

        assertEquals(1, groups.size)
        assertEquals(listOf(0, 1), groups.single())
    }

    @Test
    fun `single linkage merges through a chain`() {
        // a~b differs by 1 bit, b~c differs by 1 bit, a~c by 2 — one group at distance 1.
        val groups = PerceptualHash.groupByDistance(listOf(0b000L, 0b001L, 0b011L), maxDistance = 1)

        assertEquals(listOf(0, 1, 2), groups.single())
    }

    @Test
    fun `fewer than two inputs cannot form a group`() {
        assertTrue(PerceptualHash.groupByDistance(listOf(1L), maxDistance = 4).isEmpty())
        assertEquals(2, PerceptualHash.hammingDistance(0b101L, 0b110L))
    }
}
