package com.mediaguardian.core.common.classify

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoCategorizerTest {

    private fun decide(
        name: String = "",
        path: String? = null,
        widthPx: Int = 0,
        heightPx: Int = 0,
        cameraExif: Boolean = false,
        providerScreenshot: Boolean = false,
    ) = PhotoCategorizer.decide(
        PhotoEvidence(
            displayName = name,
            path = path,
            widthPx = widthPx,
            heightPx = heightPx,
            hasCameraExif = cameraExif,
            mediaStoreScreenshot = providerScreenshot,
        ),
    )

    @Test
    fun `a saved wechat image stays social even with camera exif`() {
        val decision = decide(
            name = "IMG_20240115_093122.jpg",
            path = "/storage/emulated/0/Android/data/com.tencent.mm/MicroMsg/WeiXin/IMG_20240115_093122.jpg",
            widthPx = 1080,
            heightPx = 1920,
            cameraExif = true,
        )

        assertEquals(PhotoCategory.SOCIAL_SAVED, decision.category)
        assertEquals(true, decision.reason.contains("WeiXin", ignoreCase = true))
    }

    @Test
    fun `a stitched capture is separated from an ordinary screenshot by aspect ratio`() {
        val long = decide(
            name = "Screenshot_20240115-093122.png",
            path = "/storage/emulated/0/Pictures/Screenshots/Screenshot_20240115-093122.png",
            widthPx = 1080,
            heightPx = 6480,
        )
        val plain = decide(
            name = "Screenshot_20240115-093122.png",
            path = "/storage/emulated/0/Pictures/Screenshots/Screenshot_20240115-093122.png",
            widthPx = 1080,
            heightPx = 2400,
        )

        assertEquals(PhotoCategory.LONG_SCREENSHOT, long.category)
        assertEquals(PhotoCategory.SCREENSHOT, plain.category)
    }

    @Test
    fun `the provider screenshot flag is enough without a recognisable name`() {
        val decision = decide(name = "mmexport1700000000000.jpg", providerScreenshot = true)

        assertEquals(PhotoCategory.SCREENSHOT, decision.category)
    }

    @Test
    fun `orientation cannot change the aspect verdict`() {
        assertEquals(
            PhotoCategorizer.aspectRatio(1080, 6480),
            PhotoCategorizer.aspectRatio(6480, 1080),
            0.001f,
        )
        assertEquals(0f, PhotoCategorizer.aspectRatio(0, 1080), 0.001f)
    }

    @Test
    fun `a gif is animated before any folder rule runs`() {
        val decision = decide(name = "reaction.gif", path = "/storage/emulated/0/Download/reaction.gif")

        assertEquals(PhotoCategory.ANIMATED, decision.category)
    }

    @Test
    fun `editing marks beat exif and an untagged file admits it`() {
        assertEquals(
            PhotoCategory.EDITED,
            decide(name = "IMG_0042_醒图.jpg", path = "/storage/emulated/0/DCIM/Camera/IMG_0042_醒图.jpg", cameraExif = true).category,
        )
        assertEquals(
            PhotoCategory.DOCUMENT_SCAN,
            decide(name = "scan_2024_01.pdf.jpg", path = "/storage/emulated/0/Documents/scan_2024_01.pdf.jpg").category,
        )
        assertEquals(
            PhotoCategory.CAMERA,
            decide(name = "IMG_0042.jpg", path = "/storage/emulated/0/DCIM/Camera/IMG_0042.jpg", cameraExif = true).category,
        )
        assertEquals(
            PhotoCategory.NO_SOURCE,
            decide(name = "IMG_0042.jpg", path = "/storage/emulated/0/DCIM/Camera/IMG_0042.jpg").category,
        )
    }

    @Test
    fun `every rule leaves a sentence naming the evidence`() {
        val decision = decide(name = "IMG_0042.jpg", path = "/storage/emulated/0/DCIM/Camera/IMG_0042.jpg", cameraExif = true)

        assertEquals("EXIF 有机型或曝光参数，是相机拍的", decision.reason)
    }
}
