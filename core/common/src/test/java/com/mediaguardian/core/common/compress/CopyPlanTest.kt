package com.mediaguardian.core.common.compress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyPlanTest {

    @Test
    fun `the copy carries a marker so the gallery can tell it from the source`() {
        assertEquals("clip.mg.mp4", CopyPlan.outputName("clip.mp4", ".mp4") { false })
        assertEquals("photo.mg.jpg", CopyPlan.outputName("photo.jpg", ".jpg") { false })
    }

    @Test
    fun `a source without an extension still gets the marker`() {
        assertEquals("clip.mg.mp4", CopyPlan.outputName("clip", ".mp4") { false })
    }

    @Test
    fun `a name that is already taken is numbered rather than overwritten`() {
        val taken = setOf("clip.mg.mp4", "clip.mg(2).mp4")

        val name = CopyPlan.outputName("clip.mp4", ".mp4") { it in taken }

        assertEquals("clip.mg(3).mp4", name)
    }

    @Test
    fun `the numbered copy keeps the source's own stem`() {
        val taken = setOf("holiday clip.mg.jpg")

        val name = CopyPlan.outputName("holiday clip.jpg", ".jpg") { it in taken }

        assertEquals("holiday clip.mg(2).jpg", name)
    }

    @Test
    fun `a photo kept as a PNG is numbered on the PNG name, not the JPEG one`() {
        val taken = setOf("photo.mg.png")

        val name = CopyPlan.outputName("photo.png", ".png") { it in taken }

        assertEquals("photo.mg(2).png", name)
    }

    @Test
    fun `space that cannot be measured is not a reason to refuse`() {
        assertNull(CopyPlan.blocker(100L * 1024 * 1024, 0L, "压缩"))
    }

    @Test
    fun `space that fits the worst case lets the run start`() {
        assertNull(CopyPlan.blocker(100L * 1024 * 1024, 100L * 1024 * 1024, "压缩"))
    }

    @Test
    fun `a directory too small for a copy is refused with both sizes spelled out`() {
        val reason = CopyPlan.blocker(100L * 1024 * 1024, 10L * 1024 * 1024, "压缩")

        assertTrue("reason=$reason", reason != null)
        assertTrue("reason=$reason", reason!!.contains("10 MB"))
        assertTrue("reason=$reason", reason.contains("100 MB"))
        assertTrue("reason=$reason", reason.contains("先清理再压缩"))
    }

    @Test
    fun `the refusal says what the user was about to do`() {
        val reason = CopyPlan.blocker(100L * 1024 * 1024, 10L * 1024 * 1024, "转码")

        assertTrue("reason=$reason", reason!!.contains("先清理再转码"))
    }
}
