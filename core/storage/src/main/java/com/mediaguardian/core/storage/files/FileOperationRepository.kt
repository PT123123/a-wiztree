package com.mediaguardian.core.storage.files

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.storage.di.IoDispatcher
import com.mediaguardian.core.storage.volume.VolumeProvider
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Outcome of a create/rename/move/copy request. There is no silent overwrite anywhere. */
sealed interface FileOpResult {
    /** Where the bytes ended up, so the caller can offer an undo or a jump. */
    data class Done(val destinationPath: String) : FileOpResult

    /** Nothing was touched. [reason] is written for the user, not for a log. */
    data class Refused(val reason: String) : FileOpResult
}

/** Batch outcome: what moved, what was refused, and whether the caller should rescan media. */
data class FileOpBatch(
    val destinations: List<String> = emptyList(),
    val failures: List<String> = emptyList(),
) {
    val performed: Int get() = destinations.size
    val isEmpty: Boolean get() = destinations.isEmpty() && failures.isEmpty()
}

/**
 * The write side of the file manager: mkdir, rename, move, copy. Deletion is deliberately absent —
 * bytes only ever leave through `TrashRepository` and the ADR-0003 policy, so this class must not
 * grow a "delete" that could bypass the recycle bin.
 *
 * Everything runs on [java.io.File] against the real filesystem, which needs all-files access on
 * Android 11+; without it the platform reports a non-writable parent and the request is refused
 * with a reason rather than throwing. `renameTo` fails across volumes, so a move falls back to
 * copy-then-delete, the same way [com.mediaguardian.core.storage.delete.TrashCoordinator] stages.
 */
