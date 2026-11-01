package com.mediaguardian.core.common.quality

import com.mediaguardian.core.common.model.JunkReason
import com.mediaguardian.core.common.model.JunkThresholds
import com.mediaguardian.core.common.model.QualitySignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageQualityMetricsTest {

    private fun grid(size: Int = 64, at: (x: Int, y: Int) -> Int) =
        IntArray(size * size) { index -> at(index % size, index / size) }

    @Test
    fun `a flat patch has no laplacian energy`() {
        assertEquals(0f, ImageQualityMetrics.laplacianVariance(grid { _, _ -> 128 }, 64, 64), 0.0001f)
    }

    @Test
    fun `hard edges read as far sharper than a smooth ramp`() {
        val checkerboard = ImageQualityMetrics.laplacianVariance(
            grid { x, y -> if ((x + y) % 2 == 0) 0 else 255 },
            64,
            64,
        )
        val ramp = ImageQualityMetrics.laplacianVariance(grid { _, y -> y * 4 }, 64, 64)

        assertTrue("checkerboard variance was $checkerboard", checkerboard > 100_000f)
        assertEquals(0f, ramp, 0.0001f)
    }

    @Test
    fun `a patch too small to have neighbours is unreadable, not perfectly sharp`() {
        assertEquals(0f, ImageQualityMetrics.laplacianVariance(IntArray(4) { 200 }, 2, 2), 0.0001f)
        assertEquals(0f, ImageQualityMetrics.meanLuma(IntArray(0)), 0.0001f)
        assertEquals(200f, ImageQualityMetrics.meanLuma(IntArray(9) { 200 }), 0.0001f)
    }

    @Test
    fun `luma buckets are eight levels wide and clamp out of range samples`() {
        assertEquals(1, ImageQualityMetrics.uniqueLumaBuckets(IntArray(16) { 128 }))
        assertEquals(4, ImageQualityMetrics.uniqueLumaBuckets(intArrayOf(0, 32, 64, 96)))
        assertEquals(32, ImageQualityMetrics.uniqueLumaBuckets((0 until 256).toList().toIntArray()))
        assertEquals(2, ImageQualityMetrics.uniqueLumaBuckets(intArrayOf(-40, 900)))
    }

    @Test
    fun `signals derive clipping ratios from the same patch`() {
        val halfBlown = grid { x, _ -> if (x < 32) 255 else 128 }
        val signals = ImageQualityMetrics.signals(halfBlown, 64, 64, megapixels = 12f, screenshotDetected = false)

        assertEquals(0.5f, signals.highlightClipRatio, 0.0001f)
        assertEquals(0f, signals.shadowClipRatio, 0.0001f)
        assertEquals(191.5f, signals.meanLuma, 0.5f)
        assertEquals(12f, signals.megapixels, 0.0001f)
    }

    @Test
    fun `a smooth full-range ramp is blurred but never mistaken for a ui capture`() {
        val gray = grid { _, y -> y * 4 }
        val signals = ImageQualityMetrics.signals(gray, 64, 64, megapixels = 12f, screenshotDetected = false)

        assertEquals(32, signals.uniqueLumaBuckets)
        val verdict = ImageQualityMetrics.classify(7L, signals, sizeBytes = 3_000_000L)

        assertEquals(setOf(JunkReason.BLURRY), verdict.reasons)
        assertTrue(verdict.isJunk)
        assertEquals(7L, verdict.mediaId)
    }

    @Test
    fun `low variance only counts as blur when the histogram is not flat`() {
        val photo = QualitySignals(
            laplacianVariance = 10f,
            meanLuma = 128f,
            uniqueLumaBuckets = 20,
            megapixels = 12f,
        )

        val verdict = ImageQualityMetrics.classify(1L, photo, sizeBytes = 2_000_000L)
        assertEquals(setOf(JunkReason.BLURRY), verdict.reasons)

        // Control for the ceiling in JunkThresholds: a threshold of 40 buckets would swallow every
        // image, because uniqueLumaBuckets tops out at 32, and blur would only ever report SCREENSHOT.
        val brokenThresholds = ImageQualityMetrics.classify(
            1L,
            photo,
            sizeBytes = 2_000_000L,
            thresholds = JunkThresholds(screenshotMaxUniqueBuckets = 40),
        )
        assertEquals(setOf(JunkReason.SCREENSHOT), brokenThresholds.reasons)
        assertFalse(brokenThresholds.reasons.contains(JunkReason.BLURRY))
    }

    @Test
    fun `a screen capture is reported once, without duplicate blur and exposure reasons`() {
        val settingsPage = QualitySignals(
            laplacianVariance = 5f,
            meanLuma = 250f,
            highlightClipRatio = 0.9f,
            uniqueLumaBuckets = 3,
            megapixels = 2.3f,
            screenshotDetected = true,
        )
        val verdict = ImageQualityMetrics.classify(2L, settingsPage, sizeBytes = 400_000L)

        assertEquals(setOf(JunkReason.SCREENSHOT), verdict.reasons)
    }

    @Test
    fun `exposure fires on clipping and on a mean that has nowhere near mid grey`() {
        val blown = QualitySignals(
            laplacianVariance = 300f,
            meanLuma = 200f,
            highlightClipRatio = 0.5f,
            uniqueLumaBuckets = 30,
            megapixels = 12f,
        )
        assertEquals(
            setOf(JunkReason.UNDER_OR_OVER_EXPOSED),
            ImageQualityMetrics.classify(3L, blown, sizeBytes = 4_000_000L).reasons,
        )

        val nightShot = QualitySignals(
            laplacianVariance = 300f,
            meanLuma = 10f,
            uniqueLumaBuckets = 30,
            megapixels = 12f,
        )
        assertEquals(
            setOf(JunkReason.UNDER_OR_OVER_EXPOSED),
            ImageQualityMetrics.classify(4L, nightShot, sizeBytes = 4_000_000L).reasons,
        )
    }

    @Test
    fun `unknown metadata is not treated as evidence`() {
        val healthy = QualitySignals(
            laplacianVariance = 500f,
            meanLuma = 128f,
            uniqueLumaBuckets = 30,
            megapixels = 0f,
        )
        val unknownSize = ImageQualityMetrics.classify(5L, healthy, sizeBytes = 0L)
        assertFalse(unknownSize.isJunk)
        assertEquals(0f, unknownSize.confidence, 0.0001f)

        val thumbnail = ImageQualityMetrics.classify(
            6L,
            healthy.copy(megapixels = 0.3f),
            sizeBytes = 1_000L,
        )
        assertEquals(setOf(JunkReason.LOW_RESOLUTION, JunkReason.TINY_FILE), thumbnail.reasons)
        assertEquals(0.8f, thumbnail.confidence, 0.0001f)
    }

    @Test
    fun `retuning thresholds is enough to change the call`() {
        val snapshot = QualitySignals(
            laplacianVariance = 60f,
            meanLuma = 128f,
            uniqueLumaBuckets = 30,
            megapixels = 0.9f,
        )
        val relaxed = ImageQualityMetrics.classify(
            8L,
            snapshot,
            sizeBytes = 5_000_000L,
            thresholds = JunkThresholds(blurryBelowVariance = 45f, lowResolutionUnderMP = 0.5f),
        )
        assertFalse(relaxed.isJunk)

        val strict = ImageQualityMetrics.classify(
            8L,
            snapshot,
            sizeBytes = 5_000_000L,
            thresholds = JunkThresholds(blurryBelowVariance = 80f, lowResolutionUnderMP = 12f),
        )
        assertEquals(setOf(JunkReason.BLURRY, JunkReason.LOW_RESOLUTION), strict.reasons)
    }
}
