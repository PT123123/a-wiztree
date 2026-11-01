package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.classify.PhotoCategory
import com.mediaguardian.core.common.classify.PhotoCategorizer
import com.mediaguardian.core.common.classify.PhotoEvidence
import com.mediaguardian.core.common.cluster.ClusterCandidate
import com.mediaguardian.core.common.cluster.ClusterPlanner
import com.mediaguardian.core.common.geo.GeoCluster
import com.mediaguardian.core.common.hash.PerceptualHash
import com.mediaguardian.core.common.model.ClusterGroup
import com.mediaguardian.core.common.model.JunkThresholds
import com.mediaguardian.core.common.model.MediaKind
import com.mediaguardian.core.common.model.MediaRef
import com.mediaguardian.core.common.quality.ImageQualityMetrics
import com.mediaguardian.core.common.quality.ScreenshotHeuristics
import com.mediaguardian.core.data.db.CategoryRollup
import com.mediaguardian.core.data.db.ClusterGroupDao
import com.mediaguardian.core.data.db.ClusterGroupEntity
import com.mediaguardian.core.data.db.MediaInsightDao
import com.mediaguardian.core.data.db.MediaInsightEntity
import com.mediaguardian.core.data.mapper.junkReasonSet
import com.mediaguardian.core.data.mapper.toMediaRef
import com.mediaguardian.core.data.mapper.toSignals
import com.mediaguardian.core.data.mapper.toCsv
import com.mediaguardian.core.storage.di.ComputeDispatcher
import com.mediaguardian.core.storage.media.ExifProbe
import com.mediaguardian.core.storage.media.GrayPatchDecoder
import com.mediaguardian.core.storage.media.MediaStoreReader
import com.mediaguardian.core.storage.media.PhotoProvenance
import com.mediaguardian.core.storage.media.PlaceNameResolver
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

data class AnalysisReport(
    val imported: Int,
    val analyzed: Int,
    val screenshots: Int,
    val junkFlagged: Int,
    val undecodable: Int,
) {
    val hasNothingToDo: Boolean get() = imported == 0 && analyzed == 0
}

/**
 * Outcome of an EXIF pass. [unreadable] counts rows whose header gave nothing at all, which is the
 * number that decides whether "no location groups" means "you have no tagged photos" or "the files
 * could not be opened".
 */
data class ProvenanceReport(
    val probed: Int,
    val located: Int,
    val photographed: Int,
    val unreadable: Int,
)

/**
 * Persists the media library and the evidence computed from it.
 *
 * The split between [importLibrary] and [analyzeImages] is the point: importing is a cheap cursor
 * read that makes every screen populated instantly, while decoding is minutes of work and is only
 * run for rows that have no hash yet.
 */
