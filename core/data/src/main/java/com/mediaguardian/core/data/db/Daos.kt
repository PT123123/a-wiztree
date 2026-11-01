package com.mediaguardian.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanRunDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(run: ScanRunEntity): Long

    @Query("SELECT * FROM scan_run ORDER BY finishedAtMillis DESC LIMIT 1")
    suspend fun latest(): ScanRunEntity?

    /**
     * Finished runs, newest first. Root-vs-path containment is decided in Kotlin: a path can
     * legally contain `%` or `_`, which LIKE would treat as wildcards, and the table is pruned to
     * a handful of rows anyway.
     */
    @Query(
        """
        SELECT * FROM scan_run
        WHERE finishedAtMillis > startedAtMillis
        ORDER BY finishedAtMillis DESC LIMIT :limit
        """
    )
    suspend fun finishedNewestFirst(limit: Int): List<ScanRunEntity>

    /** Updates in place so the original start time survives the run finishing. */
    @Query(
        """
        UPDATE scan_run
        SET rootPath = :rootPath, mode = :mode, totalBytes = :totalBytes,
            fileCount = :fileCount, directoryCount = :directoryCount,
            finishedAtMillis = :finishedAtMillis, partial = :partial
        WHERE id = :runId
        """
    )
    suspend fun finish(
        runId: Long,
        rootPath: String,
        mode: String,
        totalBytes: Long,
        fileCount: Long,
        directoryCount: Long,
        finishedAtMillis: Long,
        partial: Boolean,
    )

    @Query("SELECT * FROM scan_run ORDER BY finishedAtMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ScanRunEntity>>

    @Query("SELECT id FROM scan_run ORDER BY finishedAtMillis DESC LIMIT -1 OFFSET :keep")
    suspend fun staleIds(keep: Int): List<Long>

    @Query("DELETE FROM scan_run WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)
}

@Dao
interface FileNodeDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(nodes: List<FileNodeEntity>)

    /**
     * `IS` rather than `=` so a NULL parentId (the walk root) matches; SQLite treats `= NULL` as
     * always false, which would silently empty the top level of the treemap.
     */
    @Query(
        """
        SELECT * FROM file_node
        WHERE snapshotId = :snapshotId AND parentId IS :parentId
        ORDER BY isDirectory DESC, sizeBytes DESC
        LIMIT :limit
        """
    )
    suspend fun children(snapshotId: Long, parentId: Long?, limit: Int): List<FileNodeEntity>

    @Query(
        """
        SELECT * FROM file_node
        WHERE snapshotId = :snapshotId AND isDirectory = 0
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """
    )
    suspend fun largestFiles(snapshotId: Long, limit: Int): List<FileNodeEntity>

    @Query("SELECT * FROM file_node WHERE snapshotId = :snapshotId AND nodeId = :nodeId")
    suspend fun node(snapshotId: Long, nodeId: Long): FileNodeEntity?

    @Query("SELECT * FROM file_node WHERE snapshotId = :snapshotId AND path = :path")
    suspend fun byPath(snapshotId: Long, path: String): FileNodeEntity?

    @Query(
        """
        SELECT * FROM file_node
        WHERE snapshotId = :snapshotId AND name LIKE '%' || :query || '%'
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """
    )
    suspend fun search(snapshotId: Long, query: String, limit: Int): List<FileNodeEntity>

    @Query("UPDATE file_node SET sizeBytes = :sizeBytes WHERE snapshotId = :snapshotId AND path = :path")
    suspend fun updateSize(snapshotId: Long, path: String, sizeBytes: Long)

    /** Deleting a folder invalidates every ancestor roll-up on its path. */
    @Query("UPDATE file_node SET sizeBytes = MAX(0, sizeBytes - :delta) WHERE snapshotId = :snapshotId AND path IN (:paths)")
    suspend fun subtractFromAncestors(snapshotId: Long, paths: List<String>, delta: Long)

    @Query("DELETE FROM file_node WHERE snapshotId = :snapshotId AND path = :path")
    suspend fun deleteByPath(snapshotId: Long, path: String)

    @Query("DELETE FROM file_node WHERE snapshotId IN (:snapshotIds)")
    suspend fun deleteForSnapshots(snapshotIds: List<Long>)

    @Query("SELECT COUNT(*) FROM file_node WHERE snapshotId = :snapshotId")
    suspend fun count(snapshotId: Long): Int
}

