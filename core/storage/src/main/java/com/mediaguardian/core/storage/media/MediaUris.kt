package com.mediaguardian.core.storage.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.mediaguardian.core.common.model.MediaKind
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the content URI for a filesystem path. Anything that has to talk to MediaStore from a
 * scanned path (trash, compress, open-with) needs this, and only MediaStore rows can be trashed.
 */
@Singleton
class MediaUris @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun forPath(path: String): Uri? = forPath(path, null)

    fun forPath(path: String, kind: MediaKind?): Uri? {
        val collection = when (kind) {
            MediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            MediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            null -> MediaStore.Files.getContentUri("external")
        }
        val rowId = context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(path),
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null } ?: return null
        return ContentUris.withAppendedId(collection, rowId)
    }

    /** Reverse of [forPath]: used when a caller holds an id and only needs the URI. */
    fun forMediaStoreId(id: Long, kind: MediaKind): Uri = when (kind) {
        MediaKind.IMAGE -> ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        MediaKind.VIDEO -> ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
        MediaKind.AUDIO -> ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
    }
}
