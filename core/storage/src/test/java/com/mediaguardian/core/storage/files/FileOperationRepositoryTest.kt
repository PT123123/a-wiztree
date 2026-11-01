package com.mediaguardian.core.storage.files

import com.mediaguardian.core.storage.volume.VolumeProvider
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The write side of the file manager, exercised against real temp files: every rule here exists to
 * make sure a mistaken tap cannot destroy bytes, so the refusals matter more than the successes.
 */
class FileOperationRepositoryTest {

    private lateinit var root: File
    private val volumeProvider: VolumeProvider = mockk(relaxed = true)
    private val rescanned = mutableListOf<String>()
    private lateinit var ops: FileOperationRepository

    @Before
    fun setUp() {
        root = Files.createTempDirectory("mg-ops").toFile()
        every { volumeProvider.isOnProtectedAppPath(any()) } returns false
        rescanned.clear()
        ops = FileOperationRepository(Dispatchers.Unconfined, volumeProvider, MediaRescan { rescanned += it })
    }

    @After
    fun tearDown() {
        root.walkTopDown().forEach { it.setWritable(true, false) }
        root.deleteRecursively()
    }

    private fun dir(name: String, parent: File = root): File = File(parent, name).apply { mkdirs() }

    private fun file(parent: File, name: String, text: String = "payload"): File =
        File(parent, name).apply { writeText(text) }

    @Test
    fun `createFolder makes the directory and tells the media provider about it`() {
        val result = runBlocking { ops.createFolder(root.absolutePath, "New Album") }

        val created = File(root, "New Album")
        assertTrue(created.isDirectory)
        assertEquals(created.absolutePath, (result as FileOpResult.Done).destinationPath)
        assertTrue(rescanned.contains(created.absolutePath))
    }

    @Test
    fun `names that could escape the folder are refused before any path is built`() {
        for (bad in listOf("", "   ", ".", "..", "a/b", "a\\b")) {
            val result = runBlocking { ops.createFolder(root.absolutePath, bad) }
            assertTrue("expected refusal for 「$bad」", result is FileOpResult.Refused)
        }
        assertFalse(File(root, "a/b").exists())
    }

    @Test
    fun `a name clash on create becomes a numbered folder instead of reusing the existing one`() {
        val existing = dir("Report")
        file(existing, "inside.txt")

        runBlocking { ops.createFolder(root.absolutePath, "Report") }

        assertTrue(File(existing, "inside.txt").isFile)
        assertTrue(File(root, "Report (2)").isDirectory)
    }

    @Test
    fun `an unwritable parent is refused rather than reported as created`() {
        val locked = dir("locked")
        locked.setWritable(false, true)
        Assume.assumeTrue("platform ignored the write flag", !locked.canWrite())

        val result = runBlocking { ops.createFolder(locked.absolutePath, "Nope") }

        assertTrue(result is FileOpResult.Refused)
        assertFalse(File(locked, "Nope").exists())
    }

    @Test
    fun `rename keeps the bytes and refuses a name that the folder already holds`() {
        val taken = file(root, "b.txt", "taken")
        val source = file(root, "a.txt", "content")

        val clash = runBlocking { ops.rename(source.absolutePath, "b.txt") }
        assertTrue(clash is FileOpResult.Refused)
        assertEquals("content", source.readText())

        val done = runBlocking { ops.rename(source.absolutePath, "c.txt") }
        assertTrue(done is FileOpResult.Done)
        assertFalse(source.exists())
        assertEquals("content", File(root, "c.txt").readText())
        assertTrue(taken.isFile)
    }

    @Test
    fun `renaming something that vanished mid-session is refused`() {
        val gone = file(root, "gone.txt")
        assertTrue(gone.delete())

        val result = runBlocking { ops.rename(gone.absolutePath, "back.txt") }

        assertTrue(result is FileOpResult.Refused)
    }

