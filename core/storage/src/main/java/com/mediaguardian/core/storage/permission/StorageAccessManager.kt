package com.mediaguardian.core.storage.permission

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.mediaguardian.core.common.model.AccessMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class AccessSnapshot(
    val mode: AccessMode,
    val hasAllFilesAccess: Boolean,
    val hasMediaPermission: Boolean,
    /** A SAF tree grant survives app restarts but must be re-picked after a reboot, so it is reported separately. */
    val hasSafGrant: Boolean,
) {
    val canWalkArbitraryPaths: Boolean get() = mode.canWalkArbitraryPaths
}

/**
 * Resolves which of the three usable access paths the device currently grants, and builds the
 * exact intents the UI needs to ask for the missing ones.
 *
 * The whole-app consequence is documented in ADR-0001: only WHOLE_VOLUME can offer a genuine
 * WizTree-style view of every directory, because scoped storage hides the rest.
 */
@Singleton
class StorageAccessManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun snapshot(safGrant: Uri? = null): AccessSnapshot {
        val allFiles = hasAllFilesAccess()
        val media = hasMediaPermission()
        return AccessSnapshot(
            mode = when {
                allFiles -> AccessMode.WHOLE_VOLUME
                media -> AccessMode.MEDIA_STORE
                safGrant != null -> AccessMode.SAF_TREE
                else -> AccessMode.NONE
            },
            hasAllFilesAccess = allFiles,
            hasMediaPermission = media,
            hasSafGrant = safGrant != null,
        )
    }

    fun hasAllFilesAccess(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // Pre-R the legacy WRITE_EXTERNAL_STORAGE grant is what unlocked recursive walking.
            return hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return try {
            Environment.isExternalStorageManager()
        } catch (t: Throwable) {
            false
        }
    }

    fun hasMediaPermission(): Boolean = mediaPermissions().all { hasPermission(it) }

    fun missingMediaPermissions(): Array<String> =
        mediaPermissions().filterNot { hasPermission(it) }.toTypedArray()

    fun mediaPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    /**
     * Settings deep link for "all files access". Returns null on devices where the page does not
     * exist, so the caller can fall back to MediaStore instead of crashing.
     */
    fun allFilesAccessIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            .setData(Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) intent else null
    }

    /** Fallback when the per-app page is absent on a heavily skinned ROM. */
    fun allFilesAccessListIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun notificationPermissionNeeded(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasPermission(Manifest.permission.POST_NOTIFICATIONS)

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
