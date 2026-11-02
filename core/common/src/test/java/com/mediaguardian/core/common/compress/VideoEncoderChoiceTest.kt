package com.mediaguardian.core.common.compress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoEncoderChoiceTest {

    @Test
    fun `a hardware encoder that fits wins`() {
        val chosen = VideoEncoderChoice.pick(
            listOf(
                EncoderCandidate("c2.android.avc.encoder", hardware = false, fits = true),
                EncoderCandidate("OMX.qcom.video.encoder.avc", hardware = true, fits = true),
            ),
        )

        assertEquals("OMX.qcom.video.encoder.avc", chosen?.name)
    }

    @Test
    fun `a hardware encoder that cannot do the target is passed over`() {
        val chosen = VideoEncoderChoice.pick(
            listOf(
                EncoderCandidate("OMX.qcom.video.encoder.avc", hardware = true, fits = false),
                EncoderCandidate("c2.android.avc.encoder", hardware = false, fits = true),
            ),
        )

        assertEquals("c2.android.avc.encoder", chosen?.name)
    }

    @Test
    fun `when nobody claims to fit the first one is still tried`() {
        val chosen = VideoEncoderChoice.pick(
            listOf(
                EncoderCandidate("OMX.qcom.video.encoder.avc", hardware = true, fits = false),
                EncoderCandidate("c2.android.avc.encoder", hardware = false, fits = false),
            ),
        )

        assertEquals("OMX.qcom.video.encoder.avc", chosen?.name)
    }

    @Test
    fun `a device with no encoder at all offers nothing`() {
        assertNull(VideoEncoderChoice.pick(emptyList()))
    }
}
