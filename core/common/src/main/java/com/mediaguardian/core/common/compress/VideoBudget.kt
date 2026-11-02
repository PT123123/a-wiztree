package com.mediaguardian.core.common.compress

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The frame size an encoder is configured for; H.264 refuses odd dimensions. */
data class VideoFrameSize(val widthPx: Int, val heightPx: Int)

/**
 * What the source is, in the numbers a target is computed from.
 *
 * The bitrates are kept apart on purpose: the container's total covers pictures and sound together,
 * while the copy's video part may only spend what the pictures were spending.
 */
data class VideoSource(
    val widthPx: Int,
    val heightPx: Int,
    val fps: Int,
    /** The container's total rate. */
    val containerBitrateBps: Long,
    /** The video track's own rate, when the container states it. */
    val videoBitrateBps: Long,
    /** The audio track's rate; the copy carries the sound over untouched, so this is what it costs. */
    val audioBitrateBps: Long,
    val durationMillis: Long,
    val sizeBytes: Long,
) {
    /**
     * The pictures' share of the source. A re-encode is capped by the video bytes rather than by the
     * container's total, which would let the sound's budget be spent on pictures.
     */
    val videoOnlyBitrateBps: Long
        get() = when {
            videoBitrateBps > 0L -> videoBitrateBps
            audioBitrateBps > 0L -> (containerBitrateBps - audioBitrateBps).coerceAtLeast(0L)
            else -> containerBitrateBps
        }
}

/** The copy a transcode would produce, sized before anything runs. */
data class VideoPlan(
    val widthPx: Int,
    val heightPx: Int,
    val fps: Int,
    val bitrateBps: Long,
    val estimatedBytes: Long,
)

/**
 * The two numbers that decide how small a re-encode comes out.
 *
 * They live here, rather than inside the MediaCodec classes, because both the estimate shown before
 * a batch and the encoder configured during it must read from one formula — otherwise the "预计可省"
 * figure describes a file that the pipeline would never have produced.
 */
object VideoBudget {

    /** Below this an H.264 stream stops looking like video, whatever the maths asks for. */
    const val MIN_BITRATE_BPS = 400_000L

    /** METADATA_KEY_VIDEO_FRAME_RATE is unreliable across vendors, so estimates assume 30. */
    const val ASSUMED_FPS = 30

    /**
     * Scales to fit [targetLongEdgePx] along the longer axis.
     *
     * The long edge is what the caller thinks in, and it is the *stored* long edge: a rotation flag
     * changes how the frame is displayed, never which axis is longer in the file.
     */
    fun scaledDimensions(widthPx: Int, heightPx: Int, targetLongEdgePx: Int): VideoFrameSize {
        val longEdge = maxOf(widthPx, heightPx)
        if (longEdge <= 0) return VideoFrameSize(0, 0)
        val scale = minOf(1f, targetLongEdgePx.toFloat() / longEdge.toFloat())
        return VideoFrameSize(even(widthPx * scale), even(heightPx * scale))
    }

    /**
     * Bits per pixel per frame is the only budget that means the same thing at two sizes, and a
     * re-encode is not allowed to ask for more than the source was already using.
     */
    fun targetBitrateBps(
        size: VideoFrameSize,
        fps: Int,
        bitsPerPixel: Double,
        sourceBitrateBps: Long,
    ): Long {
        val byPixels = (size.widthPx.toLong() * size.heightPx.toLong() * fps * bitsPerPixel).roundToLong()
        val budget = if (sourceBitrateBps > 0L) minOf(byPixels, sourceBitrateBps) else byPixels
        return budget.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
    }

    /** A constant-bitrate stream is a rate times a duration; the audio track rides alongside it. */
    fun outputBytesOf(videoBitrateBps: Long, audioBitrateBps: Long, durationMillis: Long): Long {
        val seconds = durationMillis.toFloat() / 1000f
        val bits = (videoBitrateBps + audioBitrateBps) * seconds
        return (bits / 8f).toLong().coerceAtLeast(0L)
    }

    /**
     * The copy a request would produce.
     *
     * The sound is copied rather than re-encoded, so the estimate has to pay for the track that is
     * already there: assuming a smaller audio rate would promise bytes the copy will never have.
     */
    fun plan(
        source: VideoSource,
        targetLongEdgePx: Int,
        bitsPerPixel: Double,
        maxFps: Int,
        fallbackAudioBitrateBps: Long,
    ): VideoPlan {
        val size = scaledDimensions(source.widthPx, source.heightPx, targetLongEdgePx)
        val fps = effectiveFps(source.fps, maxFps)
        val bitrate = targetBitrateBps(size, fps, bitsPerPixel, source.videoOnlyBitrateBps)
        val audio = if (source.audioBitrateBps > 0L) source.audioBitrateBps else fallbackAudioBitrateBps
        val bytes = outputBytesOf(bitrate, audio, source.durationMillis)
        // A copy bigger than the source is never kept, so promising that size would be a lie.
        return VideoPlan(size.widthPx, size.heightPx, fps, bitrate, bytes.coerceAtMost(source.sizeBytes))
    }

    /**
     * The rate the encoder should run at: the source's own, or the cap the user picked.
     *
     * A cap can only lower the rate, never invent one — a 24 fps source asked for 30 fps stays 24,
     * because raising it would mean duplicating frames the source never had.
     */
    fun effectiveFps(sourceFps: Int, maxFps: Int): Int {
        if (maxFps <= 0) return if (sourceFps > 0) sourceFps else ASSUMED_FPS
        if (sourceFps <= 0) return maxFps
        return minOf(sourceFps, maxFps)
    }

    /** Which frame of the output timeline a timestamp lands on; whole frames are what a rate is made of. */
    fun frameIndexAt(presentationTimeUs: Long, fps: Int): Long =
        if (fps <= 0) 0L else presentationTimeUs * fps / 1_000_000L

    private const val MAX_BITRATE_BPS = 2_147_483_647L

    private fun even(pixels: Float): Int = (pixels.roundToInt() / 2) * 2
}

/**
 * Drops frames to honour a frame-rate cap.
 *
 * A frame belongs to the output when it opens a new slice of the target timeline, which keeps the
 * choice independent of the order the decoder hands frames over. The frames that survive are then
 * retimed onto that timeline: a 60 fps clip capped to 30 comes out evenly spaced at 30 fps instead of
 * in irregular jumps, and the sound keeps its own timestamps so the two stay lined up.
 */
class VideoFrameGate(private val sourceFps: Int, private val targetFps: Int) {

    private var lastIndex = Long.MIN_VALUE
    private var kept = 0

    /** True when a cap is in force and the output timeline has to be rebuilt. */
    val retimes: Boolean get() = targetFps > 0 && sourceFps > targetFps

    /** How many frames were left out to honour the cap. */
    var dropped: Int = 0
        private set

    /** True when this frame belongs in the output. */
    fun accepts(presentationTimeUs: Long): Boolean {
        if (!retimes) return true
        val index = VideoBudget.frameIndexAt(presentationTimeUs, targetFps)
        if (index == lastIndex) {
            dropped++
            return false
        }
        lastIndex = index
        return true
    }

    /** The timestamp the next kept frame gets on the output timeline. */
    fun outputTimestampUs(): Long {
        val stamp = kept * 1_000_000L / targetFps
        kept++
        return stamp
    }
}
