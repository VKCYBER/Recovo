package com.example.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.RecoveredFileEntity
import com.example.ui.components.FileForensicSheet
import com.example.ui.screens.RecoveredFilesScreen
import com.example.ui.screens.ScannerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.theme.RecovoTheme
import com.example.ui.viewmodel.RecovoTab
import com.example.ui.viewmodel.RecovoViewModel
import java.io.File

private data class NavItemSpec(
    val tab: RecovoTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val recovoNavItems = listOf(
    NavItemSpec(RecovoTab.SCANNER, R.string.nav_scanner, Icons.Filled.Radar, Icons.Outlined.Radar),
    NavItemSpec(RecovoTab.RECOVERED, R.string.nav_recovered, Icons.Filled.FolderCopy, Icons.Outlined.FolderCopy),
    NavItemSpec(RecovoTab.VAULT, R.string.nav_vault, Icons.Filled.Lock, Icons.Outlined.Lock),
    NavItemSpec(RecovoTab.SETTINGS, R.string.nav_settings, Icons.Filled.Tune, Icons.Outlined.Tune)
)

@Composable
fun RecovoApp(viewModel: RecovoViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val selectedScanMode by viewModel.selectedScanMode.collectAsStateWithLifecycle()
    val targetMediaFocus by viewModel.targetMediaFocus.collectAsStateWithLifecycle()
    val discoveredSources by viewModel.discoveredSources.collectAsStateWithLifecycle()
    val isProbingSources by viewModel.isProbingSources.collectAsStateWithLifecycle()
    val liveProgress by viewModel.liveScanProgress.collectAsStateWithLifecycle()
    val allRecovered by viewModel.allRecoveredFiles.collectAsStateWithLifecycle()
    val availableSourceApps by viewModel.availableSourceApps.collectAsStateWithLifecycle()
    val filteredRecovered by viewModel.filteredRecoveredFiles.collectAsStateWithLifecycle()
    val restoredFiles by viewModel.restoredFiles.collectAsStateWithLifecycle()
    val scanSessions by viewModel.scanSessions.collectAsStateWithLifecycle()
    val mountedFolders by viewModel.mountedFolders.collectAsStateWithLifecycle()
    val filterState by viewModel.filterState.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedFileIds.collectAsStateWithLifecycle()
    val inspectedFile by viewModel.inspectedFile.collectAsStateWithLifecycle()
    val telemetry by viewModel.storageTelemetry.collectAsStateWithLifecycle()
    val hasAllFilesAccess by viewModel.hasAllFilesAccess.collectAsStateWithLifecycle()
    val shadowBinStatus by viewModel.shadowBinStatus.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Refresh All Files Access & FileObserver state whenever returning from Android System Settings
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissionsAndObserver()
    }

    // Handle system Back on secondary tabs to return smoothly to Scanner home
    BackHandler(enabled = selectedTab != RecovoTab.SCANNER) {
        viewModel.selectTab(RecovoTab.SCANNER)
    }

    // 1. SAF folder mount launcher
    val mountFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.onFolderMounted(treeUri)
        }
    }

    // 2. SAF destination export launcher
    val exportFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { destUri ->
        if (destUri != null) {
            viewModel.completeExportToSafFolder(destUri)
        }
    }

    // 3. Zero-permission Android Photo Picker launcher for Recycle Shield protection
    val protectMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.protectSelectedMedia(uris)
        }
    }

    // 4. Android 11+ MediaStore.createTrashRequest native un-trash launcher
    val trashRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onSystemTrashRestoreResult(result.resultCode == Activity.RESULT_OK)
    }

    fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            val started = runCatching { context.startActivity(appIntent) }.isSuccess
            if (!started) {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        }
    }

    fun shareRestoredFile(file: RecoveredFileEntity) {
        val path = file.restoredFilePath ?: return
        val diskFile = File(path)
        if (!diskFile.exists()) return
        runCatching {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                diskFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = file.mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(sendIntent, "Share ${file.displayName}"))
        }
    }

    RecovoTheme(darkTheme = settings.darkThemeEnabled) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavRail = maxWidth >= 600.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    if (!useNavRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            recovoNavItems.forEach { item ->
                                val isSelected = selectedTab == item.tab
                                NavigationBarItem(
                                    selected = isSelected,
                                    onClick = { viewModel.selectTab(item.tab) },
                                    modifier = Modifier.testTag("nav_${item.tab.route}"),
                                    icon = {
                                        NavTabIcon(
                                            item = item,
                                            selected = isSelected,
                                            recoveredCount = allRecovered.size,
                                            vaultCount = restoredFiles.size
                                        )
                                    },
                                    label = { Text(stringResource(item.labelRes)) }
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useNavRail) {
                        NavigationRail(
                            modifier = Modifier.fillMaxHeight(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            recovoNavItems.forEach { item ->
                                val isSelected = selectedTab == item.tab
                                NavigationRailItem(
                                    selected = isSelected,
                                    onClick = { viewModel.selectTab(item.tab) },
                                    modifier = Modifier.testTag("nav_rail_${item.tab.route}"),
                                    icon = {
                                        NavTabIcon(
                                            item = item,
                                            selected = isSelected,
                                            recoveredCount = allRecovered.size,
                                            vaultCount = restoredFiles.size
                                        )
                                    },
                                    label = { Text(stringResource(item.labelRes)) }
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        val contentModifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp)

                        when (selectedTab) {
                            RecovoTab.SCANNER -> ScannerScreen(
                                selectedMode = selectedScanMode,
                                targetMediaFocus = targetMediaFocus,
                                progress = liveProgress,
                                discoveredSources = discoveredSources,
                                isProbingSources = isProbingSources,
                                mountedFolders = mountedFolders,
                                totalIndexedCount = allRecovered.size,
                                hasAllFilesAccess = hasAllFilesAccess,
                                shadowBinStatus = shadowBinStatus,
                                onSelectMode = viewModel::selectScanMode,
                                onSelectMediaFocus = viewModel::selectTargetMediaFocus,
                                onStartScan = { viewModel.startScan() },
                                onScanSingleSource = { source -> viewModel.startScan(targetedSource = source) },
                                onRefreshSources = viewModel::refreshDiscoveredSources,
                                onStopScan = viewModel::stopScan,
                                onRequestAllFilesAccess = ::openAllFilesAccessSettings,
                                onSnapshotShadowBin = viewModel::snapshotShadowBinNow,
                                onMountFolderClick = { mountFolderLauncher.launch(null) },
                                onUnmountFolder = viewModel::unmountFolder,
                                onProtectMediaClick = {
                                    protectMediaLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                    )
                                },
                                onSeedLabClick = viewModel::seedRecoveryLabAndScan,
                                onOpenRecoveredTab = { viewModel.selectTab(RecovoTab.RECOVERED) },
                                modifier = contentModifier
                            )

                            RecovoTab.RECOVERED -> RecoveredFilesScreen(
                                files = filteredRecovered,
                                availableSourceApps = availableSourceApps,
                                filterState = filterState,
                                selectedIds = selectedIds,
                                onSearchChange = viewModel::updateSearchQuery,
                                onSelectCategory = viewModel::selectCategoryFilter,
                                onSelectSourceApp = viewModel::selectSourceAppFilter,
                                onSelectIntegrity = viewModel::selectIntegrityFilter,
                                onSelectTimeRange = viewModel::selectTimeRangeFilter,
                                onCycleSortOrder = viewModel::cycleSortOrder,
                                onToggleGridView = viewModel::toggleGridView,
                                onToggleSelectFile = viewModel::toggleFileSelection,
                                onSelectAll = viewModel::selectAllFiltered,
                                onClearSelection = viewModel::clearSelection,
                                onInspectFile = viewModel::inspectFile,
                                onRestoreSelected = {
                                    val targets = allRecovered.filter { it.id in selectedIds }
                                    val systemTrashOnly = targets.isNotEmpty() && targets.all { it.isSystemTrash }
                                    if (systemTrashOnly) {
                                        val pending = viewModel.prepareSystemTrashRestore(targets)
                                        if (pending != null) {
                                            trashRestoreLauncher.launch(
                                                IntentSenderRequest.Builder(pending.intentSender).build()
                                            )
                                        }
                                    } else {
                                        viewModel.restoreSelectedFiles()
                                    }
                                },
                                onExportSelected = {
                                    val targets = allRecovered.filter { it.id in selectedIds }
                                    if (targets.isNotEmpty()) {
                                        viewModel.queueExport(targets)
                                        exportFolderLauncher.launch(null)
                                    }
                                },
                                onGoToScanner = { viewModel.selectTab(RecovoTab.SCANNER) },
                                modifier = contentModifier
                            )

                            RecovoTab.VAULT -> VaultScreen(
                                restoredFiles = restoredFiles,
                                scanSessions = scanSessions,
                                telemetry = telemetry,
                                onInspectFile = viewModel::inspectFile,
                                onShareFile = ::shareRestoredFile,
                                onDeleteVaultFile = viewModel::deleteVaultEntry,
                                modifier = contentModifier
                            )

                            RecovoTab.SETTINGS -> SettingsScreen(
                                settings = settings,
                                telemetry = telemetry,
                                onToggleCarve = viewModel::setCarveEmbeddedStreams,
                                onToggleRepairExt = viewModel::setAutoRepairExtensions,
                                onToggleRepairClipped = viewModel::setAutoRepairClippedMedia,
                                onToggleDedupe = viewModel::setFlagDuplicates,
                                onToggleShadowBin = viewModel::setShadowBinEnabled,
                                onSelectMinFileSizeKb = viewModel::setMinFileSizeKb,
                                onToggleDarkTheme = viewModel::setDarkThemeEnabled,
                                modifier = contentModifier
                            )
                        }
                    }
                }
            }

            // Forensic File Inspector Bottom Sheet
            val activeFile = inspectedFile
            if (activeFile != null) {
                FileForensicSheet(
                    file = activeFile,
                    onDismiss = { viewModel.inspectFile(null) },
                    onRestoreToVault = { viewModel.restoreSingleFile(activeFile) },
                    onRepairAndRestore = if (activeFile.canBinaryRepair) {
                        { viewModel.repairAndRestoreSingleFile(activeFile) }
                    } else null,
                    onExportToFolder = {
                        viewModel.queueExport(listOf(activeFile))
                        exportFolderLauncher.launch(null)
                    },
                    onRestoreSystemTrash = if (activeFile.isSystemTrash) {
                        {
                            val pending = viewModel.prepareSystemTrashRestore(listOf(activeFile))
                            if (pending != null) {
                                trashRestoreLauncher.launch(
                                    IntentSenderRequest.Builder(pending.intentSender).build()
                                )
                            }
                        }
                    } else null,
                    onShareRestored = if (activeFile.isRestored && activeFile.restoredFilePath != null) {
                        { shareRestoredFile(activeFile) }
                    } else null
                )
            }
        }
    }
}

@Composable
private fun NavTabIcon(
    item: NavItemSpec,
    selected: Boolean,
    recoveredCount: Int,
    vaultCount: Int
) {
    val badgeCount = when (item.tab) {
        RecovoTab.RECOVERED -> recoveredCount
        RecovoTab.VAULT -> vaultCount
        else -> 0
    }
    val iconVector = if (selected) item.selectedIcon else item.unselectedIcon
    val label = stringResource(item.labelRes)

    if (badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(if (badgeCount > 99) "99+" else "$badgeCount")
                }
            }
        ) {
            Icon(imageVector = iconVector, contentDescription = label)
        }
    } else {
        Icon(imageVector = iconVector, contentDescription = label)
    }
}
