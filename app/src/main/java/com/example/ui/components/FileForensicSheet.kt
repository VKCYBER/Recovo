package com.example.ui.components

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.MediaCategory
import com.example.data.local.RecoveredFileEntity
import com.example.engine.AgeBucket
import com.example.engine.ForensicMetadataExtractor
import com.example.ui.theme.RecovoMonoMedium
import com.example.ui.theme.RecovoMonoSmall
import com.example.ui.theme.RecovoThemeExtras
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileForensicSheet(
    file: RecoveredFileEntity,
    onDismiss: () -> Unit,
    onRestoreToVault: () -> Unit,
    onRepairAndRestore: (() -> Unit)? = null,
    onExportToFolder: () -> Unit,
    onRestoreSystemTrash: (() -> Unit)? = null,
    onShareRestored: (() -> Unit)?
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ext = RecovoThemeExtras.colors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = file.originalPath,
                        style = RecovoMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                IntegrityScoreRing(
                    score = file.integrityScore,
                    tierName = file.integrityTier,
                    size = 56.dp
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Real Bitmap Preview for Photos
            if (file.category == MediaCategory.PHOTOS.name) {
                val previewModel: Any = when {
                    file.restoredFilePath != null && File(file.restoredFilePath).exists() ->
                        File(file.restoredFilePath)
                    file.carvedCachePath != null && File(file.carvedCachePath).exists() ->
                        File(file.carvedCachePath)
                    else -> Uri.parse(file.sourceUri)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(1.dp, ext.subtleBorder, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = previewModel,
                        contentDescription = stringResource(R.string.cd_file_preview),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (file.widthPx > 0 && file.heightPx > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "${file.widthPx} × ${file.heightPx} px",
                                style = RecovoMonoSmall,
                                color = ext.intactGreen
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Forensic Integrity Breakdown
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(1.dp, ext.subtleBorder, RoundedCornerShape(18.dp))
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.sheet_forensic_analysis),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    StatusPill(
                        text = file.integrityTier,
                        textColor = integrityColor(file.integrityTier),
                        bgColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = file.forensicSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ForensicMetricTile(
                        label = "ENTROPY",
                        value = String.format(Locale.US, "%.2f", file.shannonEntropy),
                        modifier = Modifier.weight(1f)
                    )
                    ForensicMetricTile(
                        label = "EOF TRAILER",
                        value = if (file.trailerValid) "VALID" else "CLIPPED",
                        modifier = Modifier.weight(1f)
                    )
                    ForensicMetricTile(
                        label = "ZERO-FILL",
                        value = "${(file.nullByteRatio * 100).toInt()}%",
                        modifier = Modifier.weight(1f)
                    )
                    ForensicMetricTile(
                        label = "SIZE",
                        value = formatByteSize(file.sizeBytes),
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Historical Date & Provenance Row
                val isHistoric = file.ageBucket == AgeBucket.ONE_TO_TWO_YEARS.name ||
                    file.ageBucket == AgeBucket.MULTI_YEAR.name
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        tint = if (isHistoric) ext.repairAmber else ext.ultraCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${ForensicMetadataExtractor.formatHistoricalDate(file.effectiveDateMillis)} · ${file.relativeAgeLabel}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.sheet_historical_timeline),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    StatusPill(
                        text = file.dateSource.uppercase(),
                        textColor = if (isHistoric) ext.repairAmber else ext.ultraCyan,
                        bgColor = if (isHistoric) ext.repairAmberContainer else ext.ultraCyanContainer
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Source Provenance & Recovery Method Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.TravelExplore,
                        contentDescription = null,
                        tint = ext.intactGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = buildString {
                                append("Source: ${file.sourceApp}")
                                if (!file.cameraDevice.isNullOrBlank()) {
                                    append(" · ${file.cameraDevice}")
                                }
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append(file.recoveryMethod)
                                if (!file.containerOffsetHex.isNullOrBlank()) {
                                    append(" · Offset ${file.containerOffsetHex}")
                                }
                            },
                            style = RecovoMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "SHA-256 Prefix: ${file.sha256Hash}  ·  Magic: ${file.magicHex}",
                    style = RecovoMonoSmall,
                    color = ext.ultraCyan
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Binary Hex Header Inspector
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ext.hexBackground)
                    .border(1.dp, ext.subtleBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Terminal,
                        contentDescription = null,
                        tint = ext.intactGreen,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.sheet_hex_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.intactGreen
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = file.hexPreview,
                    style = RecovoMonoSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f)
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Native Android 11+ System Trash One-Tap Un-Trash CTA
            if (file.isSystemTrash && onRestoreSystemTrash != null) {
                Button(
                    onClick = onRestoreSystemTrash,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("sheet_untrash_android_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.btn_untrash_android))
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // One-Tap Binary Header/Trailer Repair CTA for corrupted, shifted, or clipped media
            if (file.canBinaryRepair && onRepairAndRestore != null) {
                Button(
                    onClick = onRepairAndRestore,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("sheet_binary_repair_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.repairAmber,
                        contentColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Build,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.sheet_binary_repair_restore))
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onRestoreToVault,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("sheet_restore_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (file.isRestored) "Re-Restore" else stringResource(R.string.sheet_restore_vault),
                        maxLines = 1
                    )
                }

                FilledTonalButton(
                    onClick = onExportToFolder,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("sheet_export_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.DriveFileMove,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.sheet_export_saf), maxLines = 1)
                }
            }

            if (onShareRestored != null) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onShareRestored,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("sheet_share_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.sheet_open_share))
                }
            }
        }
    }
}

@Composable
private fun ForensicMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(vertical = 7.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = RecovoMonoMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}
