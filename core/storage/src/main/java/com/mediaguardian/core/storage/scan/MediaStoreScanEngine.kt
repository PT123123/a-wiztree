package com.mediaguardian.core.storage.scan

import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanProgress
import com.mediaguardian.core.common.model.ScanSummary
import com.mediaguardian.core.common.util.PathUtils
import com.mediaguardian.core.storage.di.ScanDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Degraded scan path for when "all files access" is refused. MediaStore only knows indexed media
 * and downloads, but its rows still carry a filesystem path, so a directory-shaped tree can be
 * rebuilt from those paths and the treemap keeps working — it just shows a smaller slice of the disk.
 *
 * The UI must label this as partial; claiming a full-disk view here would be a lie. ADR-0001.
 */
@Singleton
class MediaStoreScanEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    @ScanDispatcher private val scanDispatcher: CoroutineDispatcher,
) : ScanEngine {

    override val supportedMode: AccessMode get() = AccessMode.MEDIA_STORE

    private class DirBucket(val path: String, val id: Long) {
        var bytes: Long = 0
        var files: Long = 0
    }

    private class Row(
        val id: Long,
        val name: String,
        val size: Long,
        val mime: String?,
        val modifiedSeconds: Long,
        val data: String,
        val bucketId: Long,
    )

    override fun scan(request: ScanRequest): Flow<ScanEvent> = flow {
        val startedAt = System.currentTimeMillis()
        val buckets = LinkedHashMap<String, DirBucket>()
        val batch = ArrayList<FileEntry>(MediaGuardianConfig.INDEX_BATCH_SIZE)

        var nextId = 1L
        var fileCount = 0L
        var totalBytes = 0L
        var lastPath = request.rootPath
        val dirtyBuckets = LinkedHashSet<DirBucket>()

        readRows { row ->
            if (row.size >= request.minSizeBytesToIndex) {
                // Rows from a cloud/hidden provider can lack DATA, so fall back to the bucket id.
                val dirPath = row.data.substringBeforeLast('/', "").ifEmpty { "media-bucket-${row.bucketId}" }
                val path = row.data.ifEmpty { "$dirPath/${row.name}" }
                lastPath = path

                val bucket = buckets.getOrPut(dirPath) { DirBucket(dirPath, nextId++) }
                bucket.bytes += row.size
                bucket.files++
                dirtyBuckets += bucket

                fileCount++
                totalBytes += row.size

                batch += FileEntry(
                    id = nextId++,
                    parentId = bucket.id,
                    name = row.name,
                    path = path,
                    sizeBytes = row.size,
                    isDirectory = false,
                    lastModifiedMillis = row.modifiedSeconds * 1000L,
                    // MediaStore's view is deliberately two levels deep: synthetic root -> bucket -> file.
                    depth = 1,
                    mimeType = row.mime,
                    mediaStoreId = row.id,
                )

                if (batch.size >= MediaGuardianConfig.INDEX_BATCH_SIZE) {
                    emit(ScanEvent.Entries(batch.toList()))
                    batch.clear()
                    if (dirtyBuckets.isNotEmpty()) {
                        emit(
                            ScanEvent.LiveDirs(
                                dirtyBuckets.map { bucket ->
                                    FileEntry(
                                        id = bucket.id,
                                        parentId = ROOT_NODE_ID,
                                        name = PathUtils.name(bucket.path).ifEmpty { bucket.path },
                                        path = bucket.path,
                                        sizeBytes = bucket.bytes,
                                        isDirectory = true,
                                        lastModifiedMillis = 0L,
                                        depth = 0,
                                    )
                                },
                            ),
                        )
                        dirtyBuckets.clear()
                    }
                    emit(
                        ScanEvent.Progress(
                            ScanProgress(
                                visitedFiles = fileCount,
                                visitedDirectories = buckets.size.toLong(),
                                scannedBytes = totalBytes,
                                currentPath = lastPath,
                                startedAtMillis = startedAt,
                            ),
                        ),
                    )
                }
            }
        }

        if (batch.isNotEmpty()) emit(ScanEvent.Entries(batch.toList()))

        emit(
            ScanEvent.Entries(
                buckets.values.map { bucket ->
                    FileEntry(
                        id = bucket.id,
                        parentId = ROOT_NODE_ID,
                        name = PathUtils.name(bucket.path).ifEmpty { bucket.path },
                        path = bucket.path,
                        sizeBytes = bucket.bytes,
                        isDirectory = true,
                        lastModifiedMillis = 0L,
                        depth = 0,
                    )
                },
            ),
        )

        emit(
            ScanEvent.Completed(
                ScanSummary(
                    snapshotId = UNASSIGNED_SNAPSHOT_ID,
                    rootPath = "MediaStore（部分视图）",
                    mode = supportedMode,
                    totalBytes = totalBytes,
                    fileCount = fileCount,
                    directoryCount = buckets.size.toLong(),
                    finishedAtMillis = System.currentTimeMillis(),
                ),
            ),
        )
    }.flowOn(scanDispatcher)

    /** Streams provider rows into [block]; inlined so the caller can emit into a Flow mid-cursor. */
    private inline fun readRows(block: (Row) -> Unit) {
        val projection = mutableListOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATA,
        )
        // BUCKET_ID only exists from API 29; older devices fall back to grouping by DATA alone.
        val hasBucketColumn = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (hasBucketColumn) projection += MediaStore.Files.FileColumns.BUCKET_ID

        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            projection.toTypedArray(),
            null,
            null,
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
            val bucketCol = if (hasBucketColumn) cursor.getColumnIndex(MediaStore.Files.FileColumns.BUCKET_ID) else -1

            while (cursor.moveToNext()) {
                block(
                    Row(
                        id = cursor.getLong(idCol),
                        name = cursor.getString(nameCol).orEmpty(),
                        size = cursor.getLong(sizeCol),
                        mime = cursor.getString(mimeCol),
                        modifiedSeconds = cursor.getLong(modifiedCol),
                        data = cursor.getString(dataCol).orEmpty(),
                        bucketId = if (bucketCol >= 0) cursor.getLong(bucketCol) else 0L,
                    ),
                )
            }
        }
    }
}

/** Picks the engine that matches the grant the user actually gave us. */
@Singleton
class ScanEngineResolver @Inject constructor(
    private val fileSystem: FileSystemScanEngine,
    private val mediaStore: MediaStoreScanEngine,
) {
    fun forMode(mode: AccessMode): ScanEngine = when (mode) {
        AccessMode.WHOLE_VOLUME -> fileSystem
        // A SAF grant mostly exposes media MediaStore already indexes, so the partial view is used
        // until a dedicated DocumentFile walk ships. See ROADMAP "SAF 全树遍历".
        AccessMode.SAF_TREE, AccessMode.MEDIA_STORE, AccessMode.NONE -> mediaStore
    }
}
