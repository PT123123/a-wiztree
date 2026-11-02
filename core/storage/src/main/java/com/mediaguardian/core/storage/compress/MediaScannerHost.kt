package com.mediaguardian.core.storage.compress

import android.content.Context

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
