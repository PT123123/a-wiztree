package com.mediaguardian.core.common.util

import com.mediaguardian.core.common.model.FileEntry

/**
 * Coarse file family used by the explorer's type filter and detail pane. MediaStore's mimeType
 * wins when present; the extension is the fallback for whole-volume scans.
 */
enum class FileKind(val label: String) {
    IMAGE("图片"),
    VIDEO("视频"),
    AUDIO("音频"),
    ARCHIVE("压缩包"),
    APP("应用"),
    DOCUMENT("文档"),
    CODE("代码"),
    OTHER("其他"),
    ;

    companion object {
        private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst")
        private val APP_EXTS = setOf("apk", "apks", "xapk", "aab", "jar", "dex", "so")
        private val DOCUMENT_EXTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub", "mobi", "csv", "rtf")
        private val CODE_EXTS = setOf("kt", "kts", "java", "js", "ts", "tsx", "jsx", "py", "go", "rs", "c", "cc", "cpp", "h", "html", "css", "json", "xml", "yaml", "yml", "toml", "sh", "bat", "gradle")
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "dng", "svg")
        private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "flv", "m4v", "ts")
        private val AUDIO_EXTS = setOf("mp3", "m4a", "flac", "wav", "ogg", "aac", "opus", "amr")

        fun of(entry: FileEntry): FileKind {
            if (entry.isDirectory) return OTHER
            return when (entry.mimeType?.substringBefore('/')?.lowercase()) {
                "image" -> IMAGE
                "video" -> VIDEO
                "audio" -> AUDIO
                else -> ofExtension(PathUtils.extension(entry.path))
            }
        }

        /** Directory rows carry no mimeType, so the filter chip has to classify them by name. */
        fun ofExtension(extension: String): FileKind {
            val ext = extension.lowercase()
            return when {
                ext in IMAGE_EXTS -> IMAGE
                ext in VIDEO_EXTS -> VIDEO
                ext in AUDIO_EXTS -> AUDIO
                ext in ARCHIVE_EXTS -> ARCHIVE
                ext in APP_EXTS -> APP
                ext in CODE_EXTS -> CODE
                ext in DOCUMENT_EXTS -> DOCUMENT
                else -> OTHER
            }
        }

        /** "JPG · 图片" style label for the detail pane; folders and extension-less files lose the prefix. */
        fun displayLabel(entry: FileEntry): String {
            if (entry.isDirectory) return "文件夹"
            val ext = PathUtils.extension(entry.path).uppercase()
            val kind = of(entry)
            return if (ext.isEmpty()) kind.label else "$ext · ${kind.label}"
        }
    }
}
