package com.mediaguardian.core.storage.volume

import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.core.content.ContextCompat
import com.mediaguardian.core.common.util.PathUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class VolumeKind { PRIMARY_INTERNAL, REMOVABLE_SD, ADOPTED_SD }

/**
 * A scan root the user can actually reach. `freeBytes`/`totalBytes` drive the "how much of the
 * device is this" caption under the treemap.
 */
data class StorageVolume(
    val id: String,
    val label: String,
    val rootPath: String,
    val kind: VolumeKind,
    val totalBytes: Long,
    val freeBytes: Long,
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
    val usedPercent: Float get() = if (totalBytes <= 0) 0f else usedBytes.toFloat() / totalBytes.toFloat()
}

@Singleton
class VolumeProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /**
     * The SD card's real root is derived by trimming the app-specific `/Android/data/...` suffix
     * that [Context.getExternalFilesDirs] hands back, which is the only portable way to reach it
     * without a dedicated permission round-trip.
     */
    fun detect(): List<StorageVolume> {
        val volumes = LinkedHashMap<String, StorageVolume>()

        primaryInternal()?.let { volumes[it.rootPath] = it }
        externalVolumeRoots().forEach { volumes[it.rootPath] = it }

        return volumes.values.sortedWith(
            compareBy<StorageVolume> { it.kind != VolumeKind.PRIMARY_INTERNAL }
                .thenByDescending { it.totalBytes }
        )
    }

    fun primaryRoot(): String? = primaryInternal()?.rootPath

    fun isOnProtectedAppPath(path: String): Boolean {
        val own = context.filesDir.absolutePath
        return PathUtils.isUnder(own, path) ||
            PathUtils.isUnder(context.cacheDir.absolutePath, path) ||
            path.contains("/Android/data/${context.packageName}") ||
            path.contains("/Android/obb/${context.packageName}")
    }

    @Suppress("DEPRECATION")
    private fun primaryInternal(): StorageVolume? {
        val root = ContextCompat.getExternalFilesDirs(context, null).firstOrNull()
            ?.let { trimToVolumeRoot(it.absolutePath) }
            ?: Environment.getExternalStorageDirectory().absolutePath
        return volumeOf(File(root), "内部存储", VolumeKind.PRIMARY_INTERNAL)
    }

    private fun externalVolumeRoots(): List<StorageVolume> =
        ContextCompat.getExternalFilesDirs(context, null)
            .filterNotNull()
            .drop(1)
            .mapNotNull { trimToVolumeRoot(it.absolutePath) }
            .distinct()
            .mapIndexed { index, path ->
                val kind = if (Environment.isExternalStorageRemovable(File(path))) {
                    VolumeKind.REMOVABLE_SD
                } else {
                    VolumeKind.ADOPTED_SD
                }
                volumeOf(File(path), if (kind == VolumeKind.REMOVABLE_SD) "SD 卡 ${index + 1}" else "扩展存储", kind)
            }
            .filterNotNull()

    private fun trimToVolumeRoot(appSpecificPath: String): String? {
        val marker = "/Android/"
        val idx = appSpecificPath.indexOf(marker)
        return if (idx > 0) appSpecificPath.substring(0, idx) else null
    }

    private fun volumeOf(dir: File, label: String, kind: VolumeKind): StorageVolume? {
        if (!dir.exists() || !dir.isDirectory) return null
        return try {
            val stat = StatFs(dir.absolutePath)
            StorageVolume(
                id = dir.absolutePath,
                label = label,
                rootPath = dir.absolutePath,
                kind = kind,
                totalBytes = stat.totalBytes,
                freeBytes = stat.availableBytes,
            )
        } catch (t: Throwable) {
            null
        }
    }
}
