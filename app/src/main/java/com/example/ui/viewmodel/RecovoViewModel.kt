package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.IntegrityTier
import com.example.data.local.MediaCategory
import com.example.data.local.MountedFolderEntity
import com.example.data.local.RecovoDatabase
import com.example.data.local.RecovoPreferences
import com.example.data.local.RecovoSettings
import com.example.data.local.RecoveredFileEntity
import com.example.data.local.ScanMode
import com.example.data.local.ScanSessionEntity
import com.example.data.repository.RecovoRepository
import com.example.data.repository.StorageTelemetry
import com.example.engine.DeepScanEngine
import com.example.engine.LiveScanProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class RecovoTab(val route: String) {
    SCANNER("scanner"),
    RECOVERED("recovered"),
    VAULT("vault"),
    ENGINE("engine")
}

enum class IntegrityFilter(val label: String) {
    ALL("All"),
    INTACT("Intact 80%+"),
    REPAIRABLE("Repairable"),
    CARVED("Carved"),
    DUPLICATES("Duplicates")
}

data class FilterState(
    val searchQuery: String = "",
    val selectedCategory: MediaCategory? = null,
    val integrityFilter: IntegrityFilter = IntegrityFilter.ALL,
    val isGridView: Boolean = false
)

class RecovoViewModel(application: Application) : AndroidViewModel(application) {

    private val database = RecovoDatabase.getInstance(application)
    private val preferences = RecovoPreferences(application)
    private val scanEngine = DeepScanEngine(application)
    private val repository = RecovoRepository(
        context = application,
        dao = database.recovoDao(),
        preferences = preferences,
        scanEngine = scanEngine
    )

    private val _selectedTab = MutableStateFlow(RecovoTab.SCANNER)
    val selectedTab: StateFlow<RecovoTab> = _selectedTab.asStateFlow()

    private val _selectedScanMode = MutableStateFlow(ScanMode.ULTRA)
    val selectedScanMode: StateFlow<ScanMode> = _selectedScanMode.asStateFlow()

    private val _liveScanProgress = MutableStateFlow(LiveScanProgress())
    val liveScanProgress: StateFlow<LiveScanProgress> = _liveScanProgress.asStateFlow()

    private val _filterState = MutableStateFlow(FilterState())
    val filterState: StateFlow<FilterState> = _filterState.asStateFlow()

    private val _selectedFileIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedFileIds: StateFlow<Set<Long>> = _selectedFileIds.asStateFlow()

    private val _inspectedFile = MutableStateFlow<RecoveredFileEntity?>(null)
    val inspectedFile: StateFlow<RecoveredFileEntity?> = _inspectedFile.asStateFlow()

    private val _pendingExportItems = MutableStateFlow<List<RecoveredFileEntity>>(emptyList())
    val pendingExportItems: StateFlow<List<RecoveredFileEntity>> = _pendingExportItems.asStateFlow()

