package com.mediaguardian.core.data.mapper

import com.mediaguardian.core.common.classify.PhotoCategory
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.JunkReason
import com.mediaguardian.core.common.model.MediaKind
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.common.model.QualitySignals
import com.mediaguardian.core.common.model.TrashEntry
import com.mediaguardian.core.common.model.TrashStrategy
import com.mediaguardian.core.data.db.FileNodeEntity
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.data.db.TrashItemEntity

/**
 * The only place domain rows become database rows. Enums go out as names so a hand-edited
 * database stays readable, and so reordering an enum can never silently corrupt old records.
 */
fun FileEntry.toEntity(snapshotId: Long) = FileNodeEntity(
    snapshotId = snapshotId,
    nodeId = id,
    parentId = parentId,
    name = name,
    path = path,
    sizeBytes = sizeBytes,
    isDirectory = isDirectory,
    lastModifiedMillis = lastModifiedMillis,
    depth = depth,
    mimeType = mimeType,
    mediaStoreId = mediaStoreId,
)

fun FileNodeEntity.toDomain() = FileEntry(
    id = nodeId,
    parentId = parentId,
    name = name,
    path = path,
    sizeBytes = sizeBytes,
    isDirectory = isDirectory,
    lastModifiedMillis = lastModifiedMillis,
    depth = depth,
    mimeType = mimeType,
    mediaStoreId = mediaStoreId,
)

fun TrashItemEntity.toDomain() = TrashEntry(
    id = id,
    name = name,
    originalPath = originalPath,
    stagingPath = stagingPath,
    sizeBytes = sizeBytes,
    isDirectory = isDirectory,
    strategy = enumOrDefault(strategy, TrashStrategy.DIRECT_DELETE),
    deletedAtMillis = deletedAtMillis,
    expiresAtMillis = expiresAtMillis,
    mediaStoreId = mediaStoreId,
)

fun TrashEntry.toEntity(state: TrashState = TrashState.ACTIVE, snapshotId: Long? = null, originLabel: String? = null) =
    TrashItemEntity(
        id = id,
        name = name,
        originalPath = originalPath,
        stagingPath = stagingPath,
        sizeBytes = sizeBytes,
        isDirectory = isDirectory,
        strategy = strategy.name,
        state = state.name,
        deletedAtMillis = deletedAtMillis,
        expiresAtMillis = expiresAtMillis,
        mediaStoreId = mediaStoreId,
        snapshotId = snapshotId,
        originLabel = originLabel,
    )

enum class TrashState { ACTIVE, RESTORED, PURGED }

fun MediaInsightEntity.toMediaRef() = MediaRef(
    id = mediaId,
    uri = uri,
    path = path,
    displayName = displayName,
    kind = enumOrDefault(kind, MediaKind.IMAGE),
    sizeBytes = sizeBytes,
    width = widthPx,
    height = heightPx,
    durationMillis = durationMillis,
    dateTakenMillis = takenAtMillis,
    bucketId = bucketId,
    bucketName = bucketName,
    pathLooksLikeScreenshot = isScreenshot,
)

fun MediaInsightEntity.toSignals(): QualitySignals = QualitySignals(
    laplacianVariance = laplacianVariance ?: 0f,
    meanLuma = meanLuma ?: 0f,
    highlightClipRatio = highlightClipRatio ?: 0f,
    shadowClipRatio = shadowClipRatio ?: 0f,
    megapixels = if (widthPx > 0 && heightPx > 0) {
        (widthPx.toLong() * heightPx.toLong()) / 1_000_000f
    } else {
        0f
    },
    uniqueLumaBuckets = uniqueLumaBuckets ?: 0,
    screenshotDetected = isScreenshot,
)

fun MediaInsightEntity.junkReasonSet(): Set<JunkReason> =
    junkReasons
        ?.split(',')
        ?.mapNotNull { raw -> runCatching { JunkReason.valueOf(raw.trim()) }.getOrNull() }
        ?.toSet()
        ?: emptySet()

/** An unknown name reads as unclassified rather than throwing at render time. */
fun MediaInsightEntity.toPhotoCategory(): PhotoCategory = enumOrDefault(category, PhotoCategory.NO_SOURCE)

fun Set<JunkReason>.toCsv(): String? = if (isEmpty()) null else joinToString(",") { it.name }

private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T?): T {
    val match = runCatching { enumValueOf<T>(name) }.getOrNull()
    return match ?: default ?: enumValues<T>().first()
}
