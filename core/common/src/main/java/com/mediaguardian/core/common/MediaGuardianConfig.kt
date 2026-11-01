package com.mediaguardian.core.common

/** Cross-module constants that the UI, the index and the recycle bin all have to agree on. */
object MediaGuardianConfig {

    /** Recycle-bin retention. After this the entry is only a record, the bytes are long gone. */
    const val TRASH_RETENTION_DAYS = 30L

    /** Directory entries flushed per Room transaction during a walk. */
    const val INDEX_BATCH_SIZE = 2_000

    /** Emit a progress tick this often so the UI stays responsive without thrashing. */
    const val PROGRESS_EVERY_ENTRIES = 500

    /** Folders deeper than this are summarised rather than expanded, to bound the index. */
    const val MAX_SCAN_DEPTH = 24

    /**
     * Pseudo-directories and filesystem bookkeeping that must never be walked or offered for delete.
     * Each entry is kept twice, as the segment before a child (`"/proc/"`) and as a leaf (`"/proc"`) —
     * a bare substring match would also swallow a user folder named `process` or `sysstats`, which
     * would then vanish from the index and be refused by the recycle bin as reserved.
     */
    private val RESERVED_SEGMENTS = listOf(
        "/lost+found",
        "/storage/self",
        "/proc",
        "/sys",
    ).map { "$it/" to it }

    fun isReservedPath(path: String): Boolean =
        RESERVED_SEGMENTS.any { (prefix, exact) -> path.contains(prefix) || path.endsWith(exact) }

    /** Grey patch used for hashing and quality metrics; big enough to be stable, small to be fast. */
    const val ANALYSIS_GRID_COLUMNS = 9
    const val ANALYSIS_GRID_ROWS = 8
    const val QUALITY_PATCH_WIDTH = 64
    const val QUALITY_PATCH_HEIGHT = 64

    /** Rough portrait panel used when the real one is unknown. */
    const val DEFAULT_DEVICE_ASPECT_RATIO = 2.22f

    /** Media-driven deletes are not tied to a filesystem snapshot, so they share this row id. */
    const val NO_SNAPSHOT_ID = -1L
}
