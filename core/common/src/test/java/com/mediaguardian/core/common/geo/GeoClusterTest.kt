package com.mediaguardian.core.common.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GeoClusterTest {

    private fun point(id: Long, latitude: Double, longitude: Double) = GeoCluster.GeoPoint(id, latitude, longitude)

    @Test
    fun `a degree of latitude is about one hundred eleven kilometres`() {
        val oneDegree = GeoCluster.distanceMeters(0.0, 0.0, 1.0, 0.0)

        assertTrue("got $oneDegree", abs(oneDegree - 111_195.0) < 200.0)
    }

    @Test
    fun `longitude distance shrinks with latitude`() {
        val atEquator = GeoCluster.distanceMeters(0.0, 0.0, 0.0, 1.0)
        val atBeijing = GeoCluster.distanceMeters(39.9, 0.0, 39.9, 1.0)

        assertTrue("equator=$atEquator beijing=$atBeijing", atBeijing < atEquator * 0.79 && atBeijing > atEquator * 0.75)
    }

    @Test
    fun `frames inside the radius form one group and a far frame stays out`() {
        val cluster = GeoCluster.group(
            listOf(
                point(1, 31.2300, 121.4700),
                point(2, 31.2304, 121.4704),
                point(3, 31.2308, 121.4708),
                point(4, 31.3300, 121.5700),
            ),
            radiusMeters = 500.0,
            minMembers = 3,
        ).single()

        assertEquals(listOf(1L, 2L, 3L), cluster.memberIds)
        assertEquals(3, cluster.size)
        assertTrue(cluster.centroidLatitude in 31.23..31.24)
    }

    @Test
    fun `a chain merges neighbours but a group below the minimum is dropped`() {
        val clusters = GeoCluster.group(
            listOf(
                point(1, 31.2300, 121.4700),
                point(2, 31.2304, 121.4700),
                point(3, 31.2308, 121.4700),
                point(4, 39.9000, 116.4000),
                point(5, 39.9002, 116.4002),
            ),
            radiusMeters = 500.0,
            minMembers = 3,
        )

        assertEquals(1, clusters.size)
        assertEquals(listOf(1L, 2L, 3L), clusters.single().memberIds)
    }

    @Test
    fun `two points just outside the radius do not merge`() {
        val start = point(1, 31.2300, 121.4700)
        val far = point(2, 31.2300 + 0.0050, 121.4700)

        assertTrue(GeoCluster.distanceMeters(start.latitude, start.longitude, far.latitude, far.longitude) > 500.0)
        assertTrue(
            GeoCluster.group(
                listOf(start, far, point(3, 31.2400, 121.4800)),
                radiusMeters = 500.0,
                minMembers = 2,
            ).none { it.memberIds.containsAll(listOf(1L, 2L)) },
        )
    }

    @Test
    fun `a wide longitude window keeps a high latitude trip in one group`() {
        // 78° N: one cell of latitude is ~7.5 cells of longitude, so a ±1 window would split this walk.
        val walk = (0 until 4).map { index -> point(1L + index, 78.0, 15.0 + index * 0.0060) }
        val clusters = GeoCluster.group(walk, radiusMeters = 500.0, minMembers = 3)

        assertTrue("expected one group, got $clusters", clusters.size == 1)
        assertEquals(4, clusters.single().size)
    }

    @Test
    fun `fewer points than the minimum never produces a cluster`() {
        assertTrue(GeoCluster.group(listOf(point(1, 0.0, 0.0), point(2, 0.0, 0.001)), 500.0, 3).isEmpty())
        assertTrue(GeoCluster.group(emptyList(), 500.0, 3).isEmpty())
    }

    @Test
    fun `a duplicated media id is collapsed instead of counted twice`() {
        val clusters = GeoCluster.group(
            listOf(point(1, 31.23, 121.47), point(1, 31.2301, 121.4701), point(2, 31.2302, 121.4702), point(3, 31.2303, 121.4703)),
            radiusMeters = 500.0,
            minMembers = 3,
        )

        assertEquals(listOf(1L, 2L, 3L), clusters.single().memberIds)
    }

    @Test
    fun `member order is stable so a re-run keeps the same group identity`() {
        val points = listOf(point(3, 31.23, 121.47), point(1, 31.2304, 121.4704), point(2, 31.2308, 121.4708))

        assertEquals(listOf(1L, 2L, 3L), GeoCluster.group(points, 500.0, 3).single().memberIds)
        assertEquals(listOf(1L, 2L, 3L), GeoCluster.group(points.reversed(), 500.0, 3).single().memberIds)
    }
}
