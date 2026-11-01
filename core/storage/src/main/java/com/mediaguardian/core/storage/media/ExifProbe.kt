package com.mediaguardian.core.storage.media

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.mediaguardian.core.storage.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * What a photo claims about itself. The camera-vs-screenshot split is the cheapest strong signal
 * for junk detection, and GPS is what makes location clustering possible at all.
 */
data class PhotoProvenance(
    val fromCamera: Boolean = false,
    val takenAtMillis: Long = 0L,
    val make: String? = null,
    val model: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
) {
    val hasLocation: Boolean get() = latitude != null && longitude != null

    /**
     * The header said nothing at all. Either the file is not a camera image or it could not be
     * opened, and the UI has to keep those two stories apart.
     */
    val isEmpty: Boolean
        get() = !fromCamera && takenAtMillis <= 0L && make.isNullOrBlank() && latitude == null && widthPx <= 0
}

@Singleton
class ExifProbe @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    fun readPath(path: String?): PhotoProvenance {
        if (path.isNullOrBlank()) return PhotoProvenance()
        return runCatching { parse(ExifInterface(path)) }.getOrDefault(PhotoProvenance())
    }

    suspend fun readUri(uri: Uri): PhotoProvenance = withContext(ioDispatcher) {
        runCatching {
            openAndParse(context.contentResolver.openInputStream(uri))
        }.getOrDefault(PhotoProvenance())
    }

    private fun openAndParse(stream: InputStream?): PhotoProvenance {
        if (stream == null) return PhotoProvenance()
        return stream.use { parse(ExifInterface(it)) }
    }

    private fun parse(exif: ExifInterface): PhotoProvenance {
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        val latLong = exif.latLong
        return PhotoProvenance(
            fromCamera = !make.isNullOrBlank() ||
                exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME) != null ||
                exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH) != null,
            takenAtMillis = parseDateTime(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)),
            make = make?.ifBlank { null },
            model = model?.ifBlank { null },
            latitude = latLong?.getOrNull(0),
            longitude = latLong?.getOrNull(1),
            widthPx = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0),
            heightPx = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0),
        )
    }

    private fun parseDateTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val patterns = listOf("yyyy:MM:dd HH:mm:ss", "yyyy-MM-dd HH:mm:ss")
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(raw)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return 0L
    }
}
