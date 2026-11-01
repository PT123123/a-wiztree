package com.mediaguardian.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mediaguardian.core.common.classify.PhotoCategory

/**
 * The on-disk equivalent of WizTree's saved index. Keeping the scan result queryable is what makes
 * the treemap open instantly the second time, and what lets a delete be reversed by path.
 */
@Entity(tableName = "scan_run")
data class ScanRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rootPath: String,
    /** Stored as text so a device log reads as "WHOLE_VOLUME" rather than an enum ordinal. */
    val mode: String,
    val totalBytes: Long,
    val fileCount: Long,
    val directoryCount: Long,
    val startedAtMillis: Long,
    val finishedAtMillis: Long,
    /** MediaStore runs only see part of the volume, and the UI has to keep saying so. */
    val partial: Boolean,
)

@Entity(
    tableName = "file_node",
    primaryKeys = ["snapshotId", "nodeId"],
    indices = [
        Index(value = ["snapshotId", "parentId"], name = "idx_file_node_parent"),
        Index(value = ["snapshotId", "sizeBytes"], name = "idx_file_node_size"),
        Index(value = ["snapshotId", "path"], name = "idx_file_node_path", unique = true),
    ],
)
data class FileNodeEntity(
    val snapshotId: Long,
    val nodeId: Long,
    val parentId: Long?,
    val name: String,
    val path: String,
    /** For a directory this is the rolled-up descendant total, not its own inode size. */
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val lastModifiedMillis: Long,
    val depth: Int,
    val mimeType: String?,
    val mediaStoreId: Long?,
)

@Entity(
    tableName = "trash_item",
    indices = [Index(value = ["state", "expiresAtMillis"], name = "idx_trash_state")],
)
data class TrashItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val originalPath: String,
    val stagingPath: String?,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val strategy: String,
    val state: String,
    val deletedAtMillis: Long,
    val expiresAtMillis: Long,
    val mediaStoreId: Long?,
    val snapshotId: Long?,
    /** Non-null once the row came from a cluster or duplicate sweep rather than a manual delete. */
    val originLabel: String?,
)

/**
 * Per-image evidence. Persisted because hashing a large library is minutes of work, and the user
 * should never pay for it again just to reopen a screen.
 */
@Entity(
    tableName = "media_insight",
    indices = [
        Index(value = ["dHash"], name = "idx_insight_dhash"),
        Index(value = ["kind", "category"], name = "idx_insight_category"),
        Index(value = ["latitude", "longitude"], name = "idx_insight_geo"),
    ],
)
data class MediaInsightEntity(
    @PrimaryKey val mediaId: Long,
    val uri: String,
    val path: String?,
    val kind: String,
    val displayName: String,
    val sizeBytes: Long,
    val widthPx: Int,
    val heightPx: Int,
    val durationMillis: Long,
    val bucketId: Long,
    val bucketName: String,
    val takenAtMillis: Long,
    /** 64-bit difference hash; null until the image has actually been decoded. */
    val dHash: Long?,
    val laplacianVariance: Float?,
    val meanLuma: Float?,
    val highlightClipRatio: Float?,
    val shadowClipRatio: Float?,
    val uniqueLumaBuckets: Int?,
    val isScreenshot: Boolean,
    /** Comma-separated [com.mediaguardian.core.common.model.JunkReason] names. */
    val junkReasons: String?,
    val junkConfidence: Float,
    val latitude: Double?,
    val longitude: Double?,
    val analyzedAtMillis: Long,
    /** Computed twice: from folder/name at import, then again once EXIF has been read. */
    @ColumnInfo(defaultValue = "NO_SOURCE")
    val category: String = PhotoCategory.NO_SOURCE.name,
    /** Which rule won, shown verbatim so a wrong bucket is diagnosable instead of mysterious. */
    val categoryReason: String? = null,
    /** EXIF make/model; both null until [provenanceAtMillis] is non-zero. */
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    /** When provenance was last read, so a re-run only touches rows nobody has probed yet. */
    @ColumnInfo(defaultValue = "0")
    val provenanceAtMillis: Long = 0L,
)

@Entity(tableName = "cluster_group")
data class ClusterGroupEntity(
    @PrimaryKey val id: String,
    val basis: String,
    val label: String,
    val keeperId: Long,
    val totalBytes: Long,
    val reclaimableBytes: Long,
    /** CSV of member media ids; group sizes are small enough that a join table would be overhead. */
    val memberIds: String,
    val createdAtMillis: Long,
)
