package com.mediaguardian.core.storage.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.mediaguardian.core.common.model.MediaKind
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.common.quality.ScreenshotHeuristics
import com.mediaguardian.core.storage.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

data class MediaStats(val count: Long = 0, val bytes: Long = 0) {
    val isEmpty: Boolean get() = count == 0L
}

/**
 * Typed reader over MediaStore. This is the only path guaranteed to work on every device the app
 * supports, so every media feature must be able to run from these rows alone.
 */
@Singleton
class MediaStoreReader @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun load(kind: MediaKind): List<MediaRef> = withContext(ioDispatcher) {
        val collection = collectionFor(kind)
        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
        if (kind == MediaKind.VIDEO) projection += MediaStore.Video.VideoColumns.DURATION

        val refs = ArrayList<MediaRef>()
        context.contentResolver.query(collection, projection.toTypedArray(), null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
            val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val durationCol = cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol).orEmpty()
                val data = cursor.getString(dataCol).orEmpty()
                refs += MediaRef(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id).toString(),
                    path = data.ifEmpty { null },
                    displayName = name,
                    kind = kind,
                    sizeBytes = cursor.getLong(sizeCol),
                    width = cursor.getInt(widthCol),
                    height = cursor.getInt(heightCol),
                    durationMillis = if (durationCol >= 0) cursor.getLong(durationCol) else 0L,
                    dateTakenMillis = cursor.getLong(modifiedCol) * 1000L,
                    bucketId = cursor.getLong(bucketIdCol),
                    bucketName = cursor.getString(bucketNameCol).orEmpty(),
                    pathLooksLikeScreenshot =
                        ScreenshotHeuristics.fromPath(data) || ScreenshotHeuristics.fromName(name),
                )
            }
        }
        refs
    }

    suspend fun loadImages(): List<MediaRef> = load(MediaKind.IMAGE)

    suspend fun loadVideos(): List<MediaRef> = load(MediaKind.VIDEO)

    /** Grouped counts so the home screen can state what is reclaimable before any work starts. */
    suspend fun statsByKind(): Map<MediaKind, MediaStats> =
        MediaKind.entries.associateWith { kind ->
            val rows = load(kind)
            MediaStats(rows.size.toLong(), rows.sumOf { it.sizeBytes })
        }

    fun contentUri(kind: MediaKind, id: Long): Uri =
        ContentUris.withAppendedId(collectionFor(kind), id)

    private fun collectionFor(kind: MediaKind): Uri = when (kind) {
        MediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        MediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    }
}
