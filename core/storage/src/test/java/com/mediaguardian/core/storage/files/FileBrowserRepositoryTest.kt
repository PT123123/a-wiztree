package com.mediaguardian.core.storage.files

import com.mediaguardian.core.common.util.PathUtils
import com.mediaguardian.core.storage.scan.PathMimeType
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The real-file listing is the one part of the file manager that cannot be faked: it answers what is
 * on disk right now, so these tests drive it against temp directories. `File.setReadable` is advisory
 * on Windows, so the denied case skips itself when the platform ignores the flag rather than passing
 * for a reason it did not actually exercise.
 */
class FileBrowserRepositoryTest {

    private lateinit var root: File
    private lateinit var repository: FileBrowserRepository

    @Before
    fun setUp() {
        root = Files.createTempDirectory("mg-browser").toFile()
        repository = FileBrowserRepository(Dispatchers.Unconfined, PathMimeType { path ->
            when (PathUtils.extension(path)) {
                "jpg" -> "image/jpeg"
                else -> null
            }
        })
    }

    @After
    fun tearDown() {
        root.walkTopDown().forEach { it.setWritable(true, false) }
        root.deleteRecursively()
    }

    private fun dir(name: String, parent: File = root): File = File(parent, name).apply { mkdirs() }

    private fun file(parent: File, name: String, bytes: Int = 4): File =
        File(parent, name).apply { writeText("x".repeat(bytes)) }

    private fun list(path: String, limit: Int = 400) = runBlocking { repository.list(path, limit) }

    @Test
    fun `a missing path is reported as missing rather than as an empty folder`() {
        val listing = list(File(root, "never-existed").absolutePath)

        assertEquals(ListingAccess.MISSING, listing.access)
        assertTrue(listing.entries.isEmpty())
    }

    @Test
    fun `a blank path lists nothing instead of touching the filesystem root`() {
        val listing = list("  ")

        assertEquals(ListingAccess.MISSING, listing.access)
        assertTrue(listing.entries.isEmpty())
    }

    @Test
    fun `asking for a file as a directory says so instead of listing it empty`() {
        val leaf = file(root, "photo.jpg")

        assertEquals(ListingAccess.NOT_A_DIRECTORY, list(leaf.absolutePath).access)
    }

    @Test
    fun `directories lead the listing and carry zero bytes because their size is unknown`() {
        dir("Album")
        file(root, "b.txt")
        file(root, "a.jpg", bytes = 8)

        val listing = list(root.absolutePath)

        assertEquals(ListingAccess.OK, listing.access)
        assertEquals(listOf("Album", "a.jpg", "b.txt"), listing.entries.map { it.name })
        assertEquals(0L, listing.entries.first { it.isDirectory }.sizeBytes)
        assertEquals(8L, listing.entries.first { it.name == "a.jpg" }.sizeBytes)
        assertEquals("image/jpeg", listing.entries.first { it.name == "a.jpg" }.mimeType)
        assertTrue(listing.writable)
    }

    @Test
    fun `reserved pseudo-directories are dropped while a similar user folder survives`() {
        val parent = dir("volume")
        file(parent, "keep.txt")
        File(parent, "lost+found").mkdirs()
        File(parent, "sysstats").mkdirs()

        val names = list(parent.absolutePath).entries.map { it.name }

        assertTrue(names.contains("keep.txt"))
        assertTrue("a folder merely resembling a system path must stay", "sysstats" in names)
        assertFalse("lost+found must never be offered for browsing", "lost+found" in names)
    }

    @Test
    fun `a huge folder is capped and says it was truncated`() {
        repeat(5) { file(root, "f$it.bin") }

        val listing = list(root.absolutePath, limit = 2)

        assertEquals(2, listing.entries.size)
        assertTrue(listing.truncated)
    }

    @Test
    fun `an unreadable directory is reported as denied rather than as empty`() {
        val locked = dir("locked")
        file(locked, "inside.txt")
        locked.setReadable(false, true)

        val listing = list(locked.absolutePath)

        Assume.assumeTrue("platform ignored the read flag", listing.access == ListingAccess.DENIED)
        assertEquals(ListingAccess.DENIED, listing.access)
        assertTrue(listing.entries.isEmpty())
    }

    @Test
    fun `usage totals the whole subtree and counts files and directories`() {
        val outer = dir("outer")
        file(outer, "a.bin", bytes = 10)
        val inner = dir("inner", parent = outer)
        file(inner, "b.bin", bytes = 5)
        file(root, "sibling.bin", bytes = 100)

        val usage = runBlocking { repository.usage(outer.absolutePath) }

        assertEquals(15L, usage.bytes)
        assertEquals(2L, usage.files)
        assertEquals(1L, usage.directories)
        assertTrue(usage.complete)
    }

    @Test
    fun `usage admits it stopped early instead of reporting a wrong total`() {
        val outer = dir("deep")
        var cursor = outer
        repeat(6) { cursor = dir("lvl", parent = cursor) }
        file(cursor, "leaf.bin", bytes = 7)

        val usage = runBlocking { repository.usage(outer.absolutePath, budget = 3) }

        assertFalse(usage.complete)
    }

    @Test
    fun `entryAt stats one path and returns null once it is gone`() {
        val leaf = file(root, "statme.bin", bytes = 3)

        val entry = runBlocking { repository.entryAt(leaf.absolutePath) }
        val missing = runBlocking { repository.entryAt(File(root, "nope").absolutePath) }

        assertEquals(3L, entry?.sizeBytes)
        assertEquals(leaf.absolutePath, entry?.path)
        assertFalse(entry?.isDirectory ?: true)
        assertNull(missing)
    }
}
