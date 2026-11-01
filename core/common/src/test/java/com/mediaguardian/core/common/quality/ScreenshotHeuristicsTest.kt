package com.mediaguardian.core.common.quality

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotHeuristicsTest {

    private val panelWidth = 1080
    private val panelHeight = 2400
    private val panelAspect = panelHeight.toFloat() / panelWidth.toFloat()

    @Test
    fun `the screenshots folder is decisive and the camera folder is not`() {
        assertTrue(ScreenshotHeuristics.fromPath("/storage/emulated/0/Pictures/Screenshots/IMG_0001.png"))
        assertTrue(ScreenshotHeuristics.fromPath("/storage/emulated/0/DCIM/Screenshots/Screenshot_1.png"))
        assertTrue(ScreenshotHeuristics.fromPath("/storage/emulated/0/Download/unknown-12345.png"))
        assertFalse(ScreenshotHeuristics.fromPath("/storage/emulated/0/DCIM/Camera/IMG_0001.jpg"))
        assertFalse(ScreenshotHeuristics.fromPath(null))
        assertFalse(ScreenshotHeuristics.fromPath("  "))
    }

    @Test
    fun `capture tool names match but a description does not`() {
        assertTrue(ScreenshotHeuristics.fromName("Screenshot_20240115-093122.png"))
        assertTrue(ScreenshotHeuristics.fromName("screenshot20240115-093122.png"))
        assertTrue(ScreenshotHeuristics.fromName("screen-2024-01-15.png"))
        assertTrue(ScreenshotHeuristics.fromName("Screenshot(1).png"))
        assertFalse(ScreenshotHeuristics.fromName("IMG_20240115_093122.jpg"))
        assertFalse(ScreenshotHeuristics.fromName("My screenshot of the docs.png"))
    }

    @Test
    fun `panel size counts in both orientations`() {
        assertTrue(ScreenshotHeuristics.matchesScreenSize(1080, 2400, panelWidth, panelHeight))
        assertTrue(ScreenshotHeuristics.matchesScreenSize(2400, 1080, panelWidth, panelHeight))
        assertFalse(ScreenshotHeuristics.matchesScreenSize(1080, 1920, panelWidth, panelHeight))
        assertFalse(ScreenshotHeuristics.matchesScreenSize(0, 2400, panelWidth, panelHeight))
    }

    @Test
    fun `device aspect ratio only counts without camera exif`() {
        assertTrue(ScreenshotHeuristics.aspectMatchesDevice(1080, 2400, panelAspect, hasCameraExif = false))
        assertTrue(ScreenshotHeuristics.aspectMatchesDevice(2400, 1080, panelAspect, hasCameraExif = false))
        assertTrue(ScreenshotHeuristics.aspectMatchesDevice(1080, 2400, 1f / panelAspect, hasCameraExif = false))
        assertFalse(ScreenshotHeuristics.aspectMatchesDevice(1080, 2400, panelAspect, hasCameraExif = true))
        assertFalse(ScreenshotHeuristics.aspectMatchesDevice(4000, 3000, panelAspect, hasCameraExif = false))
    }

    @Test
    fun `a full panel capture in its own folder collects every vote`() {
        val score = ScreenshotHeuristics.score(
            path = "/storage/emulated/0/Pictures/Screenshots/Screenshot_20240115-093122.png",
            name = "Screenshot_20240115-093122.png",
            width = 1080,
            height = 2400,
            screenWidthPx = panelWidth,
            screenHeightPx = panelHeight,
            hasCameraExif = false,
            deviceAspectRatio = panelAspect,
        )
        assertEquals(1f, score, 0.0001f)
    }

    @Test
    fun `a renamed capture still scores on size alone but not as a photo`() {
        val renamed = ScreenshotHeuristics.score(
            path = "/storage/emulated/0/DCIM/Camera/holiday.png",
            name = "holiday.png",
            width = 1080,
            height = 2400,
            screenWidthPx = panelWidth,
            screenHeightPx = panelHeight,
            hasCameraExif = false,
            deviceAspectRatio = panelAspect,
        )
        assertEquals((3 + 1) / 9f, renamed, 0.0001f)

        val photo = ScreenshotHeuristics.score(
            path = "/storage/emulated/0/DCIM/Camera/IMG_20240115_093122.jpg",
            name = null,
            width = 4000,
            height = 3000,
            screenWidthPx = panelWidth,
            screenHeightPx = panelHeight,
            hasCameraExif = true,
            deviceAspectRatio = panelAspect,
        )
        assertEquals(0f, photo, 0.0001f)
    }

    @Test
    fun `a missing name falls back to the path leaf`() {
        val score = ScreenshotHeuristics.score(
            path = "/storage/emulated/0/Pictures/Screenshots/Screenshot_20240115-093122.png",
            name = null,
            width = 1080,
            height = 1920,
            screenWidthPx = panelWidth,
            screenHeightPx = panelHeight,
            hasCameraExif = false,
            deviceAspectRatio = 0f,
        )
        // folder (3) + name from the path (2); the mismatched resolution adds nothing.
        assertEquals(5 / 9f, score, 0.0001f)
    }
}