@Singleton
class FileOperationRepository @Inject constructor(
    @IoDispatcher private val io: CoroutineDispatcher,
    private val volumeProvider: VolumeProvider,
    private val mediaRescan: MediaRescan,
) {

    suspend fun createFolder(parentPath: String, name: String): FileOpResult = withContext(io) {
        validate(name)?.let { return@withContext FileOpResult.Refused(it) }
        val parent = File(parentPath)
        guardWritableParent(parent)?.let { return@withContext FileOpResult.Refused(it) }
        val target = uniqueChild(parent, name)
        if (!target.mkdirs()) {
            return@withContext FileOpResult.Refused("无法创建「$name」，目标位置可能被系统保护。")
        }
        mediaRescan.rescan(listOf(target.absolutePath))
        FileOpResult.Done(target.absolutePath)
    }

    /** In-place rename: only the last segment changes, so the entry never leaves its folder. */
    suspend fun rename(path: String, newName: String): FileOpResult = withContext(io) {
        validate(newName)?.let { return@withContext FileOpResult.Refused(it) }
        val source = File(path)
        if (!source.exists()) return@withContext FileOpResult.Refused(goneMessage)
        guardProtected(source)?.let { return@withContext FileOpResult.Refused(it) }
        val parent = source.parentFile ?: return@withContext FileOpResult.Refused("这一级没有可写入的上级目录。")
        if (!parent.canWrite()) return@withContext FileOpResult.Refused(noWriteMessage)
        val target = File(parent, newName)
        if (target.exists()) return@withContext FileOpResult.Refused("同级已有「$newName」，换个名字再试。")
        if (!source.renameTo(target)) {
            return@withContext FileOpResult.Refused("重命名失败：文件可能正被其他应用占用。")
        }
        mediaRescan.rescan(listOf(source.absolutePath, target.absolutePath))
        FileOpResult.Done(target.absolutePath)
    }

    /** Move every [paths] entry into [destinationParent], renaming on collision rather than merging. */
    suspend fun move(paths: List<String>, destinationParent: String, onCollision: CollisionPolicy = CollisionPolicy.Rename): FileOpBatch =
        withContext(io) { transfer(paths, destinationParent, deleteSource = true, onCollision) }

    /**
     * Copy every [paths] entry into [destinationParent]. The original is left alone, so a failure
     * halfway simply means "some copies landed" — [FileOpBatch] reports both counts.
     */
    suspend fun copy(paths: List<String>, destinationParent: String, onCollision: CollisionPolicy = CollisionPolicy.Rename): FileOpBatch =
        withContext(io) { transfer(paths, destinationParent, deleteSource = false, onCollision) }

    private suspend fun transfer(
        paths: List<String>,
        destinationParent: String,
        deleteSource: Boolean,
        onCollision: CollisionPolicy,
    ): FileOpBatch = withContext(io) {
        val destDir = File(destinationParent)
        if (paths.isEmpty()) return@withContext FileOpBatch()
        guardWritableParent(destDir)?.let { return@withContext FileOpBatch(failures = listOf(it)) }
        val touched = mutableListOf<String>()
        val destinations = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (path in paths) {
            val source = File(path)
            if (!source.exists()) {
                failures += goneMessage
                continue
            }
            val blocked = guardProtected(source)
            if (blocked != null) {
                failures += blocked
                continue
            }
            if (deleteSource && source.absolutePath == destDir.absolutePath) {
                failures += "不能把目录移动到它自己里面。"
                continue
            }
            // Moving a folder into its own subtree would delete the very tree being walked.
            if (deleteSource && destDir.isInside(source)) {
                failures += "「${source.name}」不能移动到它自己的下级目录。"
                continue
            }
            val existing = File(destDir, source.name)
            val target = when {
                !existing.exists() -> existing
                onCollision == CollisionPolicy.Fail -> {
                    failures += "目标已有「${source.name}」，未覆盖。"
                    continue
                }
                else -> uniqueChild(destDir, source.name)
            }
            val outcome = if (deleteSource) moveInto(source, target) else if (copyInto(source, target)) MoveOutcome.Moved else MoveOutcome.Failed
            when (outcome) {
                MoveOutcome.Moved -> {
                    destinations += target.absolutePath
                    touched += source.absolutePath
                }
                // Bytes now exist in both places; saying so beats pretending the move succeeded.
                MoveOutcome.Duplicated -> {
                    destinations += target.absolutePath
                    touched += source.absolutePath
                    failures += "「${source.name}」已复制过去，但原文件删不掉（可能被占用），请手动删除原件。"
                }
                MoveOutcome.Failed -> failures += "「${source.name}」${if (deleteSource) "移动" else "复制"}失败，原文件保持不动。"
            }
        }
        if (touched.isNotEmpty() || destinations.isNotEmpty()) {
            mediaRescan.rescan(touched + destinations)
        }
        FileOpBatch(destinations, failures)
    }

    /**
     * renameTo when possible; copy-then-delete when the target sits on another volume. A copy that
     * cannot be followed by a source delete ends as [MoveOutcome.Duplicated] — the copy is *kept*,
     * because rolling it back would trade a duplicate for real data loss.
     */
    private fun moveInto(source: File, target: File): MoveOutcome {
        if (source.renameTo(target)) return MoveOutcome.Moved
        if (!copyInto(source, target)) return MoveOutcome.Failed
        return if (runCatching { source.deleteRecursively() }.getOrDefault(false)) MoveOutcome.Moved else MoveOutcome.Duplicated
    }

    /** [target] is always a name we just chose, so a half-written attempt can be discarded safely. */
    private fun copyInto(source: File, target: File): Boolean {
        val ok = runCatching {
            if (source.isDirectory) source.copyRecursively(target, overwrite = false) else source.copyTo(target, overwrite = false)
            target.exists()
        }.getOrDefault(false)
        if (!ok) runCatching { target.deleteRecursively() }
        return ok
    }

    /** renameTo returns false rather than throwing when the move crosses a mount point. */
    private enum class MoveOutcome { Moved, Duplicated, Failed }

    /** Rejects blank, traversal, and separator-bearing names before any path is built from them. */
    private fun validate(name: String): String? {
        val trimmed = name.trim()
        return when {
            trimmed.isEmpty() -> "名字不能为空。"
            trimmed == "." || trimmed == ".." -> "不能用「$trimmed」作为名字。"
            trimmed.contains('/') || trimmed.contains('\\') -> "名字里不能有路径分隔符。"
            trimmed.contains('\u0000') -> "名字不合法。"
            else -> null
        }
    }

    private fun guardProtected(file: File): String? = when {
        volumeProvider.isOnProtectedAppPath(file.absolutePath) -> "这是应用自身的数据目录，不能改动。"
        MediaGuardianConfig.isReservedPath(file.absolutePath) -> "系统保留路径，不能改动。"
        else -> null
    }

    private fun guardWritableParent(dir: File): String? = when {
        !dir.exists() -> "目标目录已不存在，请刷新后重试。"
        !dir.isDirectory -> "目标不是一个目录。"
        !dir.canWrite() -> noWriteMessage
        else -> null
    }

    /** `a (2).ext`, then `a (3)`, so a collision never replaces an existing entry. */
    private fun uniqueChild(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 2
        while (File(dir, "$stem ($index)$extension").exists()) index++
        return File(dir, "$stem ($index)$extension")
    }

    private fun File.isInside(ancestor: File): Boolean = generateSequence(this) { it.parentFile }
        .any { it.absolutePath == ancestor.absolutePath }

    private companion object {
        const val noWriteMessage = "没有写入权限：需要授予「所有文件访问」，或选择一个可写的目录。"
        const val goneMessage = "文件已不存在，可能刚被其他应用移动或删除。"
    }
}

/** What to do when the destination already holds an entry with the same name. */
enum class CollisionPolicy {
    /** `report.pdf` becomes `report (2).pdf`. The default: nothing is ever lost. */
    Rename,

    /** Refuse that entry and say so, for callers that would rather not guess. */
    Fail,
}
