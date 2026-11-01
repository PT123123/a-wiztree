package com.mediaguardian.feature.filemanager.browser

import com.mediaguardian.core.common.model.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The preview gate is deliberately narrow: a row either opens something real or shows no entry point.
 * A wrong answer here is a full-screen black rectangle, so the rule is pinned rather than trusted to
 * the icon lookup that reads it.
 */
class PreviewKindTest {

    private fun entry(name: String, mime: String?, isDirectory: Boolean = false) = FileEntry(
        id = 0L,
        parentId = null,
        name = name,
        path = "/sdcard/$name",
        sizeBytes = 1024L,
        isDirectory = isDirectory,
        lastModifiedMillis = 0L,
        depth = 2,
        mimeType = mime,
    )

    @Test
    fun `images and videos preview`() {
        assertEquals(PreviewKind.IMAGE, previewKindOf(entry("a.jpg", "image/jpeg")))
        assertEquals(PreviewKind.VIDEO, previewKindOf(entry("b.mp4", "video/mp4")))
    }

    @Test
    fun `a folder that somehow carries a media mime still has nothing to preview`() {
        assertNull(previewKindOf(entry("Camera", "image/jpeg", isDirectory = true)))
    }

    @Test
    fun `everything else gets no preview entry point at all`() {
        assertNull(previewKindOf(entry("app.apk", "application/vnd.android.package-archive")))
        assertNull(previewKindOf(entry("notes.txt", "text/plain")))
        assertNull(previewKindOf(entry("song.mp3", "audio/mpeg")))
        assertNull(previewKindOf(entry("mystery", null)))
    }
}
