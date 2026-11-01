package com.mediaguardian.core.storage.compress

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * [VideoTranscoder] is an interface only so the deferred pipeline has a seam to swap into; this is
 * the one place that names the implementation.
 */
@Module
@InstallIn(SingletonComponent::class)
interface VideoTranscoderModule {
    @Binds
    fun bindVideoTranscoder(implementation: MediaCodecVideoTranscoder): VideoTranscoder
}
