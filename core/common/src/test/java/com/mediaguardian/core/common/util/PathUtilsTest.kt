package com.mediaguardian.core.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PathUtilsTest {

    @Test
    fun `name tolerates a trailing slash`() {
        assertEquals("video.mp4", PathUtils.name("/storage/emulated/0/DCIM/video.mp4"))
        assertEquals("DCIM", PathUtils.name("/storage/emulated/0/DCIM/"))
        assertEquals("loose.jpg", PathUtils.name("loose.jpg"))
        assertEquals("", PathUtils.name("/"))
    }

    @Test
    fun `parent stops at the volume root so the walk can climb to a fixed point`() {
        assertEquals("/storage/emulated/0/DCIM", PathUtils.parent("/storage/emulated/0/DCIM/video.mp4"))
        assertEquals("/storage/emulated/0", PathUtils.parent("/storage/emulated/0/DCIM/"))
        assertNull(PathUtils.parent("/storage"))
        assertNull(PathUtils.parent("bare-name"))
        assertEquals("relative", PathUtils.parent("relative/nested"))
    }

    @Test
    fun `extension is lowercased and only the last dot counts`() {
        assertEquals("jpg", PathUtils.extension("/a/b/IMG_0001.JPG"))
        assertEquals("gz", PathUtils.extension("/a/b/backup.tar.gz"))
        assertEquals("", PathUtils.extension("/a/b/no-extension"))
        assertEquals("", PathUtils.extension("/a/b/trailing-dot."))
    }

    @Test
    fun `child never produces a double slash`() {
        assertEquals("/a/b", PathUtils.child("/a", "b"))
        assertEquals("/a/b", PathUtils.child("/a/", "b"))
    }

    @Test
    fun `isUnder needs a directory boundary, not just a prefix`() {
        assertTrue(PathUtils.isUnder("/storage/emulated/0", "/storage/emulated/0/DCIM/a.jpg"))
        assertTrue(PathUtils.isUnder("/storage/emulated/0", "/storage/emulated/0"))
        assertTrue(PathUtils.isUnder("/storage/emulated/0/", "/storage/emulated/0"))
        assertFalse(PathUtils.isUnder("/storage/emulated/0", "/storage/emulated/00/a.jpg"))
        assertFalse(PathUtils.isUnder("/storage/emulated/0", "/storage/emulated/1/a.jpg"))
    }
}
