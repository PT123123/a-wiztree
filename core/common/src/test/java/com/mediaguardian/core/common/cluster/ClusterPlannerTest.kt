package com.mediaguardian.core.common.cluster

import com.mediaguardian.core.common.model.ClusterBasis
import com.mediaguardian.core.common.model.QualitySignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClusterPlannerTest {

    private fun candidate(
        id: Long,
        sizeBytes: Long,
        hash: Long?,
        takenAtMillis: Long = 0L,
        sharpness: Float = 100f,
        megapixels: Float = 12f,
        label: String = "Camera",
        latitude: Double? = null,
        longitude: Double? = null,
    ) = ClusterCandidate(
        mediaId = id,
        label = label,
        sizeBytes = sizeBytes,
        perceptualHash = hash,
        takenAtMillis = takenAtMillis,
        signals = QualitySignals(laplacianVariance = sharpness, megapixels = megapixels),
        latitude = latitude,
        longitude = longitude,
    )

    @Test
    fun `unhashable rows never join a duplicate group`() {
        val groups = ClusterPlanner.nearDuplicates(
            listOf(candidate(1, 10L, null), candidate(2, 10L, null)),
            maxHammingDistance = 6,
        )

        assertTrue(groups.isEmpty())
    }

    @Test
    fun `the keeper is the sharpest frame and reclaim excludes it`() {
        val members = listOf(
            candidate(1, 5_000L, 0L, sharpness = 20f),
            candidate(2, 4_000L, 1L, sharpness = 300f),
            candidate(3, 3_000L, 1L, sharpness = 90f),
        )
        val group = ClusterPlanner.nearDuplicates(members, maxHammingDistance = 2).single()

        assertEquals(2L, group.keeperId)
        assertEquals(12_000L, group.totalBytes)
        assertEquals(8_000L, group.reclaimableBytes)
        assertEquals(ClusterBasis.NEAR_DUPLICATE, group.basis)
        assertEquals(listOf(1L, 2L, 3L), group.memberIds.sorted())
    }

    @Test
    fun `size breaks a sharpness tie`() {
        val group = ClusterPlanner.nearDuplicates(
            listOf(candidate(1, 1_000L, 0L, sharpness = 50f), candidate(2, 9_000L, 0L, sharpness = 50f)),
            maxHammingDistance = 0,
        ).single()

        assertEquals(2L, group.keeperId)
    }

    @Test
    fun `a burst is one bucket and a gap starts another`() {
        val minute = 60_000L
        // Capture times start at one minute, not zero: `takenAtMillis = 0` means the provider gave
        // no timestamp, and those rows are excluded from burst grouping on purpose.
        val candidates = listOf(
            candidate(1, 10L, null, takenAtMillis = minute),
            candidate(2, 10L, null, takenAtMillis = 2 * minute),
            candidate(3, 10L, null, takenAtMillis = 3 * minute),
            candidate(4, 10L, null, takenAtMillis = 60 * minute),
            candidate(5, 10L, null, takenAtMillis = 61 * minute),
            candidate(6, 10L, null, takenAtMillis = 62 * minute),
        )
        val groups = ClusterPlanner.byTime(candidates, windowMillis = 5 * minute)

        assertEquals(2, groups.size)
        assertEquals(listOf(1L, 2L, 3L), groups.first().memberIds)
        assertEquals(ClusterBasis.TIME, groups.first().basis)
        assertEquals("time-4", groups.last().id)
    }

    @Test
    fun `a bucket below the minimum size is not a group`() {
        val groups = ClusterPlanner.byTime(
            listOf(candidate(1, 10L, null, takenAtMillis = 1L), candidate(2, 10L, null, takenAtMillis = 2L)),
            windowMillis = 1_000L,
        )

        assertTrue(groups.isEmpty())
    }

    @Test
    fun `folder grouping uses the bucket name and drops singletons`() {
        val candidates = listOf(
            candidate(1, 10L, null, label = "Camera"),
            candidate(2, 10L, null, label = "Camera"),
            candidate(3, 10L, null, label = "WhatsApp"),
        )
        val groups = ClusterPlanner.byDeviceBucket(
            candidates,
            bucketNames = mapOf(1L to "Camera", 2L to "Camera", 3L to "WhatsApp"),
        )

        assertEquals(1, groups.size)
        assertEquals(ClusterBasis.DEVICE_BUCKET, groups.single().basis)
        assertEquals(listOf(1L, 2L), groups.single().memberIds)
    }

    @Test
    fun `group ids are stable enough to survive a re-run of the same data`() {
        val members = listOf(candidate(7, 10L, 0L), candidate(3, 10L, 0L))
        val first = ClusterPlanner.nearDuplicates(members, maxHammingDistance = 1).single()
        val second = ClusterPlanner.nearDuplicates(members.reversed(), maxHammingDistance = 1).single()

        assertEquals("dup-3", first.id)
        assertEquals(first.id, second.id)
    }

    private fun nearCity() = listOf(
        candidate(1, 3_000L, null, latitude = 31.2300, longitude = 121.4700),
        candidate(2, 2_000L, null, latitude = 31.2304, longitude = 121.4704),
        candidate(3, 1_000L, null, latitude = 31.2308, longitude = 121.4708),
        candidate(4, 1_000L, null, latitude = 39.9000, longitude = 116.4000),
        candidate(5, 1_000L, null, latitude = 39.9040, longitude = 116.4000),
        candidate(6, 1_000L, null, latitude = 39.9080, longitude = 116.4000),
    )

    @Test
    fun `location groups name themselves with the centroid coordinate`() {
        val groups = ClusterPlanner.byLocation(nearCity(), radiusMeters = 500.0, minMembers = 3)

        assertEquals(2, groups.size)
        val first = groups.first()
        assertEquals(ClusterBasis.LOCATION, first.basis)
        assertEquals("loc-1", first.id)
        assertEquals("31.230N 121.470E · 3 张同地点照片", first.label)
    }

    @Test
    fun `a place name leads the label but the coordinate always stays behind it`() {
        val groups = ClusterPlanner.byLocation(
            nearCity(),
            radiusMeters = 500.0,
            minMembers = 3,
            placeNameOf = { _, _ -> "外滩" },
        )

        assertEquals("外滩 · 31.230N 121.470E · 3 张同地点照片", groups.first { it.id == "loc-1" }.label)
    }

    @Test
    fun `untagged frames are left out instead of forming a fake place`() {
        val untagged = listOf(candidate(1, 10L, null), candidate(2, 10L, null), candidate(3, 10L, null))

        assertTrue(ClusterPlanner.byLocation(untagged, radiusMeters = 500.0, minMembers = 3).isEmpty())
    }

    @Test
    fun `a coordinate reads to three decimals so the radius is checkable`() {
        assertEquals("31.230N 121.470E", ClusterPlanner.formatCoordinate(31.22961, 121.47004))
        assertEquals("33.870S 151.210E", ClusterPlanner.formatCoordinate(-33.87, 151.21))
    }
}
