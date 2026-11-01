package com.mediaguardian.core.common.model

enum class MediaKind { IMAGE, VIDEO, AUDIO }

/**
 * A media row as the system sees it. [uri] is what the UI must load through (Coil/Glide);
 * [path] is only populated when the file is reachable as a real filesystem path, which
 * requires WHOLE_VOLUME access.
 */
data class MediaRef(
    val id: Long,
    val uri: String,
    val path: String?,
    val displayName: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val dateTakenMillis: Long,
    val bucketId: Long,
    val bucketName: String,
    val pathLooksLikeScreenshot: Boolean = false,
) {
    val megapixels: Float
        get() = if (width <= 0 || height <= 0) 0f else (width.toLong() * height.toLong()) / 1_000_000f
}

enum class ClusterBasis { NEAR_DUPLICATE, TIME, LOCATION, DEVICE_BUCKET }

data class ClusterGroup(
    val id: String,
    val basis: ClusterBasis,
    val label: String,
    val memberIds: List<Long>,
    val totalBytes: Long,
    /** Everything that could be freed by keeping only [keeperId]. */
    val reclaimableBytes: Long,
    val keeperId: Long,
)
