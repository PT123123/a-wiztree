package com.mediaguardian.core.common.model

/**
 * Which access path the app currently holds. Decided once per session by
 * `StorageAccessManager`; it changes what "whole disk" is able to mean. See ADR-0001.
 */
enum class AccessMode {
    /** MANAGE_EXTERNAL_STORAGE granted: real recursive walk of every volume. */
    WHOLE_VOLUME,

    /** MediaStore only: indexed media plus downloads. No arbitrary directory tree. */
    MEDIA_STORE,

    /** SAF tree URI granted for a user-picked subtree. */
    SAF_TREE,

    /** Nothing usable yet. */
    NONE,
    ;

    val canWalkArbitraryPaths: Boolean
        get() = this == WHOLE_VOLUME || this == SAF_TREE
}

data class ScanProgress(
    val visitedFiles: Long = 0,
    val visitedDirectories: Long = 0,
    val scannedBytes: Long = 0,
    val currentPath: String = "",
    val startedAtMillis: Long = 0,
)

sealed interface ScanPhase {
    data object Idle : ScanPhase

    data class Walking(val progress: ScanProgress) : ScanPhase

    /** Index written; [entryCount] rows are queryable. */
    data class Indexed(val snapshotId: Long, val progress: ScanProgress) : ScanPhase

    data class Failed(val reason: String) : ScanPhase
}

data class ScanSummary(
    val snapshotId: Long,
    val rootPath: String,
    val mode: AccessMode,
    val totalBytes: Long,
    val fileCount: Long,
    val directoryCount: Long,
    val finishedAtMillis: Long,
)
