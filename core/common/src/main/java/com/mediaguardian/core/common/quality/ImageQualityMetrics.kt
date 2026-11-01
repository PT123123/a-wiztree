package com.mediaguardian.core.common.quality

import com.mediaguardian.core.common.model.JunkReason
import com.mediaguardian.core.common.model.JunkThresholds
import com.mediaguardian.core.common.model.JunkVerdict
import com.mediaguardian.core.common.model.QualitySignals
import kotlin.math.max
import kotlin.math.min

/**
 * Cheap, OpenCV-free image metrics computed on a small grey buffer (typically 64x64 after an
 * inSampleSize decode). Everything here is pure so thresholds can be proven out in JVM tests.
 */
object ImageQualityMetrics {

    /**
     * Variance of a 4-neighbour Laplacian response. Sharp edges produce large positive/negative
     * swings, so a flat variance means a flat (blurred or featureless) image.
     */
    fun laplacianVariance(gray: IntArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3) return 0f
        var sum = 0.0
        var sumSquares = 0.0
        var count = 0L
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val idx = row + x
                val response = (4 * gray[idx] -
                    gray[idx - 1] - gray[idx + 1] -
                    gray[idx - width] - gray[idx + width]).toDouble()
                sum += response
                sumSquares += response * response
                count++
            }
        }
        if (count == 0L) return 0f
        val mean = sum / count
        return max(0.0, sumSquares / count - mean * mean).toFloat()
    }

    fun meanLuma(gray: IntArray): Float {
        if (gray.isEmpty()) return 0f
        var sum = 0L
        for (v in gray) sum += v
        return sum.toFloat() / gray.size.toFloat()
    }

    private fun clipRatio(gray: IntArray, predicate: (Int) -> Boolean): Float {
        if (gray.isEmpty()) return 0f
        var hits = 0
        for (v in gray) if (predicate(v)) hits++
        return hits.toFloat() / gray.size.toFloat()
    }

    /** Distinct luma buckets of 8 levels each, so the result is 0..32; a flat UI capture fills a few. */
    fun uniqueLumaBuckets(gray: IntArray): Int {
        var mask = 0
        for (v in gray) mask = mask or (1 shl (min(255, max(0, v)) / 8))
        return java.lang.Integer.bitCount(mask)
    }

    fun signals(
        gray: IntArray,
        width: Int,
        height: Int,
        megapixels: Float,
        screenshotDetected: Boolean,
    ): QualitySignals = QualitySignals(
        laplacianVariance = laplacianVariance(gray, width, height),
        meanLuma = meanLuma(gray),
        highlightClipRatio = clipRatio(gray) { it >= 246 },
        shadowClipRatio = clipRatio(gray) { it <= 8 },
        megapixels = megapixels,
        uniqueLumaBuckets = uniqueLumaBuckets(gray),
        screenshotDetected = screenshotDetected,
    )

    /**
     * Screen captures are exempt from the blur and exposure rules on purpose: a settings page is
     * legitimately low-variance, and flagging it blurry would double-report what
     * [JunkReason.SCREENSHOT] already covers.
     */
    fun classify(
        mediaId: Long,
        signals: QualitySignals,
        sizeBytes: Long,
        thresholds: JunkThresholds = JunkThresholds(),
    ): JunkVerdict {
        val reasons = LinkedHashSet<JunkReason>()
        val flatUi = signals.uniqueLumaBuckets <= thresholds.screenshotMaxUniqueBuckets

        if (signals.screenshotDetected || (flatUi && signals.laplacianVariance < thresholds.blurryBelowVariance)) {
            reasons += JunkReason.SCREENSHOT
        }

        if (!signals.screenshotDetected && !flatUi && signals.laplacianVariance < thresholds.blurryBelowVariance) {
            reasons += JunkReason.BLURRY
        }

        val clipped = signals.highlightClipRatio > thresholds.clipRatioAbove ||
            signals.shadowClipRatio > thresholds.clipRatioAbove
        if (!signals.screenshotDetected && !flatUi &&
            (clipped || signals.meanLuma < thresholds.darkBelowMeanLuma || signals.meanLuma > thresholds.brightAboveMeanLuma)
        ) {
            reasons += JunkReason.UNDER_OR_OVER_EXPOSED
        }

        if (signals.megapixels in 0.0001f..thresholds.lowResolutionUnderMP) {
            reasons += JunkReason.LOW_RESOLUTION
        }

        if (sizeBytes in 1 until thresholds.tinyFileUnderBytes) {
            reasons += JunkReason.TINY_FILE
        }

        // Two or more independent signals is a confident call; a lone one is a suggestion.
        val confidence = (reasons.size / 2.5f).coerceIn(0f, 1f)
        return JunkVerdict(
            mediaId = mediaId,
            isJunk = reasons.isNotEmpty(),
            reasons = reasons,
            confidence = confidence,
            signals = signals,
        )
    }
}
