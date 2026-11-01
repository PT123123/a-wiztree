package com.mediaguardian.core.storage.delete

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.mediaguardian.core.storage.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Result of a staging / restore / purge step, kept separate from the Room record write. */
sealed interface TrashOutcome {
    data class Staged(val stagingPath: String) : TrashOutcome
    data object Restored : TrashOutcome
    data object Purged : TrashOutcome
    data class Failed(val reason: String) : TrashOutcome
}

/**
 * Carries the actual bytes for the APP_LOCAL_MOVE strategy.
 *
 * Copy-then-delete rather than rename: the staging area lives in internal storage while the scan
 * roots live on emulated or removable volumes, and [File.renameTo] never crosses filesystems.
 * That is also why [DeletionPolicy] refuses to stage anything it cannot fit.
 */
@Singleton
class TrashCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val policy: DeletionPolicy,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    val stagingRoot: File get() = File(context.filesDir, "trash")

    suspend fun stage(sourcePath: String, isDirectory: Boolean, runId: Long): TrashOutcome =
        withContext(ioDispatcher) {
            val source = File(sourcePath)
            if (!source.exists()) return@withContext TrashOutcome.Failed("源文件已不存在")
            val target = policy.stagingFileFor(sourcePath, runId)
            runCatching {
                target.parentFile?.mkdirs()
                // A same-filesystem move is the cheap path; crossing to internal storage needs a copy.
                val transferred = source.renameTo(target) ||
                    if (isDirectory) copyTree(source, target) else copyFile(source, target)
                if (!transferred) throw java.io.IOException("拷贝到回收区失败")
                if (!source.delete() && !deleteTree(source, isDirectory)) {
                    throw java.io.IOException("原文件删除失败，已保留回收副本")
                }
                TrashOutcome.Staged(target.absolutePath)
            }.getOrElse { error ->
                runCatching { if (target.exists()) deleteTree(target, isDirectory) }
                TrashOutcome.Failed(error.message ?: "回收失败")
            }
        }

    private fun copyFile(from: File, to: File): Boolean =
        runCatching { from.copyTo(to, overwrite = false); true }.getOrDefault(false)

    suspend fun restore(stagingPath: String, originalPath: String, isDirectory: Boolean): TrashOutcome =
        withContext(ioDispatcher) {
            val staged = File(stagingPath)
            val original = File(originalPath)
            if (!staged.exists()) return@withContext TrashOutcome.Failed("回收副本已丢失")
            if (original.exists()) return@withContext TrashOutcome.Failed("原路径已被占用，无法还原")
            runCatching {
                original.parentFile?.mkdirs()
                if (!staged.renameTo(original)) {
                    if (isDirectory) copyTree(staged, original) else staged.copyTo(original, overwrite = false)
                    deleteTree(staged, isDirectory)
                }
                TrashOutcome.Restored
            }.getOrElse { TrashOutcome.Failed(it.message ?: "还原失败") }
        }

    suspend fun purge(path: String?, isDirectory: Boolean): TrashOutcome = withContext(ioDispatcher) {
        val file = path?.let { File(it) } ?: return@withContext TrashOutcome.Purged
        runCatching {
            if (file.exists() && !file.delete() && !deleteTree(file, isDirectory)) {
                throw java.io.IOException("无法移除回收副本")
            }
            TrashOutcome.Purged
        }.getOrElse { TrashOutcome.Failed(it.message ?: "清除失败") }
    }

    /** The honest "no recycle bin" path: bytes are gone, so the UI must have said so first. */
    suspend fun deleteDirectly(path: String, isDirectory: Boolean): TrashOutcome = withContext(ioDispatcher) {
        val file = File(path)
        runCatching {
            if (!file.exists()) return@withContext TrashOutcome.Purged
            if (file.delete() || deleteTree(file, isDirectory)) TrashOutcome.Purged
            else throw java.io.IOException("删除失败：权限不足或文件被占用")
        }.getOrElse { TrashOutcome.Failed(it.message ?: "删除失败") }
    }

    /** Drops staging folders older than the retention window; called on app start. */
    suspend fun sweepExpired(nowMillis: Long): List<String> = withContext(ioDispatcher) {
        val root = stagingRoot
        val runDirs = root.listFiles()?.filter { it.isDirectory } ?: return@withContext emptyList()
        val expired = mutableListOf<String>()
        for (dir in runDirs) {
            val runId = dir.name.toLongOrNull() ?: continue
            if (nowMillis > policy.retentionExpiry(runId)) {
                expired += dir.absolutePath
                deleteTree(dir, isDirectory = true)
            }
        }
        expired
    }

    private fun copyTree(from: File, to: File): Boolean {
        if (from.isDirectory) {
            if (!to.exists() && !to.mkdirs()) return false
            return from.listFiles()?.all { copyTree(it, File(to, it.name)) } ?: false
        }
        return runCatching { from.copyTo(to, overwrite = false); true }.getOrDefault(false)
    }

    private fun deleteTree(target: File, isDirectory: Boolean): Boolean {
        if (!isDirectory || !target.isDirectory) return target.delete()
        target.listFiles()?.forEach { deleteTree(it, it.isDirectory) }
        return target.delete()
    }
}

/**
 * Builds the confirmation requests for MediaStore's own trash. Android refuses to let an app move
 * media into the system trash silently, so these PendingResults must be launched for a result —
 * see the caller in `TrashRepository`.
 *
 * Each [TrashConfirmation] carries the exact URIs its dialog acts on, which lets a caller that
 * recorded one database row per URI keep the rows and the dialogs in step when a selection is
 * large enough to split across several.
 */
@Singleton
class TrashIntentFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun trashConfirmations(uris: List<Uri>): List<TrashConfirmation> =
        chunked(uris) { MediaStore.createTrashRequest(context.contentResolver, it, true) }

    fun restoreConfirmations(uris: List<Uri>): List<TrashConfirmation> =
        chunked(uris) { MediaStore.createTrashRequest(context.contentResolver, it, false) }

    /**
     * The platform exposes no "purge trash" request; emptying the recycle bin of system-trashed
     * media is a permanent delete over exactly those rows.
     */
    fun permanentDeleteConfirmations(uris: List<Uri>): List<TrashConfirmation> =
        chunked(uris) { MediaStore.createDeleteRequest(context.contentResolver, it) }

    private fun chunked(
        uris: List<Uri>,
        builder: (Collection<Uri>) -> PendingIntent,
    ): List<TrashConfirmation> {
        if (!isSupported() || uris.isEmpty()) return emptyList()
        return uris.chunked(BATCH).mapNotNull { chunk ->
            runCatching { builder(chunk) }.getOrNull()?.let { TrashConfirmation(chunk, it) }
        }
    }

    private companion object {
        const val BATCH = 100
    }
}

/** One dialog, plus the URIs it will move. Launch these one at a time. */
data class TrashConfirmation(val uris: List<Uri>, val sender: PendingIntent)
