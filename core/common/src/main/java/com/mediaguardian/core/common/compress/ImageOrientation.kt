package com.mediaguardian.core.common.compress

/**
 * The EXIF orientation tag, turned into the two things an encoder needs: how far to turn the
 * picture, and whether to mirror it as well.
 *
 * The tag matters because the re-encode writes the picture itself and no EXIF of its own. A photo
 * taken sideways is stored lying down with a tag saying "rotate me 90°"; a copy that ignores the
 * tag comes out lying down with nothing left to say so.
 */
object ImageOrientation {

    /** How far the picture has to be turned, in degrees clockwise. */
    fun rotationDegrees(orientation: Int): Int = when (orientation) {
        3, 4 -> 180
        5, 6 -> 90
        7, 8 -> 270
        else -> 0
    }

    /** Whether the picture is also mirrored, which is what orientations 2, 4, 5 and 7 mean. */
    fun isMirrored(orientation: Int): Boolean =
        orientation == 2 || orientation == 4 || orientation == 5 || orientation == 7
}
