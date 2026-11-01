package com.mediaguardian.core.common.util

import com.mediaguardian.core.common.model.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class FileKindTest {

    private fun file(name: String, mimeType: String? = null, directory: Boolean = false) = FileEntry(
        id = 1L,
        parentId = 0L,
        name = name,
        path = "/storage/emulated/0/Download/$name",
        sizeBytes = 1024L,
        isDirectory = directory,
        lastModifiedMillis = 0L,
        depth = 3,
        mimeType = mimeType,
    )

    @Test
    fun mimeTypeWinsForMediaStoreRows() {
        assertEquals(FileKind.IMAGE, FileKind.of(file("IMG_0001", mimeType = "image/jpeg")))
        assertEquals(FileKind.VIDEO, FileKind.of(file("clip", mimeType = "video/mp4")))
        assertEquals(FileKind.AUDIO, FileKind.of(file("song", mimeType = "audio/mpeg")))
    }

    @Test
    fun extensionFallbackForWholeVolumeScans() {
        assertEquals(FileKind.IMAGE, FileKind.of(file("photo.HEIC")))
        assertEquals(FileKind.ARCHIVE, FileKind.of(file("backup.tar")))
        assertEquals(FileKind.APP, FileKind.of(file("app.apk")))
        assertEquals(FileKind.DOCUMENT, FileKind.of(file("notes.md")))
        assertEquals(FileKind.CODE, FileKind.of(file("build.gradle")))
        assertEquals(FileKind.OTHER, FileKind.of(file("mystery.bin")))
    }

    @Test
    fun directoriesAreNotClassifiedAsFiles() {
        assertEquals(FileKind.OTHER, FileKind.of(file("Photos", directory = true)))
    }

    @Test
    fun displayLabelCombinesExtensionAndKind() {
        assertEquals("JPG · 图片", FileKind.displayLabel(file("a.jpg")))
        assertEquals("其他", FileKind.displayLabel(file("noextension")))
        assertEquals("文件夹", FileKind.displayLabel(file("sub", directory = true)))
    }

    @Test
    fun ambiguousDotIsNotAnExtension() {
        assertEquals(FileKind.OTHER, FileKind.of(file("v1.")))
    }
}
