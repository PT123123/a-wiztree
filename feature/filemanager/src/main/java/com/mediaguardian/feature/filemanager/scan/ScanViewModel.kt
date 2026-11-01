package com.mediaguardian.feature.filemanager.scan

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaguardian.core.common.model.AccessMode
import com.mediaguardian.core.common.model.FileEntry
import com.mediaguardian.core.common.model.ScanPhase
import com.mediaguardian.core.data.db.ScanRunEntity
import com.mediaguardian.core.data.repository.FileIndexRepository
import com.mediaguardian.core.data.repository.ScanRepository
import com.mediaguardian.core.storage.permission.AccessSnapshot
import com.mediaguardian.core.storage.permission.StorageAccessManager
import com.mediaguardian.core.storage.volume.StorageVolume
import com.mediaguardian.core.storage.volume.VolumeProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ScanUiState(
    val snapshot: AccessSnapshot = AccessSnapshot(AccessMode.NONE, false, false, false),
    val volumes: List<StorageVolume> = emptyList(),
    val phase: ScanPhase = ScanPhase.Idle,
    val lastRun: ScanRunEntity? = null,
    val largestFiles: List<FileEntry> = emptyList(),
    val includeAppSpecificDirs: Boolean = false,
) {
    val scanning: Boolean get() = phase is ScanPhase.Walking
    val canOpenExplorer: Boolean get() = lastRun != null && largestFiles.isNotEmpty()
}

/**
 * Owns the "get an index" half of the file manager: which volume, which access mode, how far the
 * walk has got, and what the previous index said.
 */
@HiltViewModel
class ScanViewModel @Inject constructor(
    private val scanRepository: ScanRepository,
    private val indexRepository: FileIndexRepository,
    private val accessManager: StorageAccessManager,
    private val volumeProvider: VolumeProvider,
) : ViewModel() {

    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state.asStateFlow()

    init {
        _state.update { it.copy(snapshot = accessManager.snapshot(), volumes = volumeProvider.detect()) }
        viewModelScope.launch {
            scanRepository.phase.collect { phase -> _state.update { it.copy(phase = phase) } }
        }
        viewModelScope.launch { restoreLastRun() }
    }

    /** Called when the user returns from the all-files settings page, which has no result code. */
    fun refreshAccess() {
        _state.update { it.copy(snapshot = accessManager.snapshot(), volumes = volumeProvider.detect()) }
    }

    fun restoreLastRun() = viewModelScope.launch {
        val run = indexRepository.latestRun() ?: return@launch
        _state.update { it.copy(lastRun = run) }
        if (run.totalBytes > 0) {
            _state.update { state -> state.copy(largestFiles = indexRepository.largestFiles(run.id, TOP_FILES)) }
        }
    }

    fun startScan(rootPath: String) {
        scanRepository.start(rootPath, _state.value.includeAppSpecificDirs)
    }

    fun cancelScan() = scanRepository.cancel()

    fun setIncludeAppSpecificDirs(include: Boolean) {
        _state.update { it.copy(includeAppSpecificDirs = include) }
    }

    /**
     * The settings page has no result code, so the screen opens it and calls [refreshAccess] when
     * the user comes back. The list page is the fallback for skins without the per-app page.
     */
    fun allFilesAccessIntent(): Intent =
        accessManager.allFilesAccessIntent() ?: accessManager.allFilesAccessListIntent()

    fun missingMediaPermissions(): List<String> = accessManager.missingMediaPermissions().toList()

    private companion object {
        const val TOP_FILES = 60
    }
}
