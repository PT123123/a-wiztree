package com.mediaguardian.core.storage.media

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Place naming is bound rather than called directly so location clustering can run on a device whose
 * platform geocoder is absent — the resolver returns null there, and the group label falls back to
 * coordinates instead of failing.
 */
@Module
@InstallIn(SingletonComponent::class)
interface PlaceNameModule {
    @Binds
    fun bindPlaceNameResolver(implementation: GeocoderPlaceNameResolver): PlaceNameResolver
}
