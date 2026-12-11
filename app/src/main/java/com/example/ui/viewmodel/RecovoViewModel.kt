package com.example.ui.viewmodel

import android.app.Application
import android.app.PendingIntent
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
import com.example.data.local.isDeletedOrOrphaned
import com.example.data.repository.RecovoRepository
import com.example.data.repository.StorageTelemetry
import com.example.engine.AgeBucket
import com.example.engine.DeepScanEngine
import com.example.engine.DiscoveredSource
import com.example.engine.LiveScanProgress
import com.example.engine.ScanFilterConfig
import com.example.engine.ShadowBinStatus
import com.example.engine.ShadowRecycleBinManager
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
    SETTINGS("settings")
}

enum class IntegrityFilter(val label: String) {
    ALL("All"),
    DELETED_OR_ORPHANED("Deleted / Orphaned"),
    SYSTEM_TRASH("System Trash"),
    SHADOW_BIN("Shadow Bin"),
    CARVED("Carved"),
    INTACT("Intact 80%+"),
    REPAIRABLE("Repairable"),
    DUPLICATES("Duplicates")
}

enum class TimeRangeFilter(val label: String) {
    ALL_TIME("All Dates"),
    LAST_7_DAYS("7 Days"),
    LAST_30_DAYS("30 Days"),
    MONTHS_AGO("Months Ago"),
    ONE_TO_TWO_YEARS("1–2 Years"),
    MULTI_YEAR("2+ Years Old")
}

enum class SortOrder(val label: String) {
    INTEGRITY_DESC("Highest Integrity"),
    OLDEST_FIRST("Oldest First (Years)"),
    NEWEST_FIRST("Newest First"),
    LARGEST_FIRST("Largest First")
}

data class FilterState(
    val searchQuery: String = "",
    val selectedCategory: MediaCategory? = null,
    val selectedSourceApp: String? = null,
    val integrityFilter: IntegrityFilter = IntegrityFilter.ALL,
    val timeRangeFilter: TimeRangeFilter = TimeRangeFilter.ALL_TIME,
    val sortOrder: SortOrder = SortOrder.INTEGRITY_DESC,
    val isGridView: Boolean = false
)

class RecovoViewModel(application: Application) : AndroidViewModel(application) {

    private val database = RecovoDatabase.getInstance(application)
    private val preferences = RecovoPreferences(application)
    private val shadowRecycleBin = ShadowRecycleBinManager(application)
    private val scanEngine = DeepScanEngine(application, shadowRecycleBin)
    private val repository = RecovoRepository(
        context = application,
        dao = database.recovoDao(),
        preferences = preferences,
        scanEngine = scanEngine,
        shadowRecycleBin = shadowRecycleBin
    )

    private val _selectedTab = MutableStateFlow(RecovoTab.SCANNER)
    val selectedTab: StateFlow<RecovoTab> = _selectedTab.asStateFlow()

    private val _selectedScanMode = MutableStateFlow(ScanMode.DEEPEST)
    val selectedScanMode: StateFlow<ScanMode> = _selectedScanMode.asStateFlow()

    private val _targetMediaFocus = MutableStateFlow<MediaCategory?>(null)
    val targetMediaFocus: StateFlow<MediaCategory?> = _targetMediaFocus.asStateFlow()

    private val _discoveredSources = MutableStateFlow<List<DiscoveredSource>>(emptyList())
    val discoveredSources: StateFlow<List<DiscoveredSource>> = _discoveredSources.asStateFlow()

    private val _isProbingSources = MutableStateFlow(false)
    val isProbingSources: StateFlow<Boolean> = _isProbingSources.asStateFlow()

    private val _liveScanProgress = MutableStateFlow(LiveScanProgress())
    val liveScanProgress: StateFlow<LiveScanProgress> = _liveScanProgress.asStateFlow()

    private val _filterState = MutableStateFlow(FilterState())
    val filterState: StateFlow<FilterState> = _filterState.asStateFlow()

