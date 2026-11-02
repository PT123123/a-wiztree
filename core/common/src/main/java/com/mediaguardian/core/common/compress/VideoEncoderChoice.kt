package com.mediaguardian.core.common.compress

/** One encoder that could take the job, as far as the chooser is concerned. */
data class EncoderCandidate(
    val name: String,
    /** Hardware encoders finish a clip in seconds where a software one takes minutes. */
    val hardware: Boolean,
    /** False when the encoder cannot do the target size or rate at all. */
    val fits: Boolean,
)

/**
 * Picks the encoder to use out of the ones the device offers.
 *
 * Hardware first, because a software encoder on a 4K clip is the difference between a minute and a
 * coffee break — but only among the encoders that can actually produce the target size and bitrate.
 * When none of them reports that it can, the first one is still tried: vendors under-report their
 * limits more often than they over-report them, and refusing outright would leave the clip
 * untranscodable on a device that could have done it.
 */
object VideoEncoderChoice {

    fun pick(candidates: List<EncoderCandidate>): EncoderCandidate? =
        candidates.filter { it.fits }.firstOrNull { it.hardware }
            ?: candidates.firstOrNull { it.fits }
            ?: candidates.firstOrNull()
}
