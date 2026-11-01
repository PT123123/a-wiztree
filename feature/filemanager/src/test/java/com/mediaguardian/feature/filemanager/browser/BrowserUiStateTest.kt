package com.mediaguardian.feature.filemanager.browser

import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.storage.files.DirectoryListing
import com.mediaguardian.core.storage.files.ListingAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The listing's ordering and filtering are pure state derivations, so they are checked without an
 * Android runtime. The rule worth pinning down is the one a user would call a bug: a folder must not
 * be sortable out of the top of the list, because this screen navigates a tree.
 */
class BrowserUiStateTest {

    private fun dir(name: String) = entry(name, isDirectory = true)

    private fun file(name: String, bytes: Long, modified: Long = 0L, mime: String? = null) =
        entry(name, isDirectory = false, bytes = bytes, modified = modified, mime = mime)

    private fun entry(
        name: String,
        isDirectory: Boolean,
        bytes: Long = 0L,
        modified: Long = 0L,
        mime: String? = null,
    ): FileEntry = FileEntry(
        id = 0L,
        parentId = null,
        name = name,
        path = "/sdcard/$name",
        sizeBytes = bytes,
        isDirectory = isDirectory,
        lastModifiedMillis = modified,
        depth = 2,
        mimeType = mime,
    )

    private fun state(vararg entries: FileEntry) = BrowserUiState(
        path = "/sdcard/Movies",
        listing = DirectoryListing("/sdcard/Movies", entries.toList(), ListingAccess.OK, truncated = false, writable = true),
    )

    @Test
    fun `folders stay above files whichever way the sort key runs`() {
        val sample = state(
            file("zebra.mp4", 900L),
            dir("Alpha"),
            file("beta.jpg", 100L, mime = "image/jpeg"),
            dir("zulu"),
        )

        assertEquals(
            listOf("Alpha", "zulu", "beta.jpg", "zebra.mp4"),
            sample.copy(sort = BrowserSort.NAME, ascending = true).entries.map { it.name },
        )
        assertEquals(
            // Size descending: the biggest file leads, but never a folder above an unsorted sibling.
            listOf("Alpha", "zulu", "zebra.mp4", "beta.jpg"),
            sample.copy(sort = BrowserSort.SIZE, ascending = true).entries.map { it.name },
        )
        assertEquals(
            listOf("zulu", "Alpha", "zebra.mp4", "beta.jpg"),
            sample.copy(sort = BrowserSort.NAME, ascending = false).entries.map { it.name },
        )
    }

    @Test
    fun `name ordering ignores case so the list reads like the platform's own`() {
        val sample = state(file("beta.txt", 1L), file("Alpha.txt", 1L), file("alpha2.txt", 1L))

        assertEquals(listOf("Alpha.txt", "alpha2.txt", "beta.txt"), sample.entries.map { it.name })
    }

    @Test
    fun `the type filter and the search box narrow the same list without dropping folders`() {
        val sample = state(dir("Camera"), file("a.jpg", 1L, mime = "image/jpeg"), file("b.mp4", 1L, mime = "video/mp4"))

        assertEquals(listOf("a.jpg"), sample.copy(kindFilter = com.mediaguardian.core.common.util.FileKind.IMAGE).entries.map { it.name })
        assertEquals(listOf("b.mp4"), sample.copy(kindFilter = com.mediaguardian.core.common.util.FileKind.VIDEO).entries.map { it.name })
        assertEquals(listOf("Camera"), sample.copy(query = "cam").entries.map { it.name })
        assertTrue(sample.copy(kindFilter = null).availableKinds.contains(com.mediaguardian.core.common.util.FileKind.IMAGE))
    }

    @Test
    fun `totals only count real files because a directory size is unknown here`() {
        val sample = state(dir("Camera"), file("a.jpg", 512L, mime = "image/jpeg"))

        assertEquals(1, sample.dirCount)
        assertEquals(1, sample.fileCount)
        assertEquals(512L, sample.fileBytes)
    }

    @Test
    fun `writes are refused wherever the listing could not be written to`() {
        val readOnly = BrowserUiState(
            path = "/sdcard/Android",
            listing = DirectoryListing("/sdcard/Android", emptyList(), ListingAccess.OK, truncated = false, writable = false),
        )
        val denied = BrowserUiState(
            path = "/sdcard/System",
            listing = DirectoryListing("/sdcard/System", emptyList(), ListingAccess.DENIED, truncated = false, writable = false),
        )
        val picker = BrowserUiState()

        assertFalse(readOnly.canWriteHere)
        assertFalse(denied.canWriteHere)
        assertTrue(picker.pickingVolume)
        assertFalse(picker.canWriteHere)
        assertTrue(BrowserUiState(path = "/sdcard", listing = DirectoryListing(writable = true)).canWriteHere)
    }

    @Test
    fun `marked bytes sum only the selected rows so the delete prompt cannot overstate`() {
        val sample = state(
            file("a.jpg", 100L, mime = "image/jpeg"),
            file("b.jpg", 200L, mime = "image/jpeg"),
        ).copy(marked = setOf("/sdcard/a.jpg"))

        assertEquals(100L, sample.markedBytes)
        assertTrue(sample.hasSelection)
        assertEquals(1, sample.selectionCount)
    }
}
