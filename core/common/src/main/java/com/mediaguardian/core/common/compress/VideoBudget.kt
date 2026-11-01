package com.mediaguardian.core.common.compress

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The frame size an encoder is configured for; H.264 refuses odd dimensions. */
data class VideoFrameSize(val widthPx: Int, val heightPx: Int)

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

    private const val MAX_BITRATE_BPS = 2_147_483_647L

    private fun even(pixels: Float): Int = (pixels.roundToInt() / 2) * 2
}
