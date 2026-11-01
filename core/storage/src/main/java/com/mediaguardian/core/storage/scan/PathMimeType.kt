package com.mediaguardian.core.storage.scan

import android.webkit.MimeTypeMap
import com.mediaguardian.core.common.util.PathUtils
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Extension to MIME type for a path. A seam rather than a direct `MimeTypeMap` call so the scan
 * engines can be driven by plain JVM tests — `MimeTypeMap` is framework-backed and throws when the
 * method is not mocked.
 */
fun interface PathMimeType {
    fun of(path: String): String?
}

@Module
@InstallIn(SingletonComponent::class)
object ScanModule {

    @Provides
    fun pathMimeType(): PathMimeType = PathMimeType { path ->
        val ext = PathUtils.extension(path)
        if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }
}
