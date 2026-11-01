package com.mediaguardian.core.storage.delete

import android.content.Context
import android.os.Build
import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.storage.permission.StorageAccessManager
import com.mediaguardian.core.storage.volume.VolumeProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What may be done with one deletion request. Ordering matters: the system trash is preferred over
 * our own staging dir because it keeps the file where the gallery, the Files app and the user's
 * own backups expect it.
 */
sealed interface DeletionDecision {
    /** MediaStore's own 30-day trash, driven by a user-confirmed IntentSender. */
    data object SystemTrash : DeletionDecision

    /** Bytes copied into the app's private staging area so restore is possible. */
    data class StagedMove(val stagingFile: File) : DeletionDecision

    /** Genuinely unrecoverable; the UI has to say so. */
    data class HardDelete(val reason: String) : DeletionDecision

    /** We will not touch this path at all. */
    data class Refused(val reason: String) : DeletionDecision
}

@Singleton
class DeletionPolicy @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accessManager: StorageAccessManager,
    private val volumeProvider: VolumeProvider,
) {

    fun decide(
        path: String,
        isDirectory: Boolean,
        sizeBytes: Long,
        mediaStoreId: Long? = null,
    ): DeletionDecision {
        if (volumeProvider.isOnProtectedAppPath(path)) {
            return DeletionDecision.Refused("这是应用自身的数据目录，不能从回收站处理。")
        }
        if (MediaGuardianConfig.isReservedPath(path)) {
            return DeletionDecision.Refused("系统保留路径，已跳过。")
        }

        val file = File(path)
        if (!file.exists()) return DeletionDecision.Refused("文件已不存在。")
        if (file.parentFile?.canWrite() != true) {
            return if (accessManager.hasAllFilesAccess()) {
                DeletionDecision.HardDelete("目录不可写，只能尝试直接删除。")
            } else {
                DeletionDecision.Refused("没有写入权限，无法删除该路径。")
            }
        }

        if (!isDirectory && mediaStoreId != null && systemTrashAvailable()) {
            return DeletionDecision.SystemTrash
        }

        val fitsInStaging = sizeBytes <= context.filesDir.usableSpace - STAGING_HEADROOM_BYTES
        return if (fitsInStaging) {
            DeletionDecision.StagedMove(stagingFileFor(path))
        } else {
            DeletionDecision.HardDelete("体积超过回收站可用空间，只能直接删除。")
        }
    }

    /**
     * There is no capability query for the system trash: per-volume support is only discoverable
     * by launching the request, which then reports an unusable result. So the gate is the API
     * level, and the caller must handle a refused launch by falling back to staging.
     */
    fun systemTrashAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * The staging name keeps the full original path so restore can reconstruct it and so two
     * files called `IMG_0001.jpg` from different folders cannot collide.
     */
    fun stagingFileFor(path: String, runId: Long = System.currentTimeMillis()): File {
        val flattened = path.removePrefix("/").replace('/', '_').replace(":", "_")
        return File(File(context.filesDir, TRASH_DIR), "$runId/$flattened")
    }

    fun retentionExpiry(fromMillis: Long): Long =
        fromMillis + TimeUnit.DAYS.toMillis(MediaGuardianConfig.TRASH_RETENTION_DAYS)

    private companion object {
        const val TRASH_DIR = "trash"

        /** Copying into internal storage needs slack for the copy itself plus Room growth. */
        const val STAGING_HEADROOM_BYTES = 512L * 1024 * 1024
    }
}
