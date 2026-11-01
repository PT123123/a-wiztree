package com.mediaguardian.core.common.model

/**
 * One row of the scanned filesystem. Stored flat (parentId + depth) instead of as an object
 * graph so a multi-million-entry index stays affordable in Room.
 */
data class FileEntry(
    val id: Long,
    val parentId: Long?,
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val lastModifiedMillis: Long,
    val depth: Int,
    val mimeType: String? = null,
    /** Present when the row came from MediaStore, so deletion can use the provider instead of the path. */
    val mediaStoreId: Long? = null,
) {
    val isMedia: Boolean
        get() = mimeType?.startsWith("image/") == true || mimeType?.startsWith("video/") == true
}

/** Aggregated roll-up for a directory, produced after the walk completes. */
data class DirectoryRollup(
    val path: String,
    val ownBytes: Long,
    val descendantBytes: Long,
    val descendantCount: Long,
)
