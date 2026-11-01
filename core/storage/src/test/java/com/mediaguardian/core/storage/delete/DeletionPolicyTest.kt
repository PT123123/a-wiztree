package com.mediaguardian.core.storage.delete

import android.content.Context
import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.storage.permission.StorageAccessManager
import com.mediaguardian.core.storage.volume.VolumeProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The policy is a rule table over the filesystem, so these tests drive it with real temp files and a
 * mocked `Context`. `systemTrashAvailable()` reads the API level, which a JVM unit test reports as 0,
 * so the provider branch is exercised through a spy instead of a real R runtime.
 */
class DeletionPolicyTest {

    private lateinit var tempRoot: File
    private lateinit var filesDir: File
    private lateinit var context: Context
    private val accessManager: StorageAccessManager = mockk(relaxed = true)
    private val volumeProvider: VolumeProvider = mockk(relaxed = true)
    private lateinit var policy: DeletionPolicy

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("mg-deletion").toFile()
        filesDir = dir("app-data")
        context = mockk(relaxed = true)
        every { context.filesDir } returns filesDir
        every { volumeProvider.isOnProtectedAppPath(any()) } returns false
        policy = DeletionPolicy(context, accessManager, volumeProvider)
    }

    @After
    fun tearDown() {
        tempRoot.walkTopDown().forEach { it.setWritable(true, false) }
        tempRoot.deleteRecursively()
    }

    private fun dir(name: String): File = File(tempRoot, name).apply { mkdirs() }

    /** A real file inside a parent the caller can lock, list or hand to the policy. */
    private fun fileIn(parent: File, name: String): File = File(parent, name).apply { writeText("payload") }

    @Test
    fun `the app's own data directory is refused before anything else is considered`() {
        val own = fileIn(dir("own"), "keep.db")
        every { volumeProvider.isOnProtectedAppPath(own.absolutePath) } returns true

        val decision = policy.decide(own.absolutePath, isDirectory = false, sizeBytes = 10L)

        assertTrue(decision is DeletionDecision.Refused)
        assertTrue((decision as DeletionDecision.Refused).reason.contains("应用自身"))
    }

    @Test
    fun `reserved paths are skipped even when the file really exists`() {
        // The guard matches the provider's forward-slash separator, so the fixture is spelled that way
        // even where the host filesystem would also accept backslashes.
        val unixRoot = tempRoot.absolutePath.replace('\\', '/')
        val preserved = "$unixRoot/proc/self-mem"
        File("$unixRoot/proc").mkdirs()
        File(preserved).writeText("bytes")
        // Control: the fragment guard is what fires here, not the existence check below it.
        assertTrue(preserved.contains("/proc") && File(preserved).exists())

        val decision = policy.decide(preserved, isDirectory = false, sizeBytes = 10L)

        assertTrue(decision is DeletionDecision.Refused)
        assertEquals("系统保留路径，已跳过。", (decision as DeletionDecision.Refused).reason)
    }

    @Test
    fun `a folder whose name only starts with a reserved one is still deletable`() {
        val unixRoot = tempRoot.absolutePath.replace('\\', '/')
        val ordinary = "$unixRoot/process/notes.txt"
        File("$unixRoot/process").mkdirs()
        File(ordinary).writeText("bytes")
        // Control: the same string carries the substring the naive guard used to match.
        assertTrue(ordinary.contains("/proc") && File(ordinary).exists())

        val decision = policy.decide(ordinary, isDirectory = false, sizeBytes = 2_000L)

        assertTrue(decision is DeletionDecision.StagedMove)
    }

    @Test
    fun `a file that vanished since the scan is refused rather than half-trashed`() {
        val gone = File(tempRoot, "already-deleted.jpg")
        assertFalse(gone.exists())

        val decision = policy.decide(gone.path, isDirectory = false, sizeBytes = 10L)

        assertTrue(decision is DeletionDecision.Refused)
        assertTrue((decision as DeletionDecision.Refused).reason.contains("不存在"))
    }

    @Test
    fun `an unwritable parent needs all-files access to become a hard delete`() {
        val locked = dir("locked")
        val target = fileIn(locked, "movie.mp4")
        val flipped = locked.setWritable(false, false) && !locked.canWrite()
        Assume.assumeTrue("this OS will not make the parent read-only", flipped)

        every { accessManager.hasAllFilesAccess() } returns false
        assertTrue(policy.decide(target.path, false, 10L) is DeletionDecision.Refused)

        every { accessManager.hasAllFilesAccess() } returns true
        val decision = policy.decide(target.path, isDirectory = false, sizeBytes = 10L)
        assertTrue(decision is DeletionDecision.HardDelete)
        locked.setWritable(true, false)
    }

    @Test
    fun `a writable file is staged under trash, run id, flattened path`() {
        val target = fileIn(dir("Camera"), "IMG_0001.jpg")

        val decision = policy.decide(
            path = target.path,
            isDirectory = false,
            sizeBytes = 2_000L,
            mediaStoreId = 44L,
        )

        val staged = (decision as DeletionDecision.StagedMove).stagingFile
        assertTrue(staged.absolutePath.startsWith(filesDir.absolutePath))
        assertTrue(staged.name.endsWith("IMG_0001.jpg"))
    }

    @Test
    fun `the staging name keeps the whole origin path so restore can rebuild it`() {
        val staged = policy.stagingFileFor("/storage/emulated/0/DCIM/Camera/IMG_0001.jpg", runId = 7L)

        assertEquals("storage_emulated_0_DCIM_Camera_IMG_0001.jpg", staged.name)
        assertEquals("7", staged.parentFile!!.name)
        assertEquals("trash", staged.parentFile!!.parentFile!!.name)
    }

    @Test
    fun `same-named files from different folders get different staging names`() {
        val first = policy.stagingFileFor("/storage/emulated/0/a/IMG_0001.jpg", runId = 7L)
        val second = policy.stagingFileFor("/storage/emulated/0/b/IMG_0001.jpg", runId = 7L)

        assertTrue(first.name != second.name)
        assertTrue(first.name.endsWith("IMG_0001.jpg") && second.name.endsWith("IMG_0001.jpg"))
    }

    @Test
    fun `a provider uri cannot escape the staging name as a separator`() {
        val staged = policy.stagingFileFor("content://media/external:44/IMG.jpg", runId = 1L)

        assertFalse(staged.name.contains(":"))
        assertFalse(staged.name.contains("/"))
    }

    @Test
    fun `a payload larger than the staging headroom is an honest hard delete`() {
        val target = fileIn(tempRoot, "huge.bin")

        val decision = policy.decide(target.path, isDirectory = false, sizeBytes = Long.MAX_VALUE)

        assertTrue(decision is DeletionDecision.HardDelete)
        assertTrue((decision as DeletionDecision.HardDelete).reason.contains("体积"))
    }

    @Test
    fun `retention is measured from the deletion timestamp`() {
        assertEquals(
            TimeUnit.DAYS.toMillis(MediaGuardianConfig.TRASH_RETENTION_DAYS),
            policy.retentionExpiry(1_000L) - 1_000L,
        )
    }

    @Test
    fun `on a runtime without a system trash a media row still falls back to staging`() {
        // SDK 0 here, and the dialog can also be refused on a single volume at runtime, so the
        // fallback every caller must survive is the staging move.
        assertFalse(policy.systemTrashAvailable())
        val target = fileIn(dir("Camera"), "IMG_0002.jpg")

        val decision = policy.decide(target.path, isDirectory = false, sizeBytes = 2_000L, mediaStoreId = 45L)

        assertTrue(decision is DeletionDecision.StagedMove)
    }

    @Test
    fun `a media row takes the provider trash when the runtime has one`() {
        val target = fileIn(dir("Camera"), "IMG_0003.jpg")
        val withTrash = spyk(policy)
        every { withTrash.systemTrashAvailable() } returns true

        // Control that the stub is what the branch sees.
        assertTrue(withTrash.systemTrashAvailable())

        val decision = withTrash.decide(target.path, isDirectory = false, sizeBytes = 2_000L, mediaStoreId = 46L)
        assertEquals(DeletionDecision.SystemTrash, decision)
    }

    @Test
    fun `a directory is never offered to the provider, only staged`() {
        val folder = dir("Camera")
        fileIn(folder, "IMG_0004.jpg")
        val withTrash = spyk(policy)
        every { withTrash.systemTrashAvailable() } returns true
        assertTrue(withTrash.systemTrashAvailable())

        val decision = withTrash.decide(folder.path, isDirectory = true, sizeBytes = 2_000L, mediaStoreId = 47L)

        assertTrue(decision is DeletionDecision.StagedMove)
    }
}
