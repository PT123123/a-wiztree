package com.mediaguardian.core.common.compress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `a frame-rate cap only ever lowers the rate`() {
        assertEquals(30, VideoBudget.effectiveFps(60, 30))
        assertEquals(24, VideoBudget.effectiveFps(24, 30))
        assertEquals(24, VideoBudget.effectiveFps(24, 24))
    }

    @Test
    fun `an uncapped source keeps its own rate and an unknown one falls back to the assumption`() {
        assertEquals(60, VideoBudget.effectiveFps(60, 0))
        assertEquals(VideoBudget.ASSUMED_FPS, VideoBudget.effectiveFps(0, 0))
        assertEquals(24, VideoBudget.effectiveFps(0, 24))
    }

    @Test
    fun `a timestamp lands on the frame of the target timeline it opens`() {
        assertEquals(0L, VideoBudget.frameIndexAt(0L, 30))
        assertEquals(30L, VideoBudget.frameIndexAt(1_000_000L, 30))
        assertEquals(0L, VideoBudget.frameIndexAt(33_333L, 30))
        assertEquals(1L, VideoBudget.frameIndexAt(33_334L, 30))
    }

    @Test
    fun `a 60 fps clip capped to 30 keeps exactly half of its frames`() {
        val gate = VideoFrameGate(sourceFps = 60, targetFps = 30)

        var accepted = 0
        for (frame in 0 until 60) {
            if (gate.accepts(frame * 1_000_000L / 60L)) accepted++
        }

        assertEquals(30, accepted)
        assertEquals(30, gate.dropped)
    }

    @Test
    fun `the frames that survive are retimed onto the target grid`() {
        val gate = VideoFrameGate(sourceFps = 60, targetFps = 30)

        val stamps = mutableListOf<Long>()
        for (frame in 0 until 60) {
            if (gate.accepts(frame * 1_000_000L / 60L)) stamps += gate.outputTimestampUs()
        }

        assertEquals(30, stamps.size)
        assertEquals(listOf(0L, 33_333L, 66_666L, 100_000L), stamps.take(4))
    }

    @Test
    fun `a rate that does not divide the target still ends up on the target rate`() {
        val gate = VideoFrameGate(sourceFps = 50, targetFps = 30)

        var accepted = 0
        for (frame in 0 until 50) {
            if (gate.accepts(frame * 1_000_000L / 50L)) accepted++
        }

        // Taking every second frame would leave 25 — the target rate is what has to come out.
        assertEquals(30, accepted)
        assertEquals(20, gate.dropped)
    }

    @Test
    fun `two frames inside one slice of the target timeline cannot both survive`() {
        val gate = VideoFrameGate(sourceFps = 60, targetFps = 30)

        assertTrue(gate.accepts(0L))
        assertFalse(gate.accepts(16_666L))
        assertFalse(gate.accepts(33_332L))
        assertTrue(gate.accepts(50_000L))
    }

    @Test
    fun `without a cap every frame survives and the timestamps are left alone`() {
        val gate = VideoFrameGate(sourceFps = 30, targetFps = 30)

        assertFalse(gate.retimes)
        for (frame in 0 until 30) {
            assertTrue(gate.accepts(frame * 33_333L))
        }
        assertEquals(0, gate.dropped)
    }

    @Test
    fun `the plan pays for the audio track the copy carries over untouched`() {
        val plan = VideoBudget.plan(source(), 1280, 0.06, 0, 128_000L)

        assertEquals(VideoFrameSize(1280, 720), VideoFrameSize(plan.widthPx, plan.heightPx))
        assertEquals(30, plan.fps)
        assertEquals(1_658_880L, plan.bitrateBps)
        // (1 658 880 + 128 000) bps × 60 s ÷ 8.
        assertEquals(13_401_600L, plan.estimatedBytes)
    }

    @Test
    fun `an audio track that cannot be read falls back to the rate the caller assumed`() {
        val source = source(videoBitrateBps = 6_000_000L, audioBitrateBps = 0L)

        val plan = VideoBudget.plan(source, 1280, 0.06, 0, 128_000L)

        assertEquals(13_401_600L, plan.estimatedBytes)
    }

    @Test
    fun `the pictures budget is the video track's own rate rather than the container's total`() {
        val source = source(videoBitrateBps = 500_000L, audioBitrateBps = 128_000L)

        val plan = VideoBudget.plan(source, 1920, 0.5, 0, 128_000L)

        assertEquals(500_000L, plan.bitrateBps)
    }

    @Test
    fun `a container that states no track rates splits its own total between pictures and sound`() {
        val source = source(videoBitrateBps = 0L, audioBitrateBps = 2_000_000L)

        assertEquals(6_000_000L, source.videoOnlyBitrateBps)
    }

    @Test
    fun `a frame-rate cap lowers the rate and with it the predicted size`() {
        val source = source(fps = 60)

        val full = VideoBudget.plan(source, 1280, 0.06, 0, 128_000L)
        val capped = VideoBudget.plan(source, 1280, 0.06, 30, 128_000L)

        assertEquals(60, full.fps)
        assertEquals(30, capped.fps)
        assertTrue("full=${full.estimatedBytes} capped=${capped.estimatedBytes}", capped.estimatedBytes < full.estimatedBytes)
    }

    @Test
    fun `the estimate never promises a copy bigger than the source`() {
        val source = source(durationMillis = 3_600_000L, sizeBytes = 1_000_000L)

        val plan = VideoBudget.plan(source, 1280, 0.06, 0, 128_000L)

        assertEquals(1_000_000L, plan.estimatedBytes)
    }

    private fun source(
        fps: Int = 30,
        videoBitrateBps: Long = 6_000_000L,
        audioBitrateBps: Long = 128_000L,
        durationMillis: Long = 60_000L,
        sizeBytes: Long = 200_000_000L,
    ) = VideoSource(
        widthPx = 1920,
        heightPx = 1080,
        fps = fps,
        containerBitrateBps = 8_000_000L,
        videoBitrateBps = videoBitrateBps,
        audioBitrateBps = audioBitrateBps,
        durationMillis = durationMillis,
        sizeBytes = sizeBytes,
    )

    private fun predicted(widthPx: Int, heightPx: Int, targetLongEdgePx: Int): Long {
        val size = VideoBudget.scaledDimensions(widthPx, heightPx, targetLongEdgePx)
        val bitrate = VideoBudget.targetBitrateBps(size, VideoBudget.ASSUMED_FPS, 0.06, 20_000_000L)
        return VideoBudget.outputBytesOf(bitrate, 64_000L, 30_000L)
    }
}
