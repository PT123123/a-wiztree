package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.PathUtils
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * View of the live tree. [revision] is the only thing the UI has to watch: it changes whenever a
 * roll-up grew, so a treemap can recompute exactly once per tick instead of polling.
 */
data class LiveTreeSnapshot(
    val revision: Long = 0L,
    val running: Boolean = false,
    val done: Boolean = false,
    val mode: AccessMode = AccessMode.NONE,
    val rootPath: String = "",
    val dirCount: Int = 0,
)

/**
 * The in-memory twin of the Room index, fed by the `ScanEvent.LiveDirs` ticks a walk emits while it
 * is still running. Room only learns a directory once its whole subtree has been rolled up, so
 * without this tree the treemap has nothing to draw until the scan is over. ADR-0004.
 *
 * Nodes are keyed by path rather than by the engine's row ids: the live stream only guarantees path
 * uniqueness, and a path is also what the UI drills by. Missing ancestors are materialised as
 * zero-byte placeholders so no node can become an unreachable orphan.
 *
 * Every method is `@Synchronized` — the collector writes from the scan scope while the UI reads on
 * the main thread immediately after a [revision] bump.
 */
@Singleton
class LiveTreeRepository @Inject constructor() {

    private val dirs = HashMap<String, FileEntry>()
    private val childPaths = HashMap<String, MutableSet<String>>()
    private val ids = HashMap<String, Long>()
    private var nextId = 1L
    private var rootPath = ""

    private val _snapshot = MutableStateFlow(LiveTreeSnapshot())
    val snapshot: StateFlow<LiveTreeSnapshot> = _snapshot.asStateFlow()

    @Synchronized
    fun begin(runRoot: String, mode: AccessMode) {
        rootPath = runRoot.trimEnd('/').ifEmpty { runRoot }
        dirs.clear()
        childPaths.clear()
        ids.clear()
        nextId = 1L
        _snapshot.value = LiveTreeSnapshot(
            revision = _snapshot.value.revision + 1,
            running = true,
            mode = mode,
            rootPath = rootPath,
        )
        // MediaStore never reports the volume root itself, and the UI drills from it.
        dirs[rootPath] = FileEntry(
            id = idFor(rootPath),
            parentId = null,
            name = PathUtils.name(rootPath),
            path = rootPath,
            sizeBytes = 0L,
            isDirectory = true,
            lastModifiedMillis = 0L,
            depth = 0,
        )
    }

    /** Applies one tick; [FileEntry.sizeBytes] is this directory's descendant total so far. */
    @Synchronized
    fun merge(nodes: List<FileEntry>) {
        if (nodes.isEmpty() || rootPath.isEmpty()) return
        for (node in nodes) upsert(node)
        publish()
    }

    @Synchronized
    fun finish() {
        if (!_snapshot.value.running) return
        publish()
        _snapshot.value = _snapshot.value.copy(revision = _snapshot.value.revision + 1, running = false, done = true)
    }

    /** Direct children of [path], largest first; empty while the walk has not reached this folder. */
    @Synchronized
    fun childrenOf(path: String): List<FileEntry> =
        childPaths[normalize(path)]?.mapNotNull { dirs[it] }?.sortedByDescending { it.sizeBytes } ?: emptyList()

    @Synchronized
    fun nodeAt(path: String): FileEntry? = dirs[normalize(path)]

    /** Root first. Stops at the walk root, so the breadcrumb never shows folders outside the scan. */
    @Synchronized
    fun breadcrumbOf(path: String): List<FileEntry> {
        val chain = ArrayList<FileEntry>()
        var cursor: String? = normalize(path)
        var guard = 0
        while (cursor != null && guard++ < MAX_BREADCRUMB) {
            dirs[cursor]?.let { chain += it }
            cursor = if (cursor == rootPath) null else PathUtils.parent(cursor)
        }
        return chain.asReversed()
    }

    private fun upsert(node: FileEntry) {
        val path = normalize(node.path)
        val parent = parentWithinRoot(path)
        if (parent != null) ensurePlaceholder(parent)

        val known = dirs[path]
        if (known == null) {
            dirs[path] = node.copy(id = idFor(path), path = path, parentId = parent?.let { idFor(it) })
            childPaths.getOrPut(parent ?: ROOT_BUCKET) { HashSet() } += path
        } else if (known.sizeBytes != node.sizeBytes) {
            dirs[path] = known.copy(sizeBytes = node.sizeBytes)
        }
    }

    /** Fills ancestors the tick did not carry (MediaStore reports buckets, not the folders above them). */
    private fun ensurePlaceholder(path: String) {
        if (dirs.containsKey(path)) return
        val parent = parentWithinRoot(path)
        if (parent != null) ensurePlaceholder(parent)
        dirs[path] = FileEntry(
            id = idFor(path),
            parentId = parent?.let { idFor(it) },
            name = PathUtils.name(path),
            path = path,
            sizeBytes = 0L,
            isDirectory = true,
            lastModifiedMillis = 0L,
            depth = 0,
        )
        childPaths.getOrPut(parent ?: ROOT_BUCKET) { HashSet() } += path
    }

    /** Parent path, or null at the walk root; anything above the root is out of scope. */
    private fun parentWithinRoot(path: String): String? {
        val parent = PathUtils.parent(path) ?: return null
        return if (parent == rootPath || PathUtils.isUnder(rootPath, parent)) parent else null
    }

    private fun idFor(path: String): Long = ids.getOrPut(path) { nextId++ }

    private fun publish() {
        _snapshot.value = _snapshot.value.copy(revision = _snapshot.value.revision + 1, dirCount = dirs.size)
    }

    private fun normalize(path: String): String = path.trimEnd('/').ifEmpty { "/" }

    private companion object {
        /** Bucket key for the walk root itself, which has no parent inside the scan. */
        const val ROOT_BUCKET = ""
        const val MAX_BREADCRUMB = 64
    }
}
