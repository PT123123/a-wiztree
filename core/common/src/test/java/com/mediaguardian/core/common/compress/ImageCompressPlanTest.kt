package com.mediaguardian.core.common.compress

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageCompressPlanTest {

    @Test
    fun `the long edge is capped and the aspect ratio kept`() {
        assertEquals(ImageSize(2560, 1920), ImageCompressPlan.targetSize(4000, 3000, 2560))
    }

    @Test
    fun `a portrait photo is capped on its height`() {
        assertEquals(ImageSize(1920, 2560), ImageCompressPlan.targetSize(3000, 4000, 2560))
    }

    @Test
    fun `a photo already under the cap is left alone rather than enlarged`() {
        assertEquals(ImageSize(1200, 900), ImageCompressPlan.targetSize(1200, 900, 2560))
    }

    @Test
    fun `a size that cannot be read is reported as zero rather than guessed`() {
        assertEquals(ImageSize(0, 0), ImageCompressPlan.targetSize(0, 0, 2560))
    }

    @Test
    fun `a photo with transparent pixels stays a PNG`() {
        assertEquals(ImageOutputFormat.PNG, ImageCompressPlan.outputFormat(hasTransparency = true))
        assertEquals(".png", ImageCompressPlan.outputFormat(hasTransparency = true).suffix)
    }

    @Test
    fun `an opaque photo becomes a JPEG because PNG is lossless`() {
        assertEquals(ImageOutputFormat.JPEG, ImageCompressPlan.outputFormat(hasTransparency = false))
        assertEquals(".jpg", ImageCompressPlan.outputFormat(hasTransparency = false).suffix)
    }
}
