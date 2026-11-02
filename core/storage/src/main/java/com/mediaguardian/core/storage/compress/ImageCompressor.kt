package com.mediaguardian.core.storage.compress

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.mediaguardian.core.common.compress.CopyPlan
import com.mediaguardian.core.common.compress.ImageCompressPlan
import com.mediaguardian.core.common.compress.ImageOrientation
import com.mediaguardian.core.common.compress.ImageOutputFormat
import com.mediaguardian.core.storage.di.IoDispatcher
import com.mediaguardian.core.storage.media.MediaUris
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.math.max

data class CompressReport(
    val sourceBytes: Long,
    val outputBytes: Long,
    val outputPath: String?,
    val outputUri: String?,
    /** A re-encode that grew the file is reverted, and this says why. */
    val skippedReason: String? = null,
    /** What the copy turned out to be; still images leave the video fields at zero. */
    val outputWidthPx: Int = 0,
    val outputHeightPx: Int = 0,
    val outputBitrateBps: Int = 0,
    val outputFps: Int = 0,
    /** The format the copy was written in ("JPEG" / "PNG"). */
    val outputFormat: String? = null,
) {
    val savedBytes: Long get() = (sourceBytes - outputBytes).coerceAtLeast(0L)
    val savedPercent: Float get() = if (sourceBytes <= 0) 0f else savedBytes.toFloat() / sourceBytes.toFloat()
    val isWin: Boolean get() = skippedReason == null && savedBytes > 0
}

data class ImageCompressRequest(
    val path: String? = null,
    val uri: Uri? = null,
    val maxLongEdgePx: Int = 2560,
    val jpegQuality: Int = 82,
)

/**
 * Re-encodes still images down to a chosen long edge plus a JPEG quality.
 *
 * Three deliberate limits: a result that is not smaller is thrown away instead of saved, the
 * original is never written over (it goes to the trash through ADR-0003), and only readable
 * filesystem paths are handled here. MediaStore-owned rows need a content-uri write, which is a
 * separate slice tracked in ROADMAP as "压缩结果写回 MediaStore".
 *
 * Two things about the pixels themselves are easy to get wrong and are handled here rather than
 * left to the user: the copy is turned upright according to the EXIF orientation (the encoder
 * writes no EXIF, so an unturned copy would lie on its side forever), and a photo that still has
 * transparent pixels stays PNG (JPEG would turn those pixels black). Everything else is written as
 * JPEG, because a PNG is lossless and re-encoding a photo into PNG never makes it smaller.
 *
 * What the copy says about the shot — GPS, camera, time — is copied over from the original, so a
 * compressed photo still takes part in the app's own location grouping.
 */
