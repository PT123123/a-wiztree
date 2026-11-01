package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanSummary
import com.mediaguardian.core.data.db.FileNodeDao
import com.mediaguardian.core.data.db.MediaGuardianDatabase
import com.mediaguardian.core.data.db.ScanRunDao
import com.mediaguardian.core.data.db.ScanRunEntity
import com.mediaguardian.core.data.mapper.toEntity
import com.mediaguardian.core.data.mapper.toDomain
import com.mediaguardian.core.storage.di.IoDispatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Owns the persisted filesystem index. Everything above it — the treemap, the size-sorted list,
 * the delete flow — reads through here so the snapshot semantics stay in one place.
 */
@Singleton
class FileIndexRepository @Inject constructor(
    private val fileNodeDao: FileNodeDao,
    private val scanRunDao: ScanRunDao,
    @IoDispatcher private val io: CoroutineDispatcher,
) {

    /**
     * A run row exists from the first batch onwards, so a scan killed halfway still leaves an
     * index that is queryable and visibly marked partial.
     */
    suspend fun startRun(rootPath: String, mode: AccessMode, startedAtMillis: Long): Long =
        withContext(io) {
            scanRunDao.insert(
                ScanRunEntity(
                    rootPath = rootPath,
                    mode = mode.name,
                    totalBytes = 0,
                    fileCount = 0,
                    directoryCount = 0,
                    startedAtMillis = startedAtMillis,
                    finishedAtMillis = startedAtMillis,
                    partial = true,
                ),
            )
        }

    suspend fun append(snapshotId: Long, entries: List<FileEntry>) = withContext(io) {
        fileNodeDao.insertAll(entries.map { it.toEntity(snapshotId) })
    }

    suspend fun complete(runId: Long, summary: ScanSummary, partial: Boolean) = withContext(io) {
        scanRunDao.finish(
            runId = runId,
            rootPath = summary.rootPath,
            mode = summary.mode.name,
            totalBytes = summary.totalBytes,
            fileCount = summary.fileCount,
            directoryCount = summary.directoryCount,
            finishedAtMillis = summary.finishedAtMillis,
            partial = partial,
        )
        pruneSnapshots()
    }

    suspend fun latestRun(): ScanRunEntity? = withContext(io) { scanRunDao.latest() }

    /**
     * Newest finished scan whose root is an ancestor of [path] (or the path itself). Used to hand
     * a live drill position to the Explorer while the current walk is not indexed yet. The LIKE
     * prefix narrows the query; the slash check rejects sibling volumes that share a name prefix.
     */
    suspend fun latestFinishedRunForPath(path: String): ScanRunEntity? = withContext(io) {
        if (path.isEmpty()) return@withContext null
        scanRunDao.finishedNewestFirst(RECENT_RUNS_SCAN).firstOrNull { run ->
            val root = run.rootPath.trimEnd('/')
            path == root || path.startsWith("$root/")
        }
    }

    suspend fun nodeByPath(snapshotId: Long, path: String): FileEntry? = withContext(io) {
        fileNodeDao.byPath(snapshotId, path)?.toDomain()
    }

    suspend fun childrenOf(snapshotId: Long, parentId: Long?, limit: Int = DEFAULT_CHILD_LIMIT): List<FileEntry> =
        withContext(io) { fileNodeDao.children(snapshotId, parentId, limit).map { it.toDomain() } }

    suspend fun largestFiles(snapshotId: Long, limit: Int = 200): List<FileEntry> =
        withContext(io) { fileNodeDao.largestFiles(snapshotId, limit).map { it.toDomain() } }

    suspend fun search(snapshotId: Long, query: String, limit: Int = 100): List<FileEntry> =
        withContext(io) { fileNodeDao.search(snapshotId, query, limit).map { it.toDomain() } }

    suspend fun entryCount(snapshotId: Long): Int = withContext(io) { fileNodeDao.count(snapshotId) }

    /**
     * Drops a node and walks the stored parent links to correct every ancestor roll-up. Without
     * this the treemap would keep showing bytes that no longer exist until the next full scan.
     */
    suspend fun forgetEntry(snapshotId: Long, path: String): Long = withContext(io) {
        val node = fileNodeDao.byPath(snapshotId, path) ?: return@withContext 0L
        val ancestors = mutableListOf<String>()
        var cursorId = node.parentId
        while (cursorId != null) {
            val parent = fileNodeDao.node(snapshotId, cursorId) ?: break
            ancestors += parent.path
            cursorId = parent.parentId
        }

        fileNodeDao.subtractFromAncestors(snapshotId, ancestors, node.sizeBytes)
        fileNodeDao.deleteByPath(snapshotId, path)
        node.sizeBytes
    }

    private suspend fun pruneSnapshots() {
        val stale = scanRunDao.staleIds(MediaGuardianDatabase.KEEP_SNAPSHOTS)
        if (stale.isEmpty()) return
        fileNodeDao.deleteForSnapshots(stale)
        scanRunDao.delete(stale)
    }

    companion object {
        /** A folder with more direct children than this is a listing problem, not a treemap one. */
        const val DEFAULT_CHILD_LIMIT = 400

        /** Cancelled runs never get pruned, so the ancestor lookup bounds its own scan. */
        private const val RECENT_RUNS_SCAN = 50
    }
}
