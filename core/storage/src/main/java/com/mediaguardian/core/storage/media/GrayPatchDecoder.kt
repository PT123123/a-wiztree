package com.mediaguardian.core.storage.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.mediaguardian.core.storage.di.ComputeDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Luma-only pixels in 0..255, sized exactly to the requested analysis grid. */
data class GrayPatch(val pixels: IntArray, val width: Int, val height: Int) {
    init {
        require(pixels.size >= width * height) { "pixel buffer smaller than ${width}x$height" }
    }
}

/**
 * The one place that turns bytes on disk into the plain [IntArray] the pure analyzers expect.
 *
 * Decoding is the expensive step of every media feature, so it is bounded here rather than at
 * each call site: `inSampleSize` keeps a 108 MP camera frame from ever becoming a 108 MP Bitmap.
 */
@Singleton
class GrayPatchDecoder @Inject constructor(
    @ApplicationContext private val context: Context,
    @ComputeDispatcher private val computeDispatcher: CoroutineDispatcher,
) {

    suspend fun decodePath(path: String, width: Int, height: Int): GrayPatch? =
        withContext(computeDispatcher) { decodeFile(java.io.File(path), width, height) }

    suspend fun decodeUri(uri: Uri, width: Int, height: Int): GrayPatch? =
        withContext(computeDispatcher) {
            runCatching {
                decodeStream({ context.contentResolver.openInputStream(uri) }, width, height)
            }.getOrNull()
        }

    /** Blocking decode; call from a worker dispatcher only. */
    fun decodeFile(file: java.io.File, width: Int, height: Int): GrayPatch? {
        if (!file.canRead()) return null
        return runCatching { decodeStream({ java.io.FileInputStream(file) }, width, height) }.getOrNull()
    }

    fun decodeBitmap(bitmap: Bitmap, width: Int, height: Int): GrayPatch {
        val scaled = scaleTo(bitmap, width, height)
        try {
            val buffer = IntArray(width * height)
            scaled.getPixels(buffer, 0, width, 0, 0, width, height)
            // BT.601 luma, integer form, so the analyzers never see ARGB.
            val gray = IntArray(width * height)
            for (i in buffer.indices) {
                val pixel = buffer[i]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                gray[i] = (r * 299 + g * 587 + b * 114) / 1000
            }
            return GrayPatch(gray, width, height)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /**
     * [openStream] is called twice on purpose: reading bounds consumes the stream, and neither a
     * file nor a content stream is reliably resettable.
     */
    private fun decodeStream(openStream: () -> java.io.InputStream?, width: Int, height: Int): GrayPatch? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, width, height)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = openStream()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null

        try {
            return decodeBitmap(decoded, width, height)
        } finally {
            decoded.recycle()
        }
    }

    private fun sampleSizeFor(srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int): Int {
        val target = max(min(dstWidth, dstHeight), 1)
        var sample = 1
        while (srcWidth / sample >= target * 2 && srcHeight / sample >= target * 2) sample *= 2
        return sample
    }

    private fun scaleTo(bitmap: Bitmap, width: Int, height: Int): Bitmap =
        if (bitmap.width == width && bitmap.height == height) bitmap
        else Bitmap.createScaledBitmap(bitmap, width, height, true)
}