    private val _selectedFileIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedFileIds: StateFlow<Set<Long>> = _selectedFileIds.asStateFlow()

    private val _inspectedFile = MutableStateFlow<RecoveredFileEntity?>(null)
    val inspectedFile: StateFlow<RecoveredFileEntity?> = _inspectedFile.asStateFlow()

    private val _pendingExportItems = MutableStateFlow<List<RecoveredFileEntity>>(emptyList())
    private val _pendingTrashRestoreItems = MutableStateFlow<List<RecoveredFileEntity>>(emptyList())

    private val _storageTelemetry = MutableStateFlow(repository.readStorageTelemetry())
    val storageTelemetry: StateFlow<StorageTelemetry> = _storageTelemetry.asStateFlow()

    private val _hasAllFilesAccess = MutableStateFlow(repository.hasAllFilesAccess())
    val hasAllFilesAccess: StateFlow<Boolean> = _hasAllFilesAccess.asStateFlow()

    val shadowBinStatus: StateFlow<ShadowBinStatus> = repository.shadowBinStatus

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

    val availableSourceApps: StateFlow<List<String>> = allRecoveredFiles.combine(_filterState) { files, _ ->
        files.map { it.sourceApp }.distinct().sorted()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val filteredRecoveredFiles: StateFlow<List<RecoveredFileEntity>> = combine(
        allRecoveredFiles,
        _filterState
    ) { files, filter ->
        val filtered = files.filter { item ->
            val matchesQuery = filter.searchQuery.isBlank() ||
                item.displayName.contains(filter.searchQuery, ignoreCase = true) ||
                item.detectedFormat.contains(filter.searchQuery, ignoreCase = true) ||
                item.originalPath.contains(filter.searchQuery, ignoreCase = true) ||
                item.magicHex.contains(filter.searchQuery, ignoreCase = true) ||
                item.dateSource.contains(filter.searchQuery, ignoreCase = true) ||
                item.relativeAgeLabel.contains(filter.searchQuery, ignoreCase = true) ||
                item.sourceApp.contains(filter.searchQuery, ignoreCase = true) ||
                (item.cameraDevice?.contains(filter.searchQuery, ignoreCase = true) == true)

            val matchesCategory = filter.selectedCategory == null ||
                item.category == filter.selectedCategory.name

            val matchesSourceApp = filter.selectedSourceApp == null ||
                item.sourceApp.equals(filter.selectedSourceApp, ignoreCase = true)

            val matchesIntegrity = when (filter.integrityFilter) {
                IntegrityFilter.ALL -> true
                IntegrityFilter.DELETED_OR_ORPHANED -> item.isDeletedOrOrphaned()
                IntegrityFilter.SYSTEM_TRASH -> item.isSystemTrash
                IntegrityFilter.SHADOW_BIN -> item.recoveryOrigin.startsWith("Shadow")
                IntegrityFilter.INTACT -> item.integrityTier == IntegrityTier.INTACT.name
                IntegrityFilter.REPAIRABLE -> item.integrityTier == IntegrityTier.REPAIRABLE.name || item.canBinaryRepair
                IntegrityFilter.CARVED -> item.isCarvedStream
                IntegrityFilter.DUPLICATES -> item.isDuplicate
            }

            val matchesTime = when (filter.timeRangeFilter) {
                TimeRangeFilter.ALL_TIME -> true
                TimeRangeFilter.LAST_7_DAYS -> item.ageBucket == AgeBucket.LAST_7_DAYS.name
                TimeRangeFilter.LAST_30_DAYS -> item.ageBucket in setOf(AgeBucket.LAST_7_DAYS.name, AgeBucket.LAST_30_DAYS.name)
                TimeRangeFilter.MONTHS_AGO -> item.ageBucket == AgeBucket.MONTHS_AGO.name
                TimeRangeFilter.ONE_TO_TWO_YEARS -> item.ageBucket == AgeBucket.ONE_TO_TWO_YEARS.name
                TimeRangeFilter.MULTI_YEAR -> item.ageBucket == AgeBucket.MULTI_YEAR.name
            }

            matchesQuery && matchesCategory && matchesSourceApp && matchesIntegrity && matchesTime
        }

        when (filter.sortOrder) {
            SortOrder.INTEGRITY_DESC -> filtered.sortedWith(
                compareByDescending<RecoveredFileEntity> { it.integrityScore }
                    .thenByDescending { it.effectiveDateMillis }
            )
            SortOrder.OLDEST_FIRST -> filtered.sortedBy { it.effectiveDateMillis }
            SortOrder.NEWEST_FIRST -> filtered.sortedByDescending { it.effectiveDateMillis }
            SortOrder.LARGEST_FIRST -> filtered.sortedByDescending { it.sizeBytes }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private var scanJob: Job? = null

    init {
        viewModelScope.launch {
            repository.settings.collect { current ->
                if (current.shadowBinEnabled) {
                    repository.startShadowMonitoring()
                } else {
                    repository.stopShadowMonitoring()
                }
            }
        }
        refreshDiscoveredSources()
    }

    override fun onCleared() {
        super.onCleared()
        repository.stopShadowMonitoring()
    }

    fun refreshDiscoveredSources() {
        viewModelScope.launch {
            _isProbingSources.value = true
            _discoveredSources.value = repository.discoverStorageSources()
            _isProbingSources.value = false
        }
    }

    fun refreshPermissionsAndObserver() {
        val granted = repository.hasAllFilesAccess()
        val previouslyGranted = _hasAllFilesAccess.value
        _hasAllFilesAccess.value = granted
        if (settings.value.shadowBinEnabled) {
            repository.startShadowMonitoring()
        }
        refreshDiscoveredSources()
        if (granted && !previouslyGranted) {
            _snackbarEvents.tryEmit("All Files Access granted · Deepest multi-year cache & SD source radar unlocked")
        }
    }

    fun snapshotShadowBinNow() {
        viewModelScope.launch {
            val captured = repository.snapshotShadowBinNow()
            val msg = if (captured > 0) {
                "Saved $captured new shadow backup(s) into Shadow Recycle Bin"
            } else {
                "Shadow Recycle Bin is up to date"
            }
            _snackbarEvents.tryEmit(msg)
        }
    }

    fun prepareSystemTrashRestore(items: List<RecoveredFileEntity>): PendingIntent? {
        val trashItems = items.filter { it.isSystemTrash }
        if (trashItems.isEmpty()) return null
        val intent = repository.buildSystemTrashRestoreIntent(trashItems)
        if (intent != null) {
            _pendingTrashRestoreItems.value = trashItems
        } else {
            _snackbarEvents.tryEmit("System un-trash requires Android 11+ MediaStore permission")
        }
        return intent
    }

    fun onSystemTrashRestoreResult(succeeded: Boolean) {
        val items = _pendingTrashRestoreItems.value
        _pendingTrashRestoreItems.value = emptyList()
        if (succeeded && items.isNotEmpty()) {
            viewModelScope.launch {
                repository.markSystemTrashItemsRestored(items)
                _inspectedFile.value = null
                _selectedFileIds.value = emptySet()
                _snackbarEvents.tryEmit("Restored ${items.size} file(s) from Android System Trash!")
            }
        }
    }

    fun selectTab(tab: RecovoTab) {
        _selectedTab.value = tab
        if (tab == RecovoTab.SETTINGS || tab == RecovoTab.VAULT) {
            refreshStorageTelemetry()
        }
    }

    fun selectScanMode(mode: ScanMode) {
        if (!_liveScanProgress.value.isScanning) {
            _selectedScanMode.value = mode
        }
    }

    fun selectTargetMediaFocus(category: MediaCategory?) {
        if (!_liveScanProgress.value.isScanning) {
            _targetMediaFocus.value = category
        }
    }

    fun startScan(targetedSource: DiscoveredSource? = null) {
        if (_liveScanProgress.value.isScanning) return
        val mode = if (targetedSource != null) ScanMode.DEEPEST else _selectedScanMode.value
        if (targetedSource != null) {
            _selectedScanMode.value = ScanMode.DEEPEST
        }
        _selectedFileIds.value = emptySet()

        val filter = ScanFilterConfig(
            targetMediaFocus = _targetMediaFocus.value,
            minFileSizeBytes = settings.value.minFileSizeKb * 1024L,
            targetedSource = targetedSource
        )

        scanJob = viewModelScope.launch {
            try {
                val session = repository.executeScan(mode, filter) { progress ->
                    _liveScanProgress.value = progress
                }
                refreshStorageTelemetry()
                refreshDiscoveredSources()
                val label = targetedSource?.name ?: mode.displayName
                val msg = if (session.recoverableFound > 0) {
                    "$label complete · Found ${session.recoverableFound} items" +
                        if (session.carvedStreamsFound > 0) " (${session.carvedStreamsFound} carved)" else ""
                } else {
                    "$label complete · No matching files found with current filter"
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
            _snackbarEvents.tryEmit("Protected $count file(s) in Recycle Shield & Shadow Bin")
        }
    }

    fun seedRecoveryLabAndScan() {
        viewModelScope.launch {
            val count = repository.seedRecoveryLabSamples()
            refreshStorageTelemetry()
            _snackbarEvents.tryEmit("Created $count multi-year test artifacts — starting Deepest Scan")
            _selectedScanMode.value = ScanMode.DEEPEST
            startScan()
        }
    }

    fun updateSearchQuery(query: String) {
        _filterState.update { it.copy(searchQuery = query) }
    }

    fun selectCategoryFilter(category: MediaCategory?) {
        _filterState.update { it.copy(selectedCategory = category) }
    }

    fun selectSourceAppFilter(sourceApp: String?) {
        _filterState.update { it.copy(selectedSourceApp = sourceApp) }
    }

    fun selectIntegrityFilter(filter: IntegrityFilter) {
        _filterState.update { it.copy(integrityFilter = filter) }
    }

    fun selectTimeRangeFilter(timeRange: TimeRangeFilter) {
        _filterState.update { it.copy(timeRangeFilter = timeRange) }
    }

    fun cycleSortOrder() {
        _filterState.update { current ->
            val values = SortOrder.entries
            val next = values[(values.indexOf(current.sortOrder) + 1) % values.size]
            current.copy(sortOrder = next)
        }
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

    fun repairAndRestoreSingleFile(file: RecoveredFileEntity) {
        viewModelScope.launch {
            try {
                val result = repository.repairAndRestoreSingleFile(file)
                refreshStorageTelemetry()
                _inspectedFile.value = null
                val patches = result.report.actionsApplied.size
                _snackbarEvents.tryEmit(
                    "Binary Repair complete ($patches patch${if (patches == 1) "" else "es"}) · Integrity ${result.updatedScore}% · Saved to Vault"
                )
            } catch (e: Exception) {
                _snackbarEvents.tryEmit("Binary repair failed: ${e.message ?: "unreadable stream"}")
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

    fun setAutoRepairClippedMedia(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoRepairClippedMedia(enabled) }
    }

    fun setFlagDuplicates(enabled: Boolean) {
        viewModelScope.launch { repository.setFlagDuplicates(enabled) }
    }

    fun setShadowBinEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setShadowBinEnabled(enabled) }
    }

    fun setMinFileSizeKb(minKb: Int) {
        viewModelScope.launch { repository.setMinFileSizeKb(minKb) }
    }

    fun setDarkThemeEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setDarkThemeEnabled(enabled) }
    }

    fun refreshStorageTelemetry() {
        _storageTelemetry.value = repository.readStorageTelemetry()
    }
}
