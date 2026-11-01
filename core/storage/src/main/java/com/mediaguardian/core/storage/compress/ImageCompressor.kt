package com.mediaguardian.core.storage.compress

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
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
    /** Off by default: keeping the original next to the compressed copy is the recoverable choice. */
    val replaceOriginal: Boolean = false,
)

/**
 * Re-encodes still images down to a chosen long edge plus a JPEG quality.
 *
 * Two deliberate limits: a result that is not smaller is thrown away instead of saved, and only
 * readable filesystem paths are handled here. MediaStore-owned rows need a content-uri write,
 * which is a separate slice tracked in ROADMAP as "压缩结果写回 MediaStore".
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

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalStateException("无法解码图片")

        val longEdge = max(bounds.outWidth, bounds.outHeight)
        val decoded = decodeScaled(source, request.maxLongEdgePx)
            ?: throw IllegalStateException("无法解码图片：$path")

        val encodedTarget = if (request.replaceOriginal) source else File(source.parent, "${source.nameWithoutExtension}.mg.jpg")
        val outputBytes = encode(decoded, encodedTarget, request.jpegQuality)
        decoded.recycle()

        if (outputBytes >= sourceBytes) {
            if (!request.replaceOriginal) encodedTarget.delete()
            return CompressReport(
                sourceBytes = sourceBytes,
                outputBytes = outputBytes,
                outputPath = null,
                outputUri = null,
                skippedReason = "重编码后没有变小（长边 $longEdge px，质量 ${request.jpegQuality}），已保留原图。",
            )
        }

        if (request.replaceOriginal && encodedTarget.absolutePath != source.absolutePath) {
            // replaceOriginal writes in place, so this branch only triggers for a renamed target.
            source.delete()
        }

        MediaScannerHost.scan(context, encodedTarget.absolutePath)
        return CompressReport(
            sourceBytes = sourceBytes,
            outputBytes = outputBytes,
            outputPath = encodedTarget.absolutePath,
            outputUri = queryUri(encodedTarget.absolutePath)?.toString(),
        )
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

    private fun encode(bitmap: Bitmap, target: File, quality: Int): Long {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { stream ->
            // WEBP_LOSSY compresses tighter but is not accepted by every consumer, so JPEG stays the default.
            val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), stream)
            if (!ok) throw IllegalStateException("编码失败")
            stream.flush()
        }
        return target.length()
    }

    private fun queryUri(path: String): Uri? = mediaUris.forPath(path)
}

/** Keeps MediaStore aware of files the walk created outside the provider. */
object MediaScannerHost {
    fun scan(context: Context, path: String) {
        runCatching {
            android.media.MediaScannerConnection.scanFile(
                context,
                arrayOf(path),
                null,
                null,
            )
        }
    }
}
