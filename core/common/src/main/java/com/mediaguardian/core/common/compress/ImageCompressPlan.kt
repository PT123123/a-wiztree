package com.mediaguardian.core.common.compress

import kotlin.math.roundToInt

/** The size a re-encoded photo comes out at. */
data class ImageSize(val widthPx: Int, val heightPx: Int)

/** The formats a copy is written in, and the extension each one gets. */
enum class ImageOutputFormat(val mime: String, val suffix: String, val label: String) {
    JPEG("image/jpeg", ".jpg", "JPEG"),
    PNG("image/png", ".png", "PNG"),
}

/**
 * What a photo re-encode is going to do, decided before a single pixel is encoded.
 *
 * A photo's copy has two fates worth deciding up front: how big it will be, and which format it
 * will be written in. Both are rules rather than measurements, so they live here where they can be
 * tested without a device.
 */
object ImageCompressPlan {

    /**
     * The size the copy will have: the long edge capped, the aspect ratio kept.
     *
     * A photo already smaller than the cap is left alone rather than enlarged — enlarging costs
     * bytes and adds nothing.
     */
    fun targetSize(widthPx: Int, heightPx: Int, maxLongEdgePx: Int): ImageSize {
        if (widthPx <= 0 || heightPx <= 0) return ImageSize(0, 0)
        val longEdge = maxOf(widthPx, heightPx)
        val scale = minOf(1f, maxLongEdgePx.toFloat() / longEdge.toFloat())
        return ImageSize(
            widthPx = (widthPx * scale).roundToInt().coerceAtLeast(1),
            heightPx = (heightPx * scale).roundToInt().coerceAtLeast(1),
        )
    }

    /**
     * Which format the copy is written in.
     *
     * JPEG has no transparency channel, so a photo that still has transparent pixels would come
     * out with black holes where those pixels were — such a copy stays PNG. Everything else is
     * JPEG, because a PNG is lossless: re-encoding a photo into PNG never makes it smaller, so
     * keeping opaque PNGs as PNG would mean the copy is always thrown away.
     */
    fun outputFormat(hasTransparency: Boolean): ImageOutputFormat =
        if (hasTransparency) ImageOutputFormat.PNG else ImageOutputFormat.JPEG
}
