package com.mediaguardian.core.storage.files

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.util.PathUtils
import com.mediaguardian.core.storage.di.IoDispatcher
import com.mediaguardian.core.storage.scan.PathMimeType
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Why a directory could not be listed — each case needs its own sentence in the UI. */
enum class ListingAccess {
    OK,

    /** The path is gone: never scanned, already deleted, or the volume was unmounted. */
    MISSING,

    /** A file was asked for as if it were a directory. */
    NOT_A_DIRECTORY,

    /** The directory exists but the app cannot read it (no all-files access, or enforced scope). */
    DENIED,
}

/**
 * One real directory read straight from the filesystem, as opposed to [
 * com.mediaguardian.core.data.repository.FileIndexRepository]'s snapshot of a past walk. A directory
 * carries `sizeBytes = 0`: unlike an indexed roll-up, its real content size is not known without
 * walking the subtree, and inventing a number here would put a fake cell in the treemap.
 */
data class DirectoryListing(
    val path: String = "",
    val entries: List<FileEntry> = emptyList(),
    val access: ListingAccess = ListingAccess.OK,
    val truncated: Boolean = false,
    val writable: Boolean = false,
)

/** Recursive total for one directory. [complete] is false when the walk hit its budget. */
data class DirectoryUsage(
    val bytes: Long = 0L,
    val files: Long = 0L,
    val directories: Long = 0L,
    val complete: Boolean = true,
)

/**
 * Reads the filesystem directly, so the file manager can show what is on disk *now* rather than what
 * a previous scan recorded. Listing stays one level deep on purpose: the whole-volume walk belongs to
 * the scan engine, and a folder's bytes are only summed when the user actually asks (see [usage]).
 */
@Singleton
class FileBrowserRepository @Inject constructor(
    @IoDispatcher private val io: CoroutineDispatcher,
    private val mimeTypes: PathMimeType,
) {

    suspend fun list(path: String, limit: Int = DEFAULT_CHILD_LIMIT): DirectoryListing = withContext(io) {
        val dir = File(path)
        when {
            path.isBlank() -> DirectoryListing(path, emptyList(), ListingAccess.MISSING)
            !dir.exists() -> DirectoryListing(path, emptyList(), ListingAccess.MISSING, writable = false)
            !dir.isDirectory -> DirectoryListing(path, emptyList(), ListingAccess.NOT_A_DIRECTORY)
            // `list()` returns null instead of throwing when reading is not permitted.
            dir.list() == null -> DirectoryListing(path, emptyList(), ListingAccess.DENIED, writable = dir.canWrite())
            else -> {
                val names = dir.list().orEmpty()
                    .filter { child -> !MediaGuardianConfig.isReservedPath(PathUtils.child(path, child)) }
                    .sortedWith(compareByDescending<String> { File(dir, it).isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it })
                val truncated = names.size > limit
                val entries = names.take(limit).mapIndexed { index, name ->
                    entryOf(File(dir, name), id = index.toLong(), depth = depthOf(path))
                }
                DirectoryListing(path, entries, ListingAccess.OK, truncated, dir.canWrite())
            }
        }
    }

    /** Stat one path, or null when it does not exist. */
    suspend fun entryAt(path: String): FileEntry? = withContext(io) {
        val file = File(path)
        if (!file.exists()) null else entryOf(file, id = 0L, depth = file.absolutePath.count { it == '/' })
    }

    /**
     * Sum of a directory's descendant bytes. Bounded by [budget] entries so a stray tap on the
     * whole storage cannot pin a core; the caller reports the total as partial when it runs out.
     */
    suspend fun usage(path: String, budget: Int = DEFAULT_USAGE_BUDGET): DirectoryUsage = withContext(io) {
        var bytes = 0L
        var files = 0L
        var directories = 0L
        var visited = 0
        var complete = true
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.addLast(File(path) to 0)
        while (stack.isNotEmpty()) {
            val (current, depth) = stack.removeLast()
            if (++visited > budget) {
                complete = false
                break
            }
            val children = if (current.isDirectory) guardedListFiles(current) else null
            if (children == null) {
                bytes += runCatching { current.length() }.getOrDefault(0L)
                files++
            } else {
                // The requested folder itself is not one of "its" subfolders.
                if (depth > 0) directories++
                children.forEach { stack.addLast(it to depth + 1) }
            }
        }
        DirectoryUsage(bytes, files, directories, complete)
    }

    /** `listFiles` reports a denied read as null rather than throwing. */
    private fun guardedListFiles(dir: File): List<File>? = runCatching { dir.listFiles()?.toList() }.getOrNull()

    private fun entryOf(file: File, id: Long, depth: Int): FileEntry {
        val isDirectory = file.isDirectory
        return FileEntry(
            id = id,
            parentId = null,
            name = file.name,
            path = file.absolutePath,
            // A directory's own on-disk size is bookkeeping, not content, so it is reported as 0.
            sizeBytes = if (isDirectory) 0L else runCatching { file.length() }.getOrDefault(0L),
            isDirectory = isDirectory,
            lastModifiedMillis = runCatching { file.lastModified() }.getOrDefault(0L),
            depth = depth,
            mimeType = if (isDirectory) null else mimeTypes.of(file.absolutePath),
        )
    }

    /** Depth of a child of [parentPath], so a listing never depends on the platform's separators. */
    private fun depthOf(parentPath: String): Int = parentPath.count { it == '/' } + 1

    companion object {
        /** Same reasoning as the indexed explorer: a huge folder is a listing problem, not a draw one. */
        const val DEFAULT_CHILD_LIMIT = 400

        /** Enough entries to total a very large album tree, but not the whole internal storage. */
        const val DEFAULT_USAGE_BUDGET = 60_000
    }
}
