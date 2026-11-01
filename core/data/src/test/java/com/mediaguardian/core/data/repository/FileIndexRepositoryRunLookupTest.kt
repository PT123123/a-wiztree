package com.mediaguardian.core.data.repository

import com.mediaguardian.core.data.db.FileNodeDao
import com.mediaguardian.core.data.db.ScanRunDao
import com.mediaguardian.core.data.db.ScanRunEntity
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The ancestor lookup behind "在文件管理中打开" on the live page: only a finished run whose root
 * really contains the drilled folder may be handed to the Explorer, and sibling volumes that merely
 * share a name prefix (`/sdcard` vs `/sdcard2`) must never match.
 */
class FileIndexRepositoryRunLookupTest {

    private val scanRunDao = mockk<ScanRunDao>()
    private val repo = FileIndexRepository(mockk<FileNodeDao>(), scanRunDao, kotlinx.coroutines.Dispatchers.IO)

    private fun run(id: Long, root: String) = ScanRunEntity(
        id = id,
        rootPath = root,
        mode = "WHOLE_VOLUME",
        totalBytes = 0L,
        fileCount = 0L,
        directoryCount = 0L,
        startedAtMillis = 1,
        finishedAtMillis = 2,
        partial = false,
    )

    @Test
    fun `the newest finished run containing the path wins`() = runTest {
        coEvery { scanRunDao.finishedNewestFirst(any()) } returns
            listOf(run(9L, "/storage/emulated/0/DCIM"), run(5L, "/storage/emulated/0"))

        assertEquals(9L, repo.latestFinishedRunForPath("/storage/emulated/0/DCIM/Camera")?.id)
    }

    @Test
    fun `a sibling volume sharing only a name prefix is rejected`() = runTest {
        coEvery { scanRunDao.finishedNewestFirst(any()) } returns listOf(run(9L, "/sdcard"))

        assertNull(repo.latestFinishedRunForPath("/sdcard2/Download"))
    }

    @Test
    fun `an empty path never resolves to a snapshot`() = runTest {
        assertNull(repo.latestFinishedRunForPath(""))
    }
}
