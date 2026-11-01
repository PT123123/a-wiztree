package com.mediaguardian.core.common.compress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoBudgetTest {

    @Test
    fun `scaling to a long edge keeps the aspect ratio and even sides`() {
        assertEquals(VideoFrameSize(1280, 720), VideoBudget.scaledDimensions(1920, 1080, 1280))
    }

    @Test
    fun `the long edge is the stored one so a portrait clip scales on its height`() {
        assertEquals(VideoFrameSize(720, 1280), VideoBudget.scaledDimensions(1080, 1920, 1280))
    }

    @Test
    fun `a clip already under the target is left alone rather than upscaled`() {
        assertEquals(VideoFrameSize(640, 360), VideoBudget.scaledDimensions(640, 360, 1280))
    }

    @Test
    fun `odd source sides still produce encoder-legal even targets`() {
        // Halving 2560 × 1441 is exact in binary, so the expected frame needs no tolerance.
        assertEquals(VideoFrameSize(1280, 720), VideoBudget.scaledDimensions(2560, 1441, 1280))
    }

    @Test
    fun `the pixel budget is what sets the rate when the source was generous`() {
        // 1280 × 720 × 30 fps × 0.06 bpp.
        assertEquals(
            1_658_880L,
            VideoBudget.targetBitrateBps(VideoFrameSize(1280, 720), 30, 0.06, 8_000_000L),
        )
    }

    @Test
    fun `a re-encode never asks for more than the source already used`() {
        val cheap = VideoBudget.targetBitrateBps(VideoFrameSize(1280, 720), 30, 0.10, 900_000L)

        assertEquals(900_000L, cheap)
    }

    @Test
    fun `the floor keeps a thin source from producing an unwatchable stream`() {
        val squeezed = VideoBudget.targetBitrateBps(VideoFrameSize(320, 240), 15, 0.02, 100_000L)

        assertEquals(VideoBudget.MIN_BITRATE_BPS, squeezed)
    }

    @Test
    fun `a smaller frame costs proportionally fewer bits at the same quality`() {
        val full = VideoBudget.targetBitrateBps(VideoFrameSize(1920, 1080), 30, 0.06, 0L)
        val half = VideoBudget.targetBitrateBps(VideoFrameSize(960, 540), 30, 0.06, 0L)

        assertEquals(4L, full / half)
    }

    @Test
    fun `output bytes are the rate times the duration plus the audio track`() {
        // (2 000 000 + 64 000) bps × 60 s ÷ 8.
        assertEquals(15_480_000L, VideoBudget.outputBytesOf(2_000_000L, 64_000L, 60_000L))
    }

    @Test
    fun `an unknown duration estimates nothing rather than a full-length file`() {
        assertEquals(0L, VideoBudget.outputBytesOf(2_000_000L, 64_000L, 0L))
    }

    @Test
    fun `dropping the target long edge strictly lowers the predicted size`() {
        val before = predicted(1920, 1080, 1920)
        val after = predicted(1920, 1080, 1280)

        assertTrue("before=$before after=$after", after < before)
    }

    private fun predicted(widthPx: Int, heightPx: Int, targetLongEdgePx: Int): Long {
        val size = VideoBudget.scaledDimensions(widthPx, heightPx, targetLongEdgePx)
        val bitrate = VideoBudget.targetBitrateBps(size, VideoBudget.ASSUMED_FPS, 0.06, 20_000_000L)
        return VideoBudget.outputBytesOf(bitrate, 64_000L, 30_000L)
    }
}