    private val _storageTelemetry = MutableStateFlow(repository.readStorageTelemetry())
    val storageTelemetry: StateFlow<StorageTelemetry> = _storageTelemetry.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    val settings: StateFlow<RecovoSettings> = repository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = RecovoSettings()
    )

    val allRecoveredFiles: StateFlow<List<RecoveredFileEntity>> = repository.recoveredFiles.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val restoredFiles: StateFlow<List<RecoveredFileEntity>> = repository.restoredFiles.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val scanSessions: StateFlow<List<ScanSessionEntity>> = repository.scanSessions.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val mountedFolders: StateFlow<List<MountedFolderEntity>> = repository.mountedFolders.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val filteredRecoveredFiles: StateFlow<List<RecoveredFileEntity>> = combine(
        allRecoveredFiles,
        _filterState
    ) { files, filter ->
        files.filter { item ->
            val matchesQuery = filter.searchQuery.isBlank() ||
                item.displayName.contains(filter.searchQuery, ignoreCase = true) ||
                item.detectedFormat.contains(filter.searchQuery, ignoreCase = true) ||
                item.originalPath.contains(filter.searchQuery, ignoreCase = true) ||
                item.magicHex.contains(filter.searchQuery, ignoreCase = true)

            val matchesCategory = filter.selectedCategory == null ||
                item.category == filter.selectedCategory.name

            val matchesIntegrity = when (filter.integrityFilter) {
                IntegrityFilter.ALL -> true
                IntegrityFilter.INTACT -> item.integrityTier == IntegrityTier.INTACT.name
                IntegrityFilter.REPAIRABLE -> item.integrityTier == IntegrityTier.REPAIRABLE.name
                IntegrityFilter.CARVED -> item.isCarvedStream
                IntegrityFilter.DUPLICATES -> item.isDuplicate
            }
            matchesQuery && matchesCategory && matchesIntegrity
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private var scanJob: Job? = null

    fun selectTab(tab: RecovoTab) {
        _selectedTab.value = tab
        if (tab == RecovoTab.ENGINE || tab == RecovoTab.VAULT) {
            refreshStorageTelemetry()
        }
    }

    fun selectScanMode(mode: ScanMode) {
        if (!_liveScanProgress.value.isScanning) {
            _selectedScanMode.value = mode
        }
    }

    fun startScan() {
        if (_liveScanProgress.value.isScanning) return
        val mode = _selectedScanMode.value
        _selectedFileIds.value = emptySet()

        scanJob = viewModelScope.launch {
            try {
                val session = repository.executeScan(mode) { progress ->
                    _liveScanProgress.value = progress
                }
                refreshStorageTelemetry()
                val msg = if (session.recoverableFound > 0) {
                    "${mode.displayName} complete · Found ${session.recoverableFound} items" +
                        if (session.carvedStreamsFound > 0) " (${session.carvedStreamsFound} carved)" else ""
                } else {
                    "${mode.displayName} complete · Mount a folder or tap Seed Test Files to inspect artifacts"
                }
                _snackbarEvents.tryEmit(msg)
                if (session.recoverableFound > 0) {
                    _selectedTab.value = RecovoTab.RECOVERED
                }
            } catch (_: CancellationException) {
                _liveScanProgress.update {
                    it.copy(isScanning = false, currentStage = "Scan Stopped")
                }
                _snackbarEvents.tryEmit("Scan stopped by user")
            } catch (e: Exception) {
                _liveScanProgress.update {
                    it.copy(isScanning = false, currentStage = "Scan interrupted")
                }
                _snackbarEvents.tryEmit("Scan error: ${e.message ?: "Unable to read partition"}")
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
    }

    fun onFolderMounted(treeUri: Uri) {
        viewModelScope.launch {
            val mounted = repository.mountSafFolder(treeUri)
            _snackbarEvents.tryEmit("Mounted '${mounted.displayName}' for offline deep scan")
        }
    }

    fun unmountFolder(treeUri: String) {
        viewModelScope.launch {
            repository.unmountSafFolder(treeUri)
            _snackbarEvents.tryEmit("Folder removed from scan targets")
        }
    }

    fun protectSelectedMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val count = repository.protectMediaUris(uris)
            refreshStorageTelemetry()
            _snackbarEvents.tryEmit("Protected $count file(s) in local Recycle Shield")
        }
    }

    fun seedRecoveryLabAndScan() {
        viewModelScope.launch {
            val count = repository.seedRecoveryLabSamples()
            refreshStorageTelemetry()
            _snackbarEvents.tryEmit("Created $count real binary test artifacts — starting Ultra Scan")
            _selectedScanMode.value = ScanMode.ULTRA
            startScan()
        }
    }

    fun updateSearchQuery(query: String) {
        _filterState.update { it.copy(searchQuery = query) }
    }

    fun selectCategoryFilter(category: MediaCategory?) {
        _filterState.update { it.copy(selectedCategory = category) }
    }

    fun selectIntegrityFilter(filter: IntegrityFilter) {
        _filterState.update { it.copy(integrityFilter = filter) }
    }

    fun toggleGridView() {
        _filterState.update { it.copy(isGridView = !it.isGridView) }
    }

    fun toggleFileSelection(id: Long) {
        _selectedFileIds.update { current ->
            if (id in current) current - id else current + id
        }
    }

    fun selectAllFiltered() {
        _selectedFileIds.value = filteredRecoveredFiles.value.map { it.id }.toSet()
    }

    fun clearSelection() {
        _selectedFileIds.value = emptySet()
    }

    fun inspectFile(file: RecoveredFileEntity?) {
        _inspectedFile.value = file
    }

    fun restoreSingleFile(file: RecoveredFileEntity) {
        viewModelScope.launch {
            val restored = repository.restoreFiles(listOf(file))
            refreshStorageTelemetry()
            if (restored > 0) {
                _inspectedFile.value = null
                _snackbarEvents.tryEmit("Restored '${file.displayName}' to Offline Vault")
            } else {
                _snackbarEvents.tryEmit("Unable to restore '${file.displayName}'")
            }
        }
    }

    fun restoreSelectedFiles() {
        val ids = _selectedFileIds.value
        if (ids.isEmpty()) return
        val targets = allRecoveredFiles.value.filter { it.id in ids }
        viewModelScope.launch {
            val count = repository.restoreFiles(targets)
            _selectedFileIds.value = emptySet()
            refreshStorageTelemetry()
            _snackbarEvents.tryEmit("Restored $count of ${targets.size} file(s) to Offline Vault")
        }
    }

    fun queueExport(items: List<RecoveredFileEntity>) {
        _pendingExportItems.value = items
    }

    fun completeExportToSafFolder(destinationTreeUri: Uri) {
        val items = _pendingExportItems.value
        _pendingExportItems.value = emptyList()
        if (items.isEmpty()) return
        viewModelScope.launch {
            val exported = repository.exportFilesToFolder(items, destinationTreeUri)
            _selectedFileIds.value = emptySet()
            _inspectedFile.value = null
            _snackbarEvents.tryEmit("Exported $exported file(s) to chosen device folder")
        }
    }

    fun deleteVaultEntry(item: RecoveredFileEntity) {
        viewModelScope.launch {
            repository.deleteVaultEntry(item)
            refreshStorageTelemetry()
            _snackbarEvents.tryEmit("Removed '${item.displayName}' from Vault")
        }
    }

    fun setCarveEmbeddedStreams(enabled: Boolean) {
        viewModelScope.launch { repository.setCarveEmbeddedStreams(enabled) }
    }

    fun setAutoRepairExtensions(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoRepairExtensions(enabled) }
    }

    fun setFlagDuplicates(enabled: Boolean) {
        viewModelScope.launch { repository.setFlagDuplicates(enabled) }
    }

    fun setDarkThemeEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setDarkThemeEnabled(enabled) }
    }

    fun refreshStorageTelemetry() {
        _storageTelemetry.value = repository.readStorageTelemetry()
    }
}
