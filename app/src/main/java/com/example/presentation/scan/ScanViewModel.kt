package com.example.presentation.scan

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.cache.AppDatabase
import com.example.data.cache.ScanHistoryEntity
import com.example.domain.model.*
import com.example.domain.usecase.DeleteFilesUseCase
import com.example.domain.usecase.DeleteResult
import com.example.domain.usecase.FindDuplicatesUseCase
import com.example.services.ScanForegroundService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class ScanViewModel(
    private val context: Context,
    private val findDuplicatesUseCase: FindDuplicatesUseCase,
    private val deleteFilesUseCase: DeleteFilesUseCase,
    private val appDatabase: AppDatabase
) : ViewModel() {

    // ViewModel Factory class for manual DI instantiations
    class Factory(
        private val context: Context,
        private val findDuplicatesUseCase: FindDuplicatesUseCase,
        private val deleteFilesUseCase: DeleteFilesUseCase,
        private val appDatabase: AppDatabase
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ScanViewModel(context, findDuplicatesUseCase, deleteFilesUseCase, appDatabase) as T
        }
    }

    private val _uiState = MutableStateFlow<ScanUiState>(ScanUiState.Idle)
    val uiState: StateFlow<ScanUiState> = _uiState.asStateFlow()

    // Observable Local DB Scan History
    val scanHistory: StateFlow<List<ScanHistoryEntity>> = appDatabase.scanHistoryDao().getScanHistory()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Set of currently selected files mark for deletion (by Uri)
    private val _selectedUris = MutableStateFlow<Set<Uri>>(emptySet())
    val selectedUris: StateFlow<Set<Uri>> = _selectedUris.asStateFlow()

    // Configuration
    private val _scanConfig = MutableStateFlow(ScanConfig.DEFAULT)
    val scanConfig: StateFlow<ScanConfig> = _scanConfig.asStateFlow()

    private var activeScanCollectorJob: Job? = null

    init {
        // Collect progress from ScanForegroundService shared stream if active
        viewModelScope.launch {
            ScanForegroundService.scanProgressFlow.collect { progress ->
                handleProgressUpdate(progress)
            }
        }
    }

    fun updateConfig(config: ScanConfig) {
        _scanConfig.value = config
    }

    /**
     * Instigates folder or full storage duplicate examination via Foreground Service
     */
    fun startScan(folderUri: Uri?, mode: ScanMode) {
        _selectedUris.value = emptySet()
        _uiState.value = ScanUiState.Scanning("Initializing DeepDupe Engine...", 0f, 0, 0, "", System.currentTimeMillis())

        val intent = Intent(context, ScanForegroundService::class.java).apply {
            action = ScanForegroundService.ACTION_START_SCAN
            if (folderUri != null) {
                putExtra(ScanForegroundService.EXTRA_FOLDER_URI, folderUri.toString())
            }
            putExtra(ScanForegroundService.EXTRA_SCAN_MODE, mode.name)
            putExtra(ScanForegroundService.EXTRA_ENABLE_PARANOID, _scanConfig.value.enableByteVerification)
            
            val fileTypes = _scanConfig.value.fileTypeFilters.map { it.name }
            putStringArrayListExtra(ScanForegroundService.EXTRA_FILE_TYPES, ArrayList(fileTypes))
        }
        context.startService(intent)
    }

    fun cancelScan() {
        val intent = Intent(context, ScanForegroundService::class.java).apply {
            action = ScanForegroundService.ACTION_CANCEL_SCAN
        }
        context.startService(intent)
        _uiState.value = ScanUiState.Idle
    }

    private fun handleProgressUpdate(progress: ScanProgress) {
        _uiState.value = when (progress) {
            is ScanProgress.Collecting -> {
                ScanUiState.Scanning("Stage 1/3: Discovering and indexing filesystem...", 0.1f, 0, 0, "", System.currentTimeMillis())
            }
            is ScanProgress.Phase1Complete -> {
                ScanUiState.Scanning("Stage 1 Complete: Catalogued ${progress.total} items.", 0.3f, progress.total, 0, "Bucketing file lists...", System.currentTimeMillis())
            }
            is ScanProgress.PartialHashing -> {
                val ratio = if (progress.totalToHash > 0) progress.currentProgress.toFloat() / progress.totalToHash else 0f
                val mappedProgress = 0.3f + (ratio * 0.3f) // maps 30% -> 60%
                ScanUiState.Scanning(
                    "Stage 2/3: Filtering candidates via fast chunk signatures...",
                    mappedProgress,
                    progress.totalToHash,
                    progress.currentProgress,
                    progress.currentName,
                    System.currentTimeMillis()
                )
            }
            is ScanProgress.FullHashing -> {
                val ratio = if (progress.totalToHash > 0) progress.currentProgress.toFloat() / progress.totalToHash else 0f
                val mappedProgress = 0.6f + (ratio * 0.4f) // maps 60% -> 100%
                ScanUiState.Scanning(
                    "Stage 3/3: Running deep byte signature verification on survivors...",
                    mappedProgress,
                    progress.totalToHash,
                    progress.currentProgress,
                    progress.currentName,
                    System.currentTimeMillis()
                )
            }
            is ScanProgress.Complete -> {
                // Auto-populate initial selections to protect oldest/original copy
                val initialSelections = selectDuplicatesAutomatically(progress.result.groups, SelectionStrategy.KEEP_OLDEST)
                _selectedUris.value = initialSelections
                ScanUiState.Done(progress.result)
            }
            is ScanProgress.Error -> {
                ScanUiState.Error(progress.message)
            }
            is ScanProgress.Cancelled -> {
                ScanUiState.Idle
            }
            else -> _uiState.value
        }
    }

    fun toggleFileSelection(uri: Uri) {
        val current = _selectedUris.value.toMutableSet()
        if (current.contains(uri)) {
            current.remove(uri)
        } else {
            current.add(uri)
        }
        _selectedUris.value = current
    }

    enum class SelectionStrategy {
        KEEP_OLDEST, KEEP_NEWEST, KEEP_ORIGINAL_NAME
    }

    /**
     * Applies standard auto-selection pattern across all results groups.
     */
    fun applyPresetSelection(strategy: SelectionStrategy) {
        val state = _uiState.value
        if (state is ScanUiState.Done) {
            _selectedUris.value = selectDuplicatesAutomatically(state.result.groups, strategy)
        }
    }

    private fun selectDuplicatesAutomatically(groups: List<DuplicateGroup>, strategy: SelectionStrategy): Set<Uri> {
        val selections = mutableSetOf<Uri>()
        val copyPatterns = Regex("""[\s_-]?(copy|\d+|duplicate|backup|bak|\(\d+\))""", RegexOption.IGNORE_CASE)

        groups.forEach { group ->
            if (group.files.size < 2) return@forEach
            
            val keeper = when (strategy) {
                SelectionStrategy.KEEP_OLDEST -> {
                    group.files.minByOrNull { it.lastModified }
                }
                SelectionStrategy.KEEP_NEWEST -> {
                    group.files.maxByOrNull { it.lastModified }
                }
                SelectionStrategy.KEEP_ORIGINAL_NAME -> {
                    // Keeper is one with NO copy patterns suffix (returns priority 0 vs copy indices 1)
                    group.files.minByOrNull { file ->
                        if (copyPatterns.containsMatchIn(file.name)) 1 else 0
                    }
                }
            }

            // All files except keeper are selected for duplicate cleanup
            group.files.forEach { file ->
                if (file.uri != keeper?.uri) {
                    selections.add(file.uri)
                }
            }
        }
        return selections
    }

    fun executeCleanup() {
        val state = _uiState.value
        if (state !is ScanUiState.Done) return

        val urisToDelete = _selectedUris.value.toList()
        if (urisToDelete.isEmpty()) return

        // Build file sizes map for total reclaim calculations
        val sizeMap = state.result.groups.flatMap { it.files }.associate { it.uri to it.size }

        _uiState.value = ScanUiState.Deleting(urisToDelete.size)

        viewModelScope.launch {
            val result = deleteFilesUseCase.execute(urisToDelete, sizeMap)
            
            // Re-fetch remaining duplicate lists or update UI output details
            val remainingGroups = state.result.groups.map { group ->
                val remainingFiles = group.files.filter { file -> !urisToDelete.contains(file.uri) }
                DuplicateGroup(
                    id = group.id,
                    contentHash = group.contentHash,
                    files = remainingFiles,
                    totalWastedBytes = if (remainingFiles.size > 1) (remainingFiles.size - 1) * remainingFiles.first().size else 0L
                )
            }.filter { it.files.size >= 2 }

            val remainingDuplicates = remainingGroups.sumOf { it.files.size }
            val remainingReclaimable = remainingGroups.sumOf { it.totalWastedBytes }

            val updatedResult = ScanResult(
                groups = remainingGroups,
                totalFilesScanned = state.result.totalFilesScanned,
                totalDuplicatesFound = remainingDuplicates,
                totalReclaimableBytes = remainingReclaimable,
                scanDurationMs = state.result.scanDurationMs,
                scannedUri = state.result.scannedUri,
                timestamp = state.result.timestamp
            )

            _selectedUris.value = emptySet()
            _uiState.value = ScanUiState.Done(updatedResult)
        }
    }

    fun resetState() {
        _uiState.value = ScanUiState.Idle
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            appDatabase.scanHistoryDao().clearHistory()
        }
    }
}

sealed class ScanUiState {
    object Idle : ScanUiState()
    data class Scanning(
        val stageText: String,
        val progress: Float,
        val totalToProcess: Int,
        val currentProgress: Int,
        val currentFileName: String,
        val startTimeMs: Long
    ) : ScanUiState()
    data class Done(val result: ScanResult) : ScanUiState()
    data class Deleting(val itemsCount: Int) : ScanUiState()
    data class Error(val message: String) : ScanUiState()
}
