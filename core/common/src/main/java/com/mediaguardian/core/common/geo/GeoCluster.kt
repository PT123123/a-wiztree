package com.mediaguardian.core.common.geo

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Groups tagged frames by where they were taken.
 *
 * The cell index exists so a 20 000-photo library does not become 20 000² distance checks: a photo
 * only ever compares against photos in its own or a neighbouring degree cell, which is exact for any
 * radius under one cell width. High latitudes widen the longitude window rather than shrinking the
 * radius, and above roughly 78° the capped window can split a group — it never merges two that are
 * further apart than [radiusMeters].
 */
object GeoCluster {

    /** About a city block plus its car park: close enough that a user reads it as "one place". */
    const val DEFAULT_RADIUS_METERS: Double = 500.0

    const val MIN_MEMBERS: Int = 3

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /** Length of one degree of latitude, near enough anywhere a phone takes photos. */
    private const val METERS_PER_DEGREE = 111_320.0

    private const val MAX_LONGITUDE_WINDOW = 8

    data class GeoPoint(
        val mediaId: Long,
        val latitude: Double,
        val longitude: Double,
    )

    data class LocationCluster(
        val centroidLatitude: Double,
        val centroidLongitude: Double,
        /** Ordered by media id so a group's identity survives a re-run. */
        val memberIds: List<Long>,
    ) {
        val size: Int get() = memberIds.size
    }

    fun distanceMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
    ): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val sinHalfLat = sin(dLat / 2.0)
        val sinHalfLon = sin(dLon / 2.0)
        val a = sinHalfLat * sinHalfLat +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sinHalfLon * sinHalfLon
        return 2.0 * EARTH_RADIUS_METERS * asin(min(1.0, sqrt(a)))
    }

    fun group(
        points: List<GeoPoint>,
        radiusMeters: Double = DEFAULT_RADIUS_METERS,
        minMembers: Int = MIN_MEMBERS,
    ): List<LocationCluster> {
        val unique = points.distinctBy { it.mediaId }
        if (unique.size < minMembers || radiusMeters <= 0.0) return emptyList()

        val cellDegrees = radiusMeters / METERS_PER_DEGREE
        val cells = HashMap<CellKey, MutableList<Int>>()
        unique.forEachIndexed { index, point ->
            cells.getOrPut(point.cellKey(cellDegrees)) { mutableListOf() }.add(index)
        }

        val parent = IntArray(unique.size) { it }
        unique.forEachIndexed { index, point ->
            val key = point.cellKey(cellDegrees)
            val window = longitudeWindow(point.latitude)
            for (latStep in -1..1) {
                for (lonStep in -window..window) {
                    val neighbours = cells[CellKey(key.latitudeCell + latStep, key.longitudeCell + lonStep)] ?: continue
                    for (other in neighbours) {
                        if (other <= index) continue
                        val candidate = unique[other]
                        val apart = distanceMeters(point.latitude, point.longitude, candidate.latitude, candidate.longitude)
                        if (apart <= radiusMeters) parent.union(index, other)
                    }
                }
            }
        }

        val buckets = HashMap<Int, MutableList<Int>>()
        unique.indices.forEach { index -> buckets.getOrPut(parent.find(index)) { mutableListOf() }.add(index) }

        return buckets.values
            .filter { it.size >= minMembers }
            .map { indices ->
                val members = indices.map(unique::get)
                LocationCluster(
                    centroidLatitude = members.sumOf { it.latitude } / members.size,
                    centroidLongitude = members.sumOf { it.longitude } / members.size,
                    memberIds = members.map(GeoPoint::mediaId).sorted(),
                )
            }
            .sortedWith(compareByDescending<LocationCluster> { it.size }.thenBy { it.centroidLatitude })
    }

    /** Cells are equal in latitude, but one degree of longitude shrinks as latitude grows. */
    private fun longitudeWindow(latitude: Double): Int {
        val cosLatitude = abs(cos(Math.toRadians(latitude))).coerceAtLeast(0.05)
        // A cell is one radius wide, so a radius of longitude is 1/cos(lat) cells — independent of the
        // radius itself, which is why the window can be a plain cell count.
        val needed = ceil(1.0 / cosLatitude).toInt()
        return needed.coerceIn(1, MAX_LONGITUDE_WINDOW)
    }

    private fun GeoPoint.cellKey(cellDegrees: Double) = CellKey(
        latitudeCell = floor(latitude / cellDegrees).toInt(),
        longitudeCell = floor(longitude / cellDegrees).toInt(),
    )

    private data class CellKey(val latitudeCell: Int, val longitudeCell: Int)

    private fun IntArray.find(index: Int): Int {
        var root = index
        while (this[root] != root) {
            this[root] = this[this[root]]
            root = this[root]
        }
        return root
    }

    private fun IntArray.union(a: Int, b: Int) {
        val rootA = find(a)
        val rootB = find(b)
        if (rootA != rootB) this[maxOf(rootA, rootB)] = minOf(rootA, rootB)
    }
}