@Dao
interface TrashDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: TrashItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<TrashItemEntity>)

    @Update
    suspend fun update(item: TrashItemEntity)

    @Query("SELECT * FROM trash_item WHERE id = :id")
    suspend fun byId(id: Long): TrashItemEntity?

    @Query("SELECT * FROM trash_item WHERE state = 'ACTIVE' ORDER BY deletedAtMillis DESC")
    fun observeActive(): Flow<List<TrashItemEntity>>

    @Query("SELECT * FROM trash_item WHERE state = 'ACTIVE'")
    suspend fun active(): List<TrashItemEntity>

    @Query("SELECT * FROM trash_item WHERE state = 'ACTIVE' AND expiresAtMillis <= :nowMillis")
    suspend fun expired(nowMillis: Long): List<TrashItemEntity>

    @Query("DELETE FROM trash_item WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM trash_item WHERE state = 'ACTIVE'")
    fun observeActiveBytes(): Flow<Long>
}

@Dao
interface MediaInsightDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(insights: List<MediaInsightEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(insight: MediaInsightEntity)

    @Query("SELECT * FROM media_insight WHERE kind = :kind")
    suspend fun byKind(kind: String): List<MediaInsightEntity>

    @Query("SELECT * FROM media_insight WHERE kind = :kind")
    fun observeByKind(kind: String): Flow<List<MediaInsightEntity>>

    @Query("SELECT * FROM media_insight WHERE mediaId IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<MediaInsightEntity>

    @Query("SELECT * FROM media_insight WHERE isScreenshot = 1 ORDER BY sizeBytes DESC")
    fun observeScreenshots(): Flow<List<MediaInsightEntity>>

    @Query("SELECT * FROM media_insight WHERE junkReasons IS NOT NULL AND junkReasons <> '' ORDER BY junkConfidence DESC")
    fun observeJunk(): Flow<List<MediaInsightEntity>>

    @Query("SELECT dHash FROM media_insight WHERE kind = 'IMAGE' AND dHash IS NOT NULL")
    suspend fun hashedImageIds(): List<Long>

    @Query("SELECT COUNT(*) FROM media_insight")
    fun observeCount(): Flow<Int>

    /** Rows nobody has opened yet. Biggest first so a partial run still covers the space hogs. */
    @Query(
        """
        SELECT * FROM media_insight
        WHERE kind = :kind AND provenanceAtMillis = 0
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """
    )
    suspend fun rowsNeedingProvenance(kind: String, limit: Int): List<MediaInsightEntity>

    @Query(
        """
        SELECT * FROM media_insight
        WHERE kind = :kind AND category = :category
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """
    )
    fun observeByCategory(kind: String, category: String, limit: Int): Flow<List<MediaInsightEntity>>

    /** The "全部" end of the category filter, ordered the same way so a page swap keeps the sequence. */
    @Query(
        """
        SELECT * FROM media_insight
        WHERE kind = :kind
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """
    )
    fun observeByKindLimited(kind: String, limit: Int): Flow<List<MediaInsightEntity>>

    /**
     * Per-category counts straight from SQLite, because a classification page that pulled every row
     * into memory to count it would be the same mistake ROADMAP already lists for the media list.
     */
    @Query(
        """
        SELECT category AS category, COUNT(*) AS total, SUM(sizeBytes) AS bytes
        FROM media_insight
        WHERE kind = :kind
        GROUP BY category
        ORDER BY bytes DESC
        """
    )
    fun observeCategoryRollup(kind: String): Flow<List<CategoryRollup>>

    @Query("SELECT COUNT(*) FROM media_insight WHERE kind = :kind AND latitude IS NOT NULL AND longitude IS NOT NULL")
    fun observeLocatedCount(kind: String): Flow<Int>

    /** How many rows an EXIF pass still has to open — this is what the page puts on its own button. */
    @Query("SELECT COUNT(*) FROM media_insight WHERE kind = :kind AND provenanceAtMillis = 0")
    fun observeProvenancePendingCount(kind: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM media_insight WHERE kind = :kind")
    fun observeKindCount(kind: String): Flow<Int>

    /** Location clustering only needs tagged rows, and a library is mostly untagged until provenance runs. */
    @Query("SELECT * FROM media_insight WHERE kind = :kind AND latitude IS NOT NULL AND longitude IS NOT NULL")
    suspend fun locatedByKind(kind: String): List<MediaInsightEntity>

    @Query("DELETE FROM media_insight")
    suspend fun clear()
}

/** One row of [MediaInsightDao.observeCategoryRollup]; `bytes` is a SUM, so an empty group never appears. */
data class CategoryRollup(val category: String, val total: Int, val bytes: Long)

@Dao
interface ClusterGroupDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(groups: List<ClusterGroupEntity>)

    @Query("SELECT * FROM cluster_group WHERE basis = :basis ORDER BY reclaimableBytes DESC")
    fun observeByBasis(basis: String): Flow<List<ClusterGroupEntity>>

    @Query("SELECT * FROM cluster_group ORDER BY reclaimableBytes DESC")
    fun observeAll(): Flow<List<ClusterGroupEntity>>

    @Query("DELETE FROM cluster_group")
    suspend fun clear()
}
