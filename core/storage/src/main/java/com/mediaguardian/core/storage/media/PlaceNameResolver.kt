package com.mediaguardian.core.storage.media

import android.content.Context
import android.location.Address
import android.location.Geocoder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.floor

/**
 * Coordinates to a name the user recognises.
 *
 * This cannot be promised: the platform geocoder is a provider, and on a device without one (a ROM
 * with no Google location services is the common case here) it either returns nothing or throws.
 * Every caller must therefore treat a null result as normal and keep showing the raw coordinates —
 * which is also why [PlaceNameResolver] is an interface the repository takes rather than a call
 * buried inside the clustering.
 *
 * [nameOf] blocks. It is called from the clustering pass, which already runs off the main thread, and
 * the platform's own API is synchronous.
 */
interface PlaceNameResolver {
    fun nameOf(latitude: Double, longitude: Double): String?

    /** A device that can never answer, so the UI can stop offering names instead of failing per group. */
    val isAvailable: Boolean
}

@Singleton
class GeocoderPlaceNameResolver @Inject constructor(
    @ApplicationContext private val context: Context,
) : PlaceNameResolver {

    private val cache = HashMap<Long, String?>()

    override val isAvailable: Boolean get() = Geocoder.isPresent()

    @Suppress("DEPRECATION")
    override fun nameOf(latitude: Double, longitude: Double): String? {
        if (!isAvailable) return null
        val key = cellKeyOf(latitude, longitude)
        if (cache.containsKey(key)) return cache[key]
        val name = runCatching {
            geocoder.getFromLocation(latitude, longitude, 1)
                ?.firstOrNull()
                ?.let(::labelOf)
        }.getOrNull()
        // A miss is cached as well: one unreachable provider should not be retried per photo group.
        cache[key] = name
        return name
    }

    private val geocoder: Geocoder get() = Geocoder(context, Locale.getDefault())

    private fun labelOf(address: Address): String? =
        listOf(address.locality, address.subLocality, address.adminArea, address.featureName, address.countryName)
            .firstOrNull { !it.isNullOrBlank() }
            ?.trim()

    /** 0.01° is coarser than any place name, so two groups in one neighbourhood share a lookup. */
    private fun cellKeyOf(latitude: Double, longitude: Double): Long {
        val latCell = floor(abs(latitude) / PLACE_CELL_DEGREES).toInt()
        val lonCell = floor(abs(longitude) / PLACE_CELL_DEGREES).toInt()
        val sign = (if (latitude < 0) 2 else 0) + (if (longitude < 0) 1 else 0)
        return ((latCell.toLong() shl 34) or (lonCell.toLong() shl 2) or sign.toLong())
    }

    private companion object {
        const val PLACE_CELL_DEGREES = 0.01
    }
}
