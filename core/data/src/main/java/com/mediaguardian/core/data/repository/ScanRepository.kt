package com.mediaguardian.core.data.repository

import com.mediaguardian.core.common.MediaGuardianConfig
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.ScanPhase
import com.mediaguardian.core.common.model.ScanProgress
import com.mediaguardian.core.common.model.ScanSummary
import com.mediaguardian.core.storage.di.ScanScope
import com.mediaguardian.core.storage.permission.StorageAccessManager
import com.mediaguardian.core.storage.scan.FileSystemScanEngine
import com.mediaguardian.core.storage.scan.MediaStoreScanEngine
import com.mediaguardian.core.storage.scan.ScanEvent
import com.mediaguardian.core.storage.scan.ScanRequest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Drives one scan at a time and keeps the resulting snapshot consistent: batches reach Room before
 * the run row is marked finished, so a crash mid-walk leaves a partial index rather than a hole.
 */
@Singleton
class ScanRepository @Inject constructor(
    private val fileSystem: FileSystemScanEngine,
    private val mediaStore: MediaStoreScanEngine,
    private val accessManager: StorageAccessManager,
    private val index: FileIndexRepository,
    private val liveTree: LiveTreeRepository,
    @ScanScope private val scope: CoroutineScope,
) {

    private val _phase = MutableStateFlow<ScanPhase>(ScanPhase.Idle)
    val phase: StateFlow<ScanPhase> = _phase.asStateFlow()

    private var job: Job? = null

    fun start(rootPath: String, includeAppSpecificDirs: Boolean = false) {
        if (job?.isActive == true) return

        val snapshot = accessManager.snapshot()
        val engine = when (snapshot.mode) {
            AccessMode.WHOLE_VOLUME -> fileSystem
            else -> mediaStore
        }
        val startedAt = System.currentTimeMillis()

        job = scope.launch {
            liveTree.begin(runRoot = rootPath, mode = snapshot.mode)
            val runId = index.startRun(rootPath, snapshot.mode, startedAt)
            var summary: ScanSummary? = null

            engine.scan(
                ScanRequest(
                    rootPath = rootPath,
                    mode = snapshot.mode,
                    maxDepth = MediaGuardianConfig.MAX_SCAN_DEPTH,
                    includeAppSpecificDirs = includeAppSpecificDirs,
                    // The live picture is only as fresh as this cadence, so it ticks with the
                    // progress stream rather than with the much larger Room write batches.
                    liveDirsEveryFiles = MediaGuardianConfig.PROGRESS_EVERY_ENTRIES,
                ),
            ).collect { event ->
                when (event) {
                    is ScanEvent.Progress -> _phase.value = ScanPhase.Walking(event.progress)
                    is ScanEvent.Entries -> index.append(runId, event.entries)
                    // Room only learns directories at the end of the walk, so the live treemap
                    // reads the tree this call feeds instead of the index. See ADR-0004.
                    is ScanEvent.LiveDirs -> liveTree.merge(event.dirs)
                    is ScanEvent.Completed -> {
                        summary = event.summary
                        liveTree.finish()
                        index.complete(
                            runId = runId,
                            summary = event.summary,
                            partial = snapshot.mode != AccessMode.WHOLE_VOLUME,
                        )
                        _phase.value = ScanPhase.Indexed(runId, event.summary.asProgress(startedAt))
                    }
                    is ScanEvent.Failed -> {
                        liveTree.finish()
                        _phase.value = ScanPhase.Failed(event.reason)
                    }
                }
            }

            // Collecting to completion without a summary means cancellation or a stopped upstream.
            if (summary == null && _phase.value !is ScanPhase.Failed) {
                liveTree.finish()
                _phase.value = ScanPhase.Failed("扫描中断")
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        liveTree.finish()
        if (_phase.value is ScanPhase.Walking) _phase.value = ScanPhase.Idle
    }

    fun latestAccessMode(): AccessMode = accessManager.snapshot().mode
}

private fun ScanSummary.asProgress(startedAtMillis: Long) = ScanProgress(
    visitedFiles = fileCount,
    visitedDirectories = directoryCount,
    scannedBytes = totalBytes,
    currentPath = rootPath,
    startedAtMillis = startedAtMillis,
)
