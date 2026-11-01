package com.mediaguardian.core.storage.scan

import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * The live half of the walk: `LiveDirs` must reach the collector *before* `Completed`, which is the
 * whole point of the event (Room cannot deliver a directory until the scan is over). Sizes are read
 * straight off the temp files, so an assertion that drifts from the engine's roll-up is a real bug
 * rather than a tautology.
 */
class FileSystemScanEngineLiveTest {

    private val engine = FileSystemScanEngine(Dispatchers.Unconfined, PathMimeType { null })

    private fun tempTree(): File {
        val root = File(newTempRoot(), "live")
        root.mkdirs()
        write(File(root, "alpha/big.bin"), 3_000)
        write(File(root, "alpha/small.txt"), 700)
        write(File(root, "beta/nested/deep.bin"), 5_000)
        write(File(root, "loose.mp4"), 111)
        return root
    }

    private fun write(file: File, size: Int) {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(size) { (it % 251).toByte() })
    }

    private fun newTempRoot(): File = kotlin.io.path.createTempDirectory("mg-live-scan").toFile()

    private fun run(root: File, every: Int): List<ScanEvent> = runBlocking {
        engine.scan(
            ScanRequest(
                rootPath = root.absolutePath,
                mode = AccessMode.WHOLE_VOLUME,
                liveDirsEveryFiles = every,
            ),
        ).toList()
    }

    private fun List<ScanEvent>.liveTicks(): List<FileEntry> =
        filterIsInstance<ScanEvent.LiveDirs>().flatMap { it.dirs }

    /**
     * The engine rolls a file's bytes up by walking `PathUtils.parent` over `/`-separated paths,
     * which is what Android hands it. A Windows JVM gives `File.absolutePath` backslashes, so every
     * ancestor lookup misses and the roll-ups stay at zero — an environment limitation, not a bug to
     * assert. Same reasoning as `DeletionPolicyTest`'s skipped branch; these run on Linux CI.
     */
    private fun assumePosixRollUp() {
        Assume.assumeTrue("roll-up needs POSIX separators", File.separatorChar == '/')
    }

    @Test
    fun `live dirs arrive while the walk is still running`() {
        val root = tempTree()
        val expectedBytes = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
        val events = run(root, every = 1)

        val completedAt = events.indexOfFirst { it is ScanEvent.Completed }
        val firstLiveAt = events.indexOfFirst { it is ScanEvent.LiveDirs }

        assertTrue("expected at least one LiveDirs tick, got ${events.map { it::class.simpleName }}", firstLiveAt >= 0)
        assertTrue("LiveDirs must precede Completed or the treemap can only paint after the scan", firstLiveAt < completedAt)
    }

    @Test
    fun `every tick carries directory rows only`() {
        val ticks = run(tempTree(), every = 1).liveTicks()
        assertTrue("no ticks emitted", ticks.isNotEmpty())
        assertTrue(ticks.all { it.isDirectory })
    }

    @Test
    fun `last tick reports the full roll-up of each directory`() {
        assumePosixRollUp()
        val root = tempTree()
        val events = run(root, every = 1)
        val byPath = events.liveTicks().associateBy { it.path }

        val alpha = byPath.getValue(File(root, "alpha").absolutePath)
        assertEquals(3_700L, alpha.sizeBytes)

        val beta = byPath.getValue(File(root, "beta").absolutePath)
        assertEquals(5_000L, beta.sizeBytes)

        // Nested dirs roll their bytes up into the ancestor chain, so the root equals the summary.
        val rootRecord = byPath.getValue(root.absolutePath)
        assertEquals(8_811L, rootRecord.sizeBytes)
        val summary = events.filterIsInstance<ScanEvent.Completed>().single().summary
        assertEquals(summary.totalBytes, rootRecord.sizeBytes)
    }

    @Test
    fun `children point at the parent the walk discovered`() {
        val root = tempTree()
        val byPath = run(root, every = 200).liveTicks().associateBy { it.path }
        val nested = byPath.getValue(File(root, "beta/nested").absolutePath)
        val beta = byPath.getValue(File(root, "beta").absolutePath)

        assertEquals(beta.id, nested.parentId)
        assertNull("the walk root has no parent inside the scan", byPath.getValue(root.absolutePath).parentId)
    }

    @Test
    fun `a slow cadence still flushes the remaining directories before completion`() {
        assumePosixRollUp()
        val events = run(tempTree(), every = 10_000)
        val ticks = events.liveTicks()
        val completedAt = events.indexOfFirst { it is ScanEvent.Completed }
        val lastLiveAt = events.indexOfLast { it is ScanEvent.LiveDirs }

        assertTrue("expected the trailing tick, got ${ticks.size}", ticks.isNotEmpty())
        assertTrue("trailing LiveDirs came after Completed", lastLiveAt < completedAt)
        assertTrue(ticks.any { it.isDirectory && it.sizeBytes == 8_811L })
    }
}
