package com.mediaguardian.core.storage.files

import android.content.Context
import android.media.MediaScannerConnection
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * Tells the system media provider that paths appeared, moved or vanished, so the gallery and the
 * Files app stop showing rows for bytes that are no longer there. A seam rather than a direct
 * `MediaScannerConnection` call so the file operations can be driven by plain JVM tests.
 */
fun interface MediaRescan {
    fun rescan(paths: List<String>)
}

@Module
@InstallIn(SingletonComponent::class)
object FilesModule {

    @Provides
    fun mediaRescan(@ApplicationContext context: Context): MediaRescan = MediaRescan { paths ->
        if (paths.isEmpty()) return@MediaRescan
        runCatching { MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null) }
    }
}
