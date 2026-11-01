package com.mediaguardian.core.common.cluster

import com.mediaguardian.core.common.geo.GeoCluster
import com.mediaguardian.core.common.hash.PerceptualHash
import com.mediaguardian.core.common.model.ClusterBasis
import com.mediaguardian.core.common.model.ClusterGroup
import com.mediaguardian.core.common.model.QualitySignals
import java.util.Locale
import kotlin.math.abs

/**
 * Turns per-image evidence into actionable groups. The keeper rule is what makes a "similar
 * photos" cluster safe to act on: the sharpest, largest frame is never the one offered for removal.
 */
data class ClusterCandidate(
    val mediaId: Long,
    val label: String,
    val sizeBytes: Long,
    val perceptualHash: Long?,
    /** Millis since epoch the frame was captured, when known. */
    val takenAtMillis: Long,
    val signals: QualitySignals?,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

object ClusterPlanner {

    fun nearDuplicates(
        candidates: List<ClusterCandidate>,
        maxHammingDistance: Int,
    ): List<ClusterGroup> {
        val usable = candidates.filter { it.perceptualHash != null }
        if (usable.size < 2) return emptyList()

        val hashes = usable.map { it.perceptualHash!! }
        return PerceptualHash.groupByDistance(hashes, maxHammingDistance)
            .map { indices -> indices.map(usable::get) }
            .map { members -> group("dup", ClusterBasis.NEAR_DUPLICATE, members) }
    }

    /** Buckets by capture time so a burst or an evening out becomes one selectable card. */
    fun byTime(
        candidates: List<ClusterCandidate>,
        windowMillis: Long,
        minMembers: Int = 3,
    ): List<ClusterGroup> {
        val timed = candidates.filter { it.takenAtMillis > 0 }.sortedBy { it.takenAtMillis }
        if (timed.size < minMembers) return emptyList()

        val groups = mutableListOf<ClusterGroup>()
        var bucket = mutableListOf<ClusterCandidate>()
        for (candidate in timed) {
            if (bucket.isEmpty() || candidate.takenAtMillis - bucket.last().takenAtMillis <= windowMillis) {
                bucket += candidate
            } else {
                if (bucket.size >= minMembers) groups += group("time", ClusterBasis.TIME, bucket)
                bucket = mutableListOf(candidate)
            }
        }
        if (bucket.size >= minMembers) groups += group("time", ClusterBasis.TIME, bucket)
        return groups
    }

    fun byDeviceBucket(candidates: List<ClusterCandidate>, bucketNames: Map<Long, String>): List<ClusterGroup> =
        candidates.filter { it.label.isNotBlank() }
            .groupBy { bucketNames[it.mediaId] ?: it.label }
            .filter { it.value.size >= 2 }
            .map { (_, members) -> group("bucket", ClusterBasis.DEVICE_BUCKET, members) }

    /**
     * Groups frames shot within [radiusMeters] of one another. [placeNameOf] turns a centroid into a
     * place name when the device can resolve one; the coordinate is always shown too, because a
     * grouping radius means nothing to a reader unless the number is on screen.
     */
    fun byLocation(
        candidates: List<ClusterCandidate>,
        radiusMeters: Double = GeoCluster.DEFAULT_RADIUS_METERS,
        minMembers: Int = GeoCluster.MIN_MEMBERS,
        placeNameOf: ((centroidLatitude: Double, centroidLongitude: Double) -> String?)? = null,
    ): List<ClusterGroup> {
        val tagged = candidates.filter { it.latitude != null && it.longitude != null }
        if (tagged.size < minMembers) return emptyList()
        val byId = tagged.associateBy { it.mediaId }
        return GeoCluster
            .group(
                tagged.map { GeoCluster.GeoPoint(it.mediaId, it.latitude!!, it.longitude!!) },
                radiusMeters,
                minMembers,
            )
            .map { cluster ->
                val members = cluster.memberIds.mapNotNull(byId::get)
                if (members.size < minMembers) return@map null
                val place = placeNameOf?.invoke(cluster.centroidLatitude, cluster.centroidLongitude)
                val where = listOfNotNull(place, formatCoordinate(cluster.centroidLatitude, cluster.centroidLongitude))
                    .joinToString(" · ")
                group("loc", ClusterBasis.LOCATION, members, label = "$where · ${members.size} 张同地点照片")
            }
            .filterNotNull()
    }

    /** Three decimals is ~100 m, which is finer than the grouping radius and readable as a place. */
    fun formatCoordinate(latitude: Double, longitude: Double): String {
        val northSouth = if (latitude >= 0.0) "N" else "S"
        val eastWest = if (longitude >= 0.0) "E" else "W"
        return String.format(Locale.US, "%.3f%s %.3f%s", abs(latitude), northSouth, abs(longitude), eastWest)
    }

    private fun group(
        prefix: String,
        basis: ClusterBasis,
        members: List<ClusterCandidate>,
        label: String = basis.labelFor(members),
    ): ClusterGroup {
        val keeper = pickKeeper(members)
        val total = members.sumOf { it.sizeBytes }
        val reclaimable = total - keeper.sizeBytes.coerceAtLeast(0L)
        return ClusterGroup(
            id = "$prefix-${members.minOf { it.mediaId }}",
            basis = basis,
            label = label,
            memberIds = members.map { it.mediaId },
            totalBytes = total,
            reclaimableBytes = reclaimable.coerceAtLeast(0L),
            keeperId = keeper.mediaId,
        )
    }

    /** Sharpness wins over resolution; size breaks ties so the biggest frame is kept. */
    private val keeperOrder: Comparator<ClusterCandidate> = compareBy(
        { it.signals?.laplacianVariance ?: -1f },
        { it.signals?.megapixels ?: 0f },
        { it.sizeBytes },
    )

    private fun pickKeeper(members: List<ClusterCandidate>): ClusterCandidate = members.maxWith(keeperOrder)

    private fun ClusterBasis.labelFor(members: List<ClusterCandidate>): String = when (this) {
        ClusterBasis.NEAR_DUPLICATE -> "${members.size} 张相似照片"
        ClusterBasis.TIME -> "${members.size} 张连续拍摄"
        ClusterBasis.LOCATION -> "${members.size} 张同地点照片"
        ClusterBasis.DEVICE_BUCKET -> "${members.size} 张来自 ${members.first().label}"
    }
}
