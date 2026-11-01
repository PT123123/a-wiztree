package com.mediaguardian.core.storage.scan

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanProgress
import com.mediaguardian.core.common.model.ScanSummary
import kotlinx.coroutines.flow.Flow

data class ScanRequest(
    val rootPath: String,
    val mode: AccessMode,
    val maxDepth: Int = 24,
    /** Android/data and Android/obb are usually readable but never user-actionable. */
    val includeAppSpecificDirs: Boolean = false,
    val minSizeBytesToIndex: Long = 0,
    /**
     * Directories rolled up since the previous tick are flushed as a `LiveDirs` event every this
     * many files. Equals the Room batch size by default so the two streams stay aligned; a caller
     * that only wants the live picture can lower it to repaint sooner.
     */
    val liveDirsEveryFiles: Int = MediaGuardianConfig.INDEX_BATCH_SIZE,
)

sealed interface ScanEvent {
    data class Progress(val progress: ScanProgress) : ScanEvent

    /**
     * Files stream out during the walk; directory rows arrive last, because a directory's size is
     * only known once every descendant has been accounted for.
     */
    data class Entries(val entries: List<FileEntry>) : ScanEvent

    /**
     * Roll-ups of the directories touched since the previous tick, with the bytes seen so far.
     * Values keep growing until [Completed], so consumers treat them as live previews (the
     * real-time treemap) rather than as index rows — the authoritative dir rows come via [Entries].
     */
    data class LiveDirs(val dirs: List<FileEntry>) : ScanEvent

    data class Completed(val summary: ScanSummary) : ScanEvent

    data class Failed(val reason: String) : ScanEvent
}

interface ScanEngine {
    val supportedMode: AccessMode
    fun scan(request: ScanRequest): Flow<ScanEvent>
}

/** Synthetic parent for entries a scan cannot attribute to a real folder. */
const val ROOT_NODE_ID = 0L

/** The engine does not know the run row's primary key; the index repository stamps it in. */
const val UNASSIGNED_SNAPSHOT_ID = -1L

