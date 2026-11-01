package com.mediaguardian.core.storage.scan

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanProgress
import com.mediaguardian.core.common.model.ScanSummary
import com.mediaguardian.core.common.util.PathUtils
import com.mediaguardian.core.storage.di.ScanDispatcher
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Recursive volume walk, the Android counterpart of WizTree reading the NTFS `$MFT`.
 *
 * Two properties matter more than raw speed here:
 *  - no recursion. A deep tree would blow the stack, so the frontier is an explicit deque.
 *  - directory sizes roll up as files are seen. The alternative (a second pass over every node)
 *    would need the whole index resident, which is not affordable at a few million entries.
 */
@Singleton
class FileSystemScanEngine @Inject constructor(
    @ScanDispatcher private val scanDispatcher: CoroutineDispatcher,
    private val mimeTypes: PathMimeType,
) : ScanEngine {

    override val supportedMode: AccessMode get() = AccessMode.WHOLE_VOLUME

    private class DirRecord(
        val id: Long,
        val parentId: Long?,
        val name: String,
        val path: String,
        val depth: Int,
        val lastModifiedMillis: Long,
    ) {
        var descendantBytes: Long = 0
        var descendantFiles: Long = 0
    }

    private class Frame(val path: String, val dir: File, val depth: Int)

    override fun scan(request: ScanRequest): Flow<ScanEvent> = flow {
        val root = File(request.rootPath)
        if (!root.isDirectory) {
            emit(ScanEvent.Failed("根目录不可读：${request.rootPath}"))
            return@flow
        }

        val startedAt = System.currentTimeMillis()
        val records = LinkedHashMap<String, DirRecord>()
        // Directories whose roll-up changed since the last LiveDirs tick; identity-set so a hot
        // folder touched by thousands of files costs one entry, not thousands.
        val dirtyDirs = LinkedHashSet<DirRecord>()
        var livePending = 0
        val rootRecord = DirRecord(ROOT_NODE_ID, null, root.name.ifEmpty { root.path }, root.absolutePath, 0, root.lastModified())
        records[rootRecord.path] = rootRecord
        dirtyDirs += rootRecord

        val frontier = ArrayDeque<Frame>()
        frontier.addLast(Frame(rootRecord.path, root, 0))

        var nextId = 1L
        var fileCount = 0L
        var dirCount = 1L
        var totalBytes = 0L
        var emitted = 0
        val batch = ArrayList<FileEntry>(MediaGuardianConfig.INDEX_BATCH_SIZE)

        while (frontier.isNotEmpty()) {
            val frame = frontier.removeFirst()
            val parentRecord = records[frame.path] ?: continue
            if (frame.depth >= request.maxDepth) continue

            val children = frame.dir.listFiles() // null: permission denied or volume unmounted mid-scan
            if (children == null) continue

            for (child in children) {
                val childPath = child.absolutePath
                if (isSkipped(childPath, request)) continue

                if (child.isDirectory) {
                    val record = DirRecord(nextId++, parentRecord.id, child.name, childPath, frame.depth + 1, child.lastModified())
                    records[childPath] = record
                    dirtyDirs += record
                    dirCount++
                    frontier.addLast(Frame(childPath, child, frame.depth + 1))
                } else {
                    val size = if (child.canRead()) child.length() else 0L
                    fileCount++
                    totalBytes += size
                    if (size >= request.minSizeBytesToIndex) {
                        batch += FileEntry(
                            id = nextId++,
                            parentId = parentRecord.id,
                            name = child.name,
                            path = childPath,
                            sizeBytes = size,
                            isDirectory = false,
                            lastModifiedMillis = child.lastModified(),
                            depth = frame.depth + 1,
                            mimeType = mimeTypeOf(childPath),
                        )
                    }
                    rollUp(records, dirtyDirs, childPath, size)
                    livePending++
                }
            }

            if (batch.size >= MediaGuardianConfig.INDEX_BATCH_SIZE) {
                emit(ScanEvent.Entries(batch.toList()))
                batch.clear()
                emitted = 0
            }

            emitted += children.size
            if (livePending >= request.liveDirsEveryFiles && dirtyDirs.isNotEmpty()) {
                emit(ScanEvent.LiveDirs(dirtyDirs.map { it.liveSnapshot() }))
                dirtyDirs.clear()
                livePending = 0
            }
            if (emitted >= MediaGuardianConfig.PROGRESS_EVERY_ENTRIES) {
                emitted = 0
                emit(
                    ScanEvent.Progress(
                        ScanProgress(
                            visitedFiles = fileCount,
                            visitedDirectories = dirCount,
                            scannedBytes = totalBytes,
                            currentPath = frame.path,
                            startedAtMillis = startedAt,
                        ),
                    ),
                )
            }
        }

        if (batch.isNotEmpty()) {
            emit(ScanEvent.Entries(batch.toList()))
            batch.clear()
        }
        if (dirtyDirs.isNotEmpty()) {
            emit(ScanEvent.LiveDirs(dirtyDirs.map { it.liveSnapshot() }))
            dirtyDirs.clear()
        }

        // Deep end first so a parent's row is written after its children have rolled into it.
        val dirEntries = records.values.sortedByDescending { it.depth }.map { record ->
            FileEntry(
                id = record.id,
                parentId = record.parentId,
                name = record.name,
                path = record.path,
                sizeBytes = record.descendantBytes,
                isDirectory = true,
                lastModifiedMillis = record.lastModifiedMillis,
                depth = record.depth,
            )
        }
        dirEntries.chunked(MediaGuardianConfig.INDEX_BATCH_SIZE).forEach { emit(ScanEvent.Entries(it)) }

        emit(
            ScanEvent.Completed(
                ScanSummary(
                    snapshotId = UNASSIGNED_SNAPSHOT_ID,
                    rootPath = rootRecord.path,
                    mode = supportedMode,
                    totalBytes = totalBytes,
                    fileCount = fileCount,
                    directoryCount = dirCount,
                    finishedAtMillis = System.currentTimeMillis(),
                ),
            ),
        )
    }.flowOn(scanDispatcher)

    /**
     * Add one file's bytes to every ancestor folder. Bounded by [ScanRequest.maxDepth], so the
     * per-file cost is a handful of hash lookups rather than a tree traversal.
     */
    private fun rollUp(records: Map<String, DirRecord>, dirty: MutableSet<DirRecord>, filePath: String, size: Long) {
        var ancestor = PathUtils.parent(filePath) ?: return
        while (true) {
            val record = records[ancestor] ?: break
            record.descendantBytes += size
            record.descendantFiles++
            // LinkedHashSet.add is O(1) and keeps first-discovery order, so only the chain's tail
            // pays a hash on already-dirty ancestors.
            dirty += record
            ancestor = PathUtils.parent(ancestor) ?: break
        }
    }

    /** The live roll-up of this dir so far; the authoritative row is written after the walk. */
    private fun DirRecord.liveSnapshot(): FileEntry = FileEntry(
        id = id,
        parentId = parentId,
        name = name,
        path = path,
        sizeBytes = descendantBytes,
        isDirectory = true,
        lastModifiedMillis = lastModifiedMillis,
        depth = depth,
    )

    private fun isSkipped(path: String, request: ScanRequest): Boolean {
        if (MediaGuardianConfig.isReservedPath(path)) return true
        if (!request.includeAppSpecificDirs && (path.contains("/Android/data") || path.contains("/Android/obb"))) {
            return true
        }
        return false
    }

    private fun mimeTypeOf(path: String): String? = mimeTypes.of(path)
}