@Singleton
class MediaRepository @Inject constructor(
    private val reader: MediaStoreReader,
    private val decoder: GrayPatchDecoder,
    private val exifProbe: ExifProbe,
    private val places: PlaceNameResolver,
    private val insights: MediaInsightDao,
    private val clusters: ClusterGroupDao,
    @ComputeDispatcher private val compute: CoroutineDispatcher,
) {

    fun observeImages(): Flow<List<MediaInsightEntity>> = insights.observeByKind(MediaKind.IMAGE.name)

    fun observeVideos(): Flow<List<MediaInsightEntity>> = insights.observeByKind(MediaKind.VIDEO.name)

    fun observeScreenshots(): Flow<List<MediaInsightEntity>> = insights.observeScreenshots()

    fun observeJunk(): Flow<List<MediaInsightEntity>> = insights.observeJunk()

    fun observeAnalyzedCount(): Flow<Int> = insights.observeCount()

    fun observeClusters(): Flow<List<ClusterGroupEntity>> = clusters.observeAll()

    fun observeCategoryRollup(): Flow<List<CategoryRollup>> = insights.observeCategoryRollup(MediaKind.IMAGE.name)

    fun observeCategory(category: String, limit: Int): Flow<List<MediaInsightEntity>> =
        insights.observeByCategory(MediaKind.IMAGE.name, category, limit)

    fun observeImagePage(limit: Int): Flow<List<MediaInsightEntity>> =
        insights.observeByKindLimited(MediaKind.IMAGE.name, limit)

    fun observeLocatedImages(): Flow<Int> = insights.observeLocatedCount(MediaKind.IMAGE.name)

    fun observeProvenancePending(): Flow<Int> = insights.observeProvenancePendingCount(MediaKind.IMAGE.name)

    fun observeImageCount(): Flow<Int> = insights.observeKindCount(MediaKind.IMAGE.name)

    fun reasonsOf(entity: MediaInsightEntity) = entity.junkReasonSet()

    /**
     * Seeds or refreshes the cheap part of the library view: metadata only, no decoding.
     *
     * A re-import must not throw away evidence the user already paid minutes to compute, so derived
     * columns are carried over from the previous row by media id. Replacing them wholesale was
     * visible as "分析完了，刷新一次又回到未分析".
     */
    suspend fun importLibrary(): Int = withContext(compute) {
        val rows = reader.loadImages() + reader.loadVideos()
        val previous = (insights.byKind(MediaKind.IMAGE.name) + insights.byKind(MediaKind.VIDEO.name))
            .associateBy { it.mediaId }
        insights.upsertAll(rows.map { it.toInsightEntity(previous[it.id]) })
        rows.size
    }

    /**
     * Reads the EXIF header of every image nobody has opened yet.
     *
     * Separate from [analyzeImages] on purpose: provenance is a header read, so GPS, capture time and
     * camera model can fill the classification page without the minutes of pixel decoding that
     * hashing needs. Rows with no filesystem path are read through their content URI, which is the
     * only route available without whole-volume access (ADR-0001).
     */
    suspend fun enrichProvenance(
        limit: Int = Int.MAX_VALUE,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ProvenanceReport = withContext(compute) {
        val pending = insights.rowsNeedingProvenance(
            MediaKind.IMAGE.name,
            if (limit <= 0) Int.MAX_VALUE else limit,
        )
        var probed = 0
        var located = 0
        var photographed = 0
        var unreadable = 0

        pending.forEachIndexed { index, entity ->
            onProgress(index + 1, pending.size)
            val provenance = provenanceOf(entity)
            if (provenance.isEmpty) unreadable++
            if (provenance.hasLocation) located++
            if (provenance.fromCamera) photographed++
            insights.upsert(entity.withProvenance(provenance))
            probed++
        }
        ProvenanceReport(probed, located, photographed, unreadable)
    }

    /**
     * Decodes every image that has no hash yet. [limit] exists so a first run can cover the newest
     * frames and finish before the user gets bored, with the rest computed on demand.
     */
    suspend fun analyzeImages(
        limit: Int = Int.MAX_VALUE,
        thresholds: JunkThresholds = JunkThresholds(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): AnalysisReport = withContext(compute) {
        val pending = insights.byKind(MediaKind.IMAGE.name)
            .filter { it.dHash == null }
            .sortedByDescending { it.sizeBytes }
            .take(if (limit <= 0) Int.MAX_VALUE else limit)

        var analyzed = 0
        var screenshots = 0
        var junk = 0
        var undecodable = 0

        pending.forEachIndexed { index, entity ->
            onProgress(index + 1, pending.size)
            val patch = entity.path?.let {
                decoder.decodeFile(java.io.File(it), MediaGuardianConfig.QUALITY_PATCH_WIDTH, MediaGuardianConfig.QUALITY_PATCH_HEIGHT)
            }
            if (patch == null) {
                undecodable++
                return@forEachIndexed
            }

            val hashSource = PerceptualHash.Grid.downsample(
                gray = patch.pixels,
                srcWidth = patch.width,
                srcHeight = patch.height,
                dstWidth = MediaGuardianConfig.ANALYSIS_GRID_COLUMNS,
                dstHeight = MediaGuardianConfig.ANALYSIS_GRID_ROWS,
            )
            val provenance = exifProbe.readPath(entity.path)
            val screenshotFlag = entity.isScreenshot ||
                ScreenshotHeuristics.fromName(entity.displayName) ||
                ScreenshotHeuristics.fromPath(entity.path)

            val signals = ImageQualityMetrics.signals(
                gray = patch.pixels,
                width = patch.width,
                height = patch.height,
                megapixels = (entity.widthPx.toLong() * entity.heightPx.toLong()) / 1_000_000f,
                screenshotDetected = screenshotFlag,
            )
            val verdict = ImageQualityMetrics.classify(
                mediaId = entity.mediaId,
                signals = signals,
                sizeBytes = entity.sizeBytes,
                thresholds = thresholds,
            )

            insights.upsert(
                entity
                    .withProvenance(provenance)
                    .copy(
                        dHash = PerceptualHash.dHash(hashSource),
                        laplacianVariance = signals.laplacianVariance,
                        meanLuma = signals.meanLuma,
                        highlightClipRatio = signals.highlightClipRatio,
                        shadowClipRatio = signals.shadowClipRatio,
                        uniqueLumaBuckets = signals.uniqueLumaBuckets,
                        isScreenshot = screenshotFlag,
                        junkReasons = verdict.reasons.toCsv(),
                        junkConfidence = verdict.confidence,
                        analyzedAtMillis = System.currentTimeMillis(),
                    ),
            )
            analyzed++
            if (screenshotFlag) screenshots++
            if (verdict.isJunk) junk++
        }

        AnalysisReport(imported = 0, analyzed = analyzed, screenshots = screenshots, junkFlagged = junk, undecodable = undecodable)
    }

    suspend fun clusterNearDuplicates(maxHammingDistance: Int): List<ClusterGroup> = withContext(compute) {
        val candidates = hashedInsights().map { it.toCandidate() }
        val groups = ClusterPlanner.nearDuplicates(candidates, maxHammingDistance)
        clusters.upsertAll(groups.map { it.toEntity() })
        groups
    }

    /** Groups frames shot inside one continuous stretch, which is what a burst looks like to a user. */
    suspend fun clusterByTime(windowMillis: Long = DEFAULT_BURST_WINDOW_MILLIS): List<ClusterGroup> =
        withContext(compute) {
            val candidates = insights.byKind(MediaKind.IMAGE.name).map { it.toCandidate() }
            val groups = ClusterPlanner.byTime(candidates, windowMillis)
            clusters.upsertAll(groups.map { it.toEntity() })
            groups
        }

    suspend fun clusterByFolder(): List<ClusterGroup> = withContext(compute) {
        val rows = insights.byKind(MediaKind.IMAGE.name)
        val candidates = rows.map { it.toCandidate() }
        val buckets = rows.associate { it.mediaId to it.bucketName }
        val groups = ClusterPlanner.byDeviceBucket(candidates, buckets)
        clusters.upsertAll(groups.map { it.toEntity() })
        groups
    }

    /**
     * Groups frames by where they were shot. Needs [enrichProvenance] to have run — a row that nobody
     * has opened has no coordinates, and the page says so instead of showing an empty map.
     */
    suspend fun clusterByLocation(
        radiusMeters: Double = GeoCluster.DEFAULT_RADIUS_METERS,
        minMembers: Int = GeoCluster.MIN_MEMBERS,
    ): List<ClusterGroup> = withContext(compute) {
        val candidates = insights.locatedByKind(MediaKind.IMAGE.name).map { it.toCandidate() }
        val groups = ClusterPlanner.byLocation(candidates, radiusMeters, minMembers) { latitude, longitude ->
            places.nameOf(latitude, longitude)
        }
        clusters.upsertAll(groups.map { it.toEntity() })
        groups
    }

    /** Whether a place name is on offer at all, so the UI can promise coordinates instead of a city. */
    val canNamePlaces: Boolean get() = places.isAvailable

    suspend fun membersOf(group: ClusterGroupEntity): List<MediaRef> = withContext(compute) {
        val ids = group.memberIds.split(',').mapNotNull { it.trim().toLongOrNull() }
        insights.byIds(ids).map { it.toMediaRef() }
    }

    /** Groups are recomputed from insights, so clearing them is cheap and always safe. */
    suspend fun clearClusters() = withContext(compute) {
        clusters.clear()
    }

    private suspend fun hashedInsights(): List<MediaInsightEntity> =
        insights.byKind(MediaKind.IMAGE.name).filter { it.dHash != null }

    private suspend fun provenanceOf(entity: MediaInsightEntity): PhotoProvenance {
        entity.path?.let { return exifProbe.readPath(it) }
        val uri = runCatching { android.net.Uri.parse(entity.uri) }.getOrNull() ?: return PhotoProvenance()
        return exifProbe.readUri(uri)
    }

    /** Folds an EXIF read into a row, including the category its camera evidence implies. */
    private fun MediaInsightEntity.withProvenance(provenance: PhotoProvenance): MediaInsightEntity {
        val decision = PhotoCategorizer.decide(
            PhotoEvidence(
                displayName = displayName,
                path = path,
                widthPx = if (widthPx > 0) widthPx else provenance.widthPx,
                heightPx = if (heightPx > 0) heightPx else provenance.heightPx,
                hasCameraExif = provenance.fromCamera,
                mediaStoreScreenshot = isScreenshot,
            ),
        )
        return copy(
            takenAtMillis = if (provenance.takenAtMillis > 0) provenance.takenAtMillis else takenAtMillis,
            latitude = provenance.latitude ?: latitude,
            longitude = provenance.longitude ?: longitude,
            cameraMake = provenance.make ?: cameraMake,
            cameraModel = provenance.model ?: cameraModel,
            category = decision.category.name,
            categoryReason = decision.reason,
            provenanceAtMillis = System.currentTimeMillis(),
        )
    }

    private fun MediaRef.toInsightEntity(previous: MediaInsightEntity?): MediaInsightEntity {
        // A re-import must not trade EXIF-backed evidence for a folder-name guess, and must not
        // classify videos with rules written for still images.
        val decision = if (kind == MediaKind.IMAGE && (previous == null || previous.provenanceAtMillis == 0L)) {
            PhotoCategorizer.decide(
                PhotoEvidence(
                    displayName = displayName,
                    path = path,
                    widthPx = width,
                    heightPx = height,
                    mediaStoreScreenshot = pathLooksLikeScreenshot,
                ),
            )
        } else {
            null
        }
        return MediaInsightEntity(
            mediaId = id,
            uri = uri,
            path = path,
            kind = kind.name,
            displayName = displayName,
            sizeBytes = sizeBytes,
            widthPx = width,
            heightPx = height,
            durationMillis = durationMillis,
            bucketId = bucketId,
            bucketName = bucketName,
            takenAtMillis = if (dateTakenMillis > 0) dateTakenMillis else previous?.takenAtMillis ?: 0L,
            dHash = previous?.dHash,
            laplacianVariance = previous?.laplacianVariance,
            meanLuma = previous?.meanLuma,
            highlightClipRatio = previous?.highlightClipRatio,
            shadowClipRatio = previous?.shadowClipRatio,
            uniqueLumaBuckets = previous?.uniqueLumaBuckets,
            isScreenshot = pathLooksLikeScreenshot || (previous?.isScreenshot ?: false),
            junkReasons = previous?.junkReasons,
            junkConfidence = previous?.junkConfidence ?: 0f,
            latitude = previous?.latitude,
            longitude = previous?.longitude,
            analyzedAtMillis = previous?.analyzedAtMillis ?: 0L,
            category = decision?.category?.name ?: previous?.category ?: PhotoCategory.NO_SOURCE.name,
            categoryReason = decision?.reason ?: previous?.categoryReason,
            cameraMake = previous?.cameraMake,
            cameraModel = previous?.cameraModel,
            provenanceAtMillis = previous?.provenanceAtMillis ?: 0L,
        )
    }

    private fun MediaInsightEntity.toCandidate() = ClusterCandidate(
        mediaId = mediaId,
        label = bucketName,
        sizeBytes = sizeBytes,
        perceptualHash = dHash,
        takenAtMillis = takenAtMillis,
        signals = if (analyzedAtMillis > 0) toSignals() else null,
        latitude = latitude,
        longitude = longitude,
    )

    private fun ClusterGroup.toEntity() = ClusterGroupEntity(
        id = id,
        basis = basis.name,
        label = label,
        keeperId = keeperId,
        totalBytes = totalBytes,
        reclaimableBytes = reclaimableBytes,
        memberIds = memberIds.joinToString(","),
        createdAtMillis = System.currentTimeMillis(),
    )

    private companion object {
        const val DEFAULT_BURST_WINDOW_MILLIS = 5 * 60 * 1000L
    }
}