@Singleton
class ImageCompressor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mediaUris: MediaUris,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun compress(request: ImageCompressRequest): Result<CompressReport> =
        withContext(ioDispatcher) { runCatching { compressBlocking(request) } }

    fun compressBlocking(request: ImageCompressRequest): CompressReport {
        val path = request.path ?: throw IllegalStateException("当前只支持文件系统路径的图片压缩")
        val source = File(path)
        if (!source.canRead()) throw IllegalStateException("源文件不可读：$path")
        val sourceBytes = source.length()
        val directory = source.parentFile ?: throw IllegalStateException("找不到源文件所在的目录。")
        CopyPlan.blocker(sourceBytes, directory.usableSpace, "压缩")?.let { reason ->
            throw IllegalStateException(reason)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalStateException("无法解码图片")
        val longEdge = max(bounds.outWidth, bounds.outHeight)

        val decoded = decodeScaled(source, request.maxLongEdgePx)
            ?: throw IllegalStateException("无法解码图片：$path")
        // The format follows the pixels, not the file name: a transparent photo has to stay PNG or
        // its transparent pixels turn black, while an opaque one becomes JPEG and actually shrinks.
        val format = ImageCompressPlan.outputFormat(hasTransparency(decoded))
        // An earlier run may have left a copy here, and overwriting it would throw away a file the
        // user may still be looking at, so the next copy is numbered instead.
        val target = File(
            directory,
            CopyPlan.outputName(source.name, format.suffix) { name -> File(directory, name).exists() },
        )

        val sourceExif = runCatching { ExifInterface(path) }.getOrNull()
        val upright = upright(decoded, orientationOf(sourceExif))
        encode(upright, target, request.jpegQuality, format)
        val outputWidthPx = upright.width
        val outputHeightPx = upright.height
        upright.recycle()
        // The copy has to keep what the original said about itself: the encoder writes no EXIF of
        // its own, so a copy without this step would lose the GPS and the camera the app's own
        // grouping reads.
        carryExif(sourceExif, target)
        // Measured after the EXIF is written, because the copy has to be smaller as it ships.
        val outputBytes = target.length()

        if (outputBytes >= sourceBytes) {
            target.delete()
            return CompressReport(
                sourceBytes = sourceBytes,
                outputBytes = outputBytes,
                outputPath = null,
                outputUri = null,
                skippedReason = "重编码后没有变小（长边 $longEdge px，质量 ${request.jpegQuality}，${format.label}），已保留原图。",
            )
        }

        MediaScannerHost.scan(context, target.absolutePath)
        return CompressReport(
            sourceBytes = sourceBytes,
            outputBytes = outputBytes,
            outputPath = target.absolutePath,
            outputUri = queryUri(target.absolutePath)?.toString(),
            outputWidthPx = outputWidthPx,
            outputHeightPx = outputHeightPx,
            outputFormat = format.label,
        )
    }

    /**
     * Whether any pixel is not fully opaque.
     *
     * Every fourth pixel in every fourth row is enough to tell an opaque photo from one with a
     * transparent corner, and costs a fraction of a millisecond on a full-size frame.
     */
    private fun hasTransparency(bitmap: Bitmap): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false
        val row = IntArray(width)
        var y = 0
        while (y < height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width) {
                if ((row[x] ushr 24) < 0xFF) return true
                x += ALPHA_STRIDE
            }
            y += ALPHA_STRIDE
        }
        return false
    }

    private fun decodeScaled(source: File, maxLongEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        val longEdge = max(bounds.outWidth, bounds.outHeight)
        if (longEdge <= 0) return null

        var sample = 1
        while (longEdge / sample > maxLongEdgePx * 2L) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(source.absolutePath, options) ?: return null
        val scale = maxLongEdgePx.toFloat() / max(decoded.width, decoded.height).toFloat()
        return if (scale < 1f) {
            val w = max(1, (decoded.width * scale).toInt())
            val h = max(1, (decoded.height * scale).toInt())
            val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } else {
            decoded
        }
    }

    /**
     * Turns the picture the way the EXIF tag says it should be seen.
     *
     * The rotation comes first and the mirror second, which is the order the EXIF definitions
     * themselves are written in: orientation 5 is "transpose", which is a quarter turn followed by
     * a horizontal flip, and doing it the other way round gives a different picture.
     */
    private fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = ImageOrientation.rotationDegrees(orientation)
        val mirrored = ImageOrientation.isMirrored(orientation)
        if (degrees == 0 && !mirrored) return bitmap
        val matrix = Matrix()
        if (degrees != 0) matrix.setRotate(degrees.toFloat())
        if (mirrored) matrix.postScale(-1f, 1f)
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    private fun orientationOf(exif: ExifInterface?): Int =
        exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            ?: ExifInterface.ORIENTATION_NORMAL

    /**
     * Copies the tags that describe the shot onto the copy.
     *
     * The encoder writes the picture and nothing else, so without this the copy would come out
     * with no GPS, no camera and no shooting time — and the app's own location grouping reads
     * exactly those. The orientation tag is the one thing that must not be carried: the copy is
     * already upright, so it must not claim to need turning again.
     */
    private fun carryExif(source: ExifInterface?, target: File) {
        if (source == null) return
        runCatching {
            val copy = ExifInterface(target.absolutePath)
            CARRIED_TAGS.forEach { tag ->
                source.getAttribute(tag)?.let { value -> copy.setAttribute(tag, value) }
            }
            copy.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            copy.saveAttributes()
        }
    }

    private fun encode(bitmap: Bitmap, target: File, quality: Int, format: ImageOutputFormat) {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { stream ->
            // WEBP_LOSSY compresses tighter but is not accepted by every consumer, so JPEG stays the default.
            val compressFormat = when (format) {
                ImageOutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
                ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
            }
            val ok = bitmap.compress(compressFormat, quality.coerceIn(1, 100), stream)
            if (!ok) throw IllegalStateException("编码失败")
            stream.flush()
        }
    }

    private fun queryUri(path: String): Uri? = mediaUris.forPath(path)

    private companion object {
        /** How far apart the alpha probe looks, in pixels. */
        const val ALPHA_STRIDE = 4

        /**
         * The tags the copy keeps: who took it, when, where, and with what lens.
         *
         * These are the ones the app itself reads back (`ExifProbe`), so keeping them means a copy
         * still takes part in the location and camera grouping.
         */
        val CARRIED_TAGS = listOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_TIMESTAMP,
        )
    }
}
