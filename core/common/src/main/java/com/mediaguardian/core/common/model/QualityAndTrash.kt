package com.mediaguardian.core.common.model

import com.mediaguardian.core.common.util.ByteFormat

/** Screenshot and junk-photo classification, derived from cheap signals first. */
data class QualitySignals(
    /** Variance of the Laplacian on a normalised grey patch; lower means blurrier. */
    val laplacianVariance: Float = 0f,
    /** Mean luminance in 0..255. */
    val meanLuma: Float = 0f,
    /** Share of pixels pinned near white. */
    val highlightClipRatio: Float = 0f,
    /** Share of pixels pinned near black. */
    val shadowClipRatio: Float = 0f,
    val megapixels: Float = 0f,
    /** Flat colour histogram, the signature of a UI capture rather than a camera frame. */
    val uniqueLumaBuckets: Int = 0,
    /** Already identified as a screen capture by path, filename or MediaStore metadata. */
    val screenshotDetected: Boolean = false,
)

enum class JunkReason {
    BLURRY,
    UNDER_OR_OVER_EXPOSED,
    LOW_RESOLUTION,
    DUPLICATE_WORST,
    SCREENSHOT,
    TINY_FILE,
}

data class JunkVerdict(
    val mediaId: Long,
    val isJunk: Boolean,
    val reasons: Set<JunkReason>,
    /** 0..1, how much the signals agree. */
    val confidence: Float,
    val signals: QualitySignals,
)

/** Thresholds live in one place so a slice can retune them without hunting through detectors. */
data class JunkThresholds(
    val blurryBelowVariance: Float = 45f,
    val darkBelowMeanLuma: Float = 28f,
    val brightAboveMeanLuma: Float = 232f,
    val clipRatioAbove: Float = 0.30f,
    val lowResolutionUnderMP: Float = 1.2f,
    val tinyFileUnderBytes: Long = 60_000L,
    /**
     * A UI capture fills few of the 32 luma buckets [ImageQualityMetrics.uniqueLumaBuckets] can
     * return, so this has to stay well under that ceiling — otherwise every image counts as flat and
     * the blur and exposure reasons become unreachable.
     */
    val screenshotMaxUniqueBuckets: Int = 12,
    val duplicateHammingDistance: Int = 6,
)

data class TrashEntry(
    val id: Long,
    val name: String,
    val originalPath: String,
    val stagingPath: String?,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val strategy: TrashStrategy,
    val deletedAtMillis: Long,
    val expiresAtMillis: Long,
    val mediaStoreId: Long? = null,
) {
    val label: String get() = "$name  ${ByteFormat.human(sizeBytes)}"

    val isRecoverable: Boolean
        get() = strategy == TrashStrategy.APP_LOCAL_MOVE && stagingPath != null

    /** System-trashed media can come back as well, but only through MediaStore's own dialog. */
    val needsConfirmationToRestore: Boolean
        get() = strategy == TrashStrategy.SYSTEM_TRASH
}

/**
 * How a removal was carried out, which decides whether restore is possible at all.
 * SYSTEM_TRASH defers to MediaStore's own trashed flag; APP_LOCAL_MOVE stages bytes inside the
 * app's private dir; DIRECT_DELETE is the honest "gone" case for paths we may not move.
 */
enum class TrashStrategy { SYSTEM_TRASH, APP_LOCAL_MOVE, DIRECT_DELETE }