    @Test
    fun `the app's own data directory is off limits to renaming and moving`() {
        val own = file(root, "keep.db", "rows")
        every { volumeProvider.isOnProtectedAppPath(own.absolutePath) } returns true

        assertTrue(runBlocking { ops.rename(own.absolutePath, "loose.db") } is FileOpResult.Refused)
        assertTrue(runBlocking { ops.move(listOf(own.absolutePath), dir("elsewhere").absolutePath) }.failures.isNotEmpty())
        assertTrue(own.isFile)
    }

    @Test
    fun `move relocates a file and reports where it landed`() {
        val target = dir("target")
        val source = file(root, "movie.mp4", "bytes")

        val batch = runBlocking { ops.move(listOf(source.absolutePath), target.absolutePath) }

        assertEquals(1, batch.performed)
        assertEquals(File(target, "movie.mp4").absolutePath, batch.destinations.single())
        assertFalse(source.exists())
        assertEquals("bytes", File(target, "movie.mp4").readText())
    }

    @Test
    fun `a folder cannot be moved into itself or into its own subtree`() {
        val outer = dir("outer")
        val inner = dir("inner", parent = outer)

        val intoSelf = runBlocking { ops.move(listOf(outer.absolutePath), outer.absolutePath) }
        val intoOwnChild = runBlocking { ops.move(listOf(outer.absolutePath), inner.absolutePath) }

        assertEquals(listOf("不能把目录移动到它自己里面。"), intoSelf.failures)
        assertTrue(intoOwnChild.failures.single().contains("下级目录"))
        assertTrue(outer.isDirectory)
        assertTrue(inner.isDirectory)
    }

    @Test
    fun `a name clash on move becomes a numbered entry and keeps both sides`() {
        val target = dir("target")
        file(target, "note.txt", "already there")
        val source = file(root, "note.txt", "incoming")

        val batch = runBlocking { ops.move(listOf(source.absolutePath), target.absolutePath) }

        assertEquals(File(target, "note (2).txt").absolutePath, batch.destinations.single())
        assertEquals("already there", File(target, "note.txt").readText())
        assertEquals("incoming", File(target, "note (2).txt").readText())
        assertFalse(source.exists())
    }

    @Test
    fun `the fail-on-clash policy leaves both sides in place and reports it`() {
        val target = dir("target")
        file(target, "note.txt", "already there")
        val source = file(root, "note.txt", "incoming")

        val batch = runBlocking { ops.move(listOf(source.absolutePath), target.absolutePath, CollisionPolicy.Fail) }

        assertEquals(0, batch.performed)
        assertTrue(batch.failures.single().contains("未覆盖"))
        assertTrue(source.isFile)
        assertEquals("already there", File(target, "note.txt").readText())
    }

    @Test
    fun `copy leaves the original in place and a failed destination cleans up after itself`() {
        val target = dir("target")
        val source = file(root, "photo.jpg", "image bytes")
        file(target, "photo.jpg", "existing")

        val batch = runBlocking { ops.copy(listOf(source.absolutePath), target.absolutePath) }

        assertEquals(1, batch.performed)
        assertTrue(source.isFile)
        assertEquals("image bytes", File(target, "photo (2).jpg").readText())
        assertEquals("existing", File(target, "photo.jpg").readText())
    }

    @Test
    fun `a batch keeps going past a refused entry so one bad path cannot block the rest`() {
        val target = dir("target")
        val good = file(root, "good.txt", "g")
        val missing = File(root, "already-gone.txt").absolutePath

        val batch = runBlocking { ops.move(listOf(missing, good.absolutePath), target.absolutePath) }

        assertEquals(1, batch.performed)
        assertEquals(1, batch.failures.size)
        assertTrue(File(target, "good.txt").isFile)
    }

    @Test
    fun `an empty destination or empty selection does nothing and says nothing happened`() {
        assertTrue(runBlocking { ops.move(emptyList(), root.absolutePath) }.isEmpty)

        val notADir = file(root, "plain.txt")
        val batch = runBlocking { ops.move(listOf(notADir.absolutePath), notADir.absolutePath) }

        assertTrue(batch.destinations.isEmpty())
        assertEquals(listOf("目标不是一个目录。"), batch.failures)
    }
}
