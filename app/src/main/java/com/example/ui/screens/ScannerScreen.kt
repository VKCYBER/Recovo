package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.MediaCategory
import com.example.data.local.MountedFolderEntity
import com.example.data.local.ScanMode
import com.example.engine.DiscoveredSource
import com.example.engine.LiveScanProgress
import com.example.engine.MediaStoreTrashScanner
import com.example.engine.ShadowBinStatus
import com.example.ui.components.SectorScanVisualizer
import com.example.ui.components.SourceDiscoveryCard
import com.example.ui.components.StatusPill
import com.example.ui.components.formatByteSize
import com.example.ui.theme.RecovoThemeExtras

@Composable
fun ScannerScreen(
    selectedMode: ScanMode,
    targetMediaFocus: MediaCategory?,
    progress: LiveScanProgress,
    discoveredSources: List<DiscoveredSource>,
    isProbingSources: Boolean,
    mountedFolders: List<MountedFolderEntity>,
    totalIndexedCount: Int,
    hasAllFilesAccess: Boolean,
    shadowBinStatus: ShadowBinStatus,
    onSelectMode: (ScanMode) -> Unit,
    onSelectMediaFocus: (MediaCategory?) -> Unit,
    onStartScan: () -> Unit,
    onScanSingleSource: (DiscoveredSource) -> Unit,
    onRefreshSources: () -> Unit,
    onStopScan: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onSnapshotShadowBin: () -> Unit,
    onMountFolderClick: () -> Unit,
    onUnmountFolder: (String) -> Unit,
    onProtectMediaClick: () -> Unit,
    onSeedLabClick: () -> Unit,
    onOpenRecoveredTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = RecovoThemeExtras.colors

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Hero Forensic Banner
        item {
            HeroScannerBanner(
                totalIndexedCount = totalIndexedCount,
                onOpenRecoveredTab = onOpenRecoveredTab
            )
        }

        // 2. Live Forensic Sector Radar & Telemetry
        item {
            SectorScanVisualizer(
                progress = progress,
                selectedMode = selectedMode
            )
        }

        // 3. Primary Start / Stop Scan CTA
        item {
            if (progress.isScanning) {
                Button(
                    onClick = onStopScan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .testTag("stop_scan_button"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.StopCircle,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.btn_stop_scan),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            } else {
                Button(
                    onClick = onStartScan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .testTag("start_scan_button"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Radar,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.btn_start_scan, selectedMode.displayName),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }

        // 4. Scan Algorithm Selector (Quick / Deep / Ultra / Deepest)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.scan_mode_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ScanModeOptionCard(
                        mode = ScanMode.QUICK,
                        icon = Icons.Filled.Bolt,
                        accent = MaterialTheme.colorScheme.primary,
                        selected = selectedMode == ScanMode.QUICK,
                        enabled = !progress.isScanning,
                        onClick = { onSelectMode(ScanMode.QUICK) },
                        modifier = Modifier.weight(1f)
                    )
                    ScanModeOptionCard(
                        mode = ScanMode.DEEP,
                        icon = Icons.Filled.Memory,
                        accent = ext.ultraCyan,
                        selected = selectedMode == ScanMode.DEEP,
                        enabled = !progress.isScanning,
                        onClick = { onSelectMode(ScanMode.DEEP) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ScanModeOptionCard(
                        mode = ScanMode.ULTRA,
                        icon = Icons.Filled.AutoFixHigh,
                        accent = ext.intactGreen,
                        selected = selectedMode == ScanMode.ULTRA,
                        enabled = !progress.isScanning,
                        onClick = { onSelectMode(ScanMode.ULTRA) },
                        modifier = Modifier.weight(1f)
                    )
                    ScanModeOptionCard(
                        mode = ScanMode.DEEPEST,
                        icon = Icons.Filled.ManageSearch,
                        accent = ext.repairAmber,
                        selected = selectedMode == ScanMode.DEEPEST,
                        enabled = !progress.isScanning,
                        onClick = { onSelectMode(ScanMode.DEEPEST) },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Active algorithm description strip
                val modePillTextColor = when (selectedMode) {
                    ScanMode.DEEP -> ext.ultraCyan
                    ScanMode.DEEPEST -> ext.repairAmber
                    else -> ext.intactGreen
                }
                val modePillBgColor = when (selectedMode) {
                    ScanMode.DEEP -> ext.ultraCyanContainer
                    ScanMode.DEEPEST -> ext.repairAmberContainer
                    else -> ext.intactContainer
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, ext.subtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = selectedMode.badge,
                            textColor = modePillTextColor,
                            bgColor = modePillBgColor
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = selectedMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 5. Live Source Discovery Radar & Targeted Deep Scan
        item {
            SourceDiscoveryCard(
                sources = discoveredSources,
                isProbing = isProbingSources,
                isScanning = progress.isScanning,
                targetMediaFocus = targetMediaFocus,
                onSelectMediaFocus = onSelectMediaFocus,
                onRefreshSources = onRefreshSources,
                onScanSingleSource = onScanSingleSource
            )
        }

        // 6. Non-Root Deep Recovery Engines (All Files Access + Shadow Recycle Bin + System Trash)
        item {
            NonRootEnginesCard(
                hasAllFilesAccess = hasAllFilesAccess,
                shadowBinStatus = shadowBinStatus,
                onRequestAllFilesAccess = onRequestAllFilesAccess,
                onSnapshotShadowBin = onSnapshotShadowBin
            )
        }

        // 6. Mounted Folders & Scoped Targets (Zero-Permission Android SAF)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(1.dp, ext.subtleBorder, RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.scan_targets_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.scan_targets_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Built-in local partition row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = ext.intactGreen,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.partition_local_cache),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Recycle Shield · Recovery Lab · Residual Cache",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusPill(
                        text = "ACTIVE",
                        textColor = ext.intactGreen,
                        bgColor = ext.intactContainer
                    )
                }

                // Mounted SAF Folders list
                AnimatedVisibility(visible = mountedFolders.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        mountedFolders.forEach { folder ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = ext.ultraCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (folder.lastScannedCount > 0) {
                                            "SAF Scoped · ${folder.lastScannedCount} files indexed"
                                        } else {
                                            "SAF Scoped · Ready for deep scan"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { onUnmountFolder(folder.treeUri) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.cd_remove_folder),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Action buttons: Mount Folder + Protect Media + Seed Test Artifacts
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onMountFolderClick,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("mount_folder_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.btn_mount_folder),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onProtectMediaClick,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("protect_media_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AddPhotoAlternate,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.btn_import_shield),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Honest Recovery Lab button for instant testing on fresh devices/emulators
                OutlinedButton(
                    onClick = onSeedLabClick,
                    enabled = !progress.isScanning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("recovery_lab_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ext.ultraCyan.copy(alpha = 0.55f))
                ) {
                    Icon(
                        imageVector = Icons.Filled.Science,
                        contentDescription = null,
                        tint = ext.ultraCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_recovery_lab_deepest),
                        color = ext.ultraCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroScannerBanner(
    totalIndexedCount: Int,
    onOpenRecoveredTab: () -> Unit
) {
    val ext = RecovoThemeExtras.colors

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(176.dp)
            .clip(RoundedCornerShape(24.dp))
            .border(1.dp, ext.subtleBorder, RoundedCornerShape(24.dp))
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_hero_scanner_1796908675271),
            contentDescription = stringResource(R.string.cd_hero_banner),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xF0070B0E),
                        0.58f to Color(0xCC070B0E),
                        1.0f to Color(0x40070B0E)
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = ext.intactContainer.copy(alpha = 0.92f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = ext.intactGreen,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = stringResource(R.string.badge_offline_secure),
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.intactGreen
                        )
                    }
                }

                if (totalIndexedCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = ext.ultraCyanContainer.copy(alpha = 0.92f),
                        modifier = Modifier.clickable(onClick = onOpenRecoveredTab)
                    ) {
                        Text(
                            text = "$totalIndexedCount INDEXED →",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.ultraCyan,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Column {
                Text(
                    text = stringResource(R.string.hero_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.hero_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFB8CAD6),
                    maxLines = 2
                )
            }
        }
    }
}

@Composable
private fun ScanModeOptionCard(
    mode: ScanMode,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = RecovoThemeExtras.colors
    Card(
        modifier = modifier
            .testTag("scan_mode_${mode.name.lowercase()}")
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) accent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accent else ext.subtleBorder
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (selected) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = mode.displayName.replace(" Scan", ""),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = mode.badge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun NonRootEnginesCard(
    hasAllFilesAccess: Boolean,
    shadowBinStatus: ShadowBinStatus,
    onRequestAllFilesAccess: () -> Unit,
    onSnapshotShadowBin: () -> Unit
) {
    val ext = RecovoThemeExtras.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, ext.subtleBorder, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Non-Root Recovery Engines",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "Finds Android System Trash, Recovo backups, hidden trash folders and accessible cache remnants. Android does not expose freed disk sectors to regular apps.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Trick A: Broad Storage Access for .thumbnails & .thumbdata carving
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.AdminPanelSettings,
                contentDescription = null,
                tint = if (hasAllFilesAccess) ext.intactGreen else ext.repairAmber,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Deep Cache & .thumbdata Access",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (hasAllFilesAccess) {
                        "All Files Access active · Scanning .thumbnails & caches"
                    } else {
                        "Grant All Files Access to scan hidden caches & .thumbdata blobs"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(
                text = if (hasAllFilesAccess) "GRANTED" else "LIMITED",
                textColor = if (hasAllFilesAccess) ext.intactGreen else ext.repairAmber,
                bgColor = if (hasAllFilesAccess) ext.intactContainer else ext.repairAmberContainer
            )
        }

        if (!hasAllFilesAccess) {
            FilledTonalButton(
                onClick = onRequestAllFilesAccess,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("grant_all_files_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.AdminPanelSettings,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = stringResource(R.string.btn_grant_all_files))
            }
        }

        // Trick B: Background FileObserver Shadow Recycle Bin
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Backup,
                contentDescription = null,
                tint = ext.ultraCyan,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Shadow Recycle Bin (FileObserver)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${shadowBinStatus.watchedFolderCount} folder(s) watched · ${shadowBinStatus.shadowItemCount} backup(s) (${formatByteSize(shadowBinStatus.shadowTotalBytes)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(
                text = if (shadowBinStatus.isActive) "LIVE" else "PAUSED",
                textColor = if (shadowBinStatus.isActive) ext.ultraCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                bgColor = if (shadowBinStatus.isActive) ext.ultraCyanContainer else MaterialTheme.colorScheme.surfaceContainer
            )
        }

        OutlinedButton(
            onClick = onSnapshotShadowBin,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("snapshot_shadow_bin_button"),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Backup,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = "${stringResource(R.string.btn_snapshot_now)} (DCIM · Downloads · Pictures)")
        }

        // Trick C: Android 11+ MediaStore System Trash
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = null,
                tint = ext.intactGreen,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Android 11+ MediaStore Trash",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (MediaStoreTrashScanner.isSupported()) {
                        "Queries native system trash with one-tap MediaStore restore"
                    } else {
                        "Requires Android 11+ (API 30) · Using SAF & Shadow Bin"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(
                text = if (MediaStoreTrashScanner.isSupported()) "API 30+" else "LEGACY",
                textColor = ext.intactGreen,
                bgColor = ext.intactContainer
            )
        }
    }
}

