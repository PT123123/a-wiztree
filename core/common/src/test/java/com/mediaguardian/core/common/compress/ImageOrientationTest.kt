package com.mediaguardian.core.common.compress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageOrientationTest {

    @Test
    fun `a photo that needs no turning is left alone`() {
        assertEquals(0, ImageOrientation.rotationDegrees(1))
        assertFalse(ImageOrientation.isMirrored(1))
    }

    @Test
    fun `the four rotations are read off the tag`() {
        assertEquals(180, ImageOrientation.rotationDegrees(3))
        assertEquals(90, ImageOrientation.rotationDegrees(6))
        assertEquals(270, ImageOrientation.rotationDegrees(8))
    }

    @Test
    fun `the orientations that also mirror are the four that flip`() {
        assertTrue(ImageOrientation.isMirrored(2))
        assertTrue(ImageOrientation.isMirrored(4))
        assertTrue(ImageOrientation.isMirrored(5))
        assertTrue(ImageOrientation.isMirrored(7))
        assertFalse(ImageOrientation.isMirrored(3))
        assertFalse(ImageOrientation.isMirrored(6))
        assertFalse(ImageOrientation.isMirrored(8))
    }

    @Test
    fun `a tag nobody wrote leaves the picture as it is`() {
        assertEquals(0, ImageOrientation.rotationDegrees(0))
        assertEquals(0, ImageOrientation.rotationDegrees(99))
        assertFalse(ImageOrientation.isMirrored(0))
    }
}
