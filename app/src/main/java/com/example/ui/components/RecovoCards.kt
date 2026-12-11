package com.example.ui.components

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.IntegrityTier
import com.example.data.local.MediaCategory
import com.example.data.local.RecoveredFileEntity
import com.example.data.local.recoveryEvidenceLabel
import com.example.engine.AgeBucket
import com.example.engine.ForensicMetadataExtractor
import com.example.ui.theme.RecovoMonoSmall
import com.example.ui.theme.RecovoThemeExtras
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatTimestamp(epochMillis: Long): String {
    val sdf = SimpleDateFormat("MMM dd · HH:mm", Locale.getDefault())
    return sdf.format(Date(epochMillis))
}

fun categoryIcon(categoryName: String): ImageVector {
    return when (categoryName) {
        MediaCategory.PHOTOS.name -> Icons.Filled.Image
        MediaCategory.VIDEOS.name -> Icons.Filled.VideoFile
        MediaCategory.AUDIO.name -> Icons.Filled.AudioFile
        MediaCategory.DOCUMENTS.name -> Icons.Filled.Description
        MediaCategory.ARCHIVES.name -> Icons.Filled.FolderZip
        else -> Icons.Filled.Memory
    }
}

@Composable
fun integrityColor(tierName: String): Color {
    val ext = RecovoThemeExtras.colors
    return when (tierName) {
        IntegrityTier.INTACT.name -> ext.intactGreen
        IntegrityTier.REPAIRABLE.name -> ext.ultraCyan
        else -> ext.fragmentedCoral
    }
}

@Composable
fun IntegrityScoreRing(
    score: Int,
    tierName: String,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier
) {
    val ringColor = integrityColor(tierName)
    val trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = stroke
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = (score.coerceIn(0, 100) / 100f) * 360f,
                useCenter = false,
                style = stroke
            )
        }
        Text(
            text = "$score%",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = ringColor
        )
    }
}

@Composable
fun FileThumbnailBox(
    file: RecoveredFileEntity,
    size: Dp = 56.dp,
    modifier: Modifier = Modifier
) {
    val isPhoto = file.category == MediaCategory.PHOTOS.name
    val imageModel: Any? = when {
        !isPhoto -> null
        file.restoredFilePath != null && File(file.restoredFilePath).exists() -> File(file.restoredFilePath)
        file.carvedCachePath != null && File(file.carvedCachePath).exists() -> File(file.carvedCachePath)
        else -> Uri.parse(file.sourceUri)
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = categoryIcon(file.category),
            contentDescription = null,
            tint = integrityColor(file.integrityTier).copy(alpha = 0.85f),
            modifier = Modifier.size(size * 0.46f)
        )
        if (imageModel != null) {
            AsyncImage(
                model = imageModel,
                contentDescription = stringResource(R.string.cd_file_preview),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun RecoveredFileRowCard(
    file: RecoveredFileEntity,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onInspect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = RecovoThemeExtras.colors
    val borderColor = if (isSelected) MaterialTheme.colorScheme.primary else ext.subtleBorder

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("recovered_file_card_${file.id}")
            .clickable(onClick = onInspect),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
        ),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onToggleSelect,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("select_file_${file.id}")
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    contentDescription = if (isSelected) "Deselect ${file.displayName}" else "Select ${file.displayName}",
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FileThumbnailBox(file = file, size = 54.dp)

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = file.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (file.isRestored) {
                        Spacer(modifier = Modifier.width(6.dp))
                        StatusPill(
                            text = "RESTORED",
                            textColor = ext.intactGreen,
                            bgColor = ext.intactContainer
                        )
                    }
                }

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = "${file.detectedFormat} · ${formatByteSize(file.sizeBytes)} · ${ForensicMetadataExtractor.formatHistoricalDate(file.effectiveDateMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(5.dp))

                val isMultiYear = file.ageBucket == AgeBucket.ONE_TO_TWO_YEARS.name ||
                    file.ageBucket == AgeBucket.MULTI_YEAR.name

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    file.recoveryEvidenceLabel()?.let { evidence ->
                        StatusPill(
                            text = evidence,
                            textColor = ext.repairAmber,
                            bgColor = ext.repairAmberContainer
                        )
                    }
                    StatusPill(
                        text = file.sourceApp.uppercase(),
                        textColor = ext.intactGreen,
                        bgColor = ext.intactContainer
                    )
                    StatusPill(
                        text = file.relativeAgeLabel.uppercase(),
                        textColor = if (isMultiYear) ext.repairAmber else ext.ultraCyan,
                        bgColor = if (isMultiYear) ext.repairAmberContainer else ext.ultraCyanContainer
                    )
                    if (file.canBinaryRepair && !file.isRestored) {
                        StatusPill(
                            text = "REPAIRABLE",
                            textColor = ext.repairAmber,
                            bgColor = ext.repairAmberContainer
                        )
                    } else if (file.extensionRepaired) {
                        StatusPill(
                            text = "EXT FIXED",
                            textColor = ext.repairAmber,
                            bgColor = ext.repairAmberContainer
                        )
                    }
                    if (file.isDuplicate) {
                        StatusPill(
                            text = "DUP",
                            textColor = ext.fragmentedCoral,
                            bgColor = ext.fragmentedCoralContainer
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            IntegrityScoreRing(
                score = file.integrityScore,
                tierName = file.integrityTier,
                size = 44.dp
            )
        }
    }
}

@Composable
fun RecoveredFileGridCard(
    file: RecoveredFileEntity,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onInspect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = RecovoThemeExtras.colors
    val borderColor = if (isSelected) MaterialTheme.colorScheme.primary else ext.subtleBorder

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("recovered_grid_card_${file.id}")
            .clickable(onClick = onInspect),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                FileThumbnailBox(
                    file = file,
                    size = 110.dp,
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = onToggleSelect,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .size(48.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                            contentDescription = "Select ${file.displayName}",
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "${file.integrityScore}%",
                        style = RecovoMonoSmall.copy(fontWeight = FontWeight.Bold),
                        color = integrityColor(file.integrityTier)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = file.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${formatByteSize(file.sizeBytes)} · ${file.relativeAgeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = ForensicMetadataExtractor.formatHistoricalDate(file.effectiveDateMillis),
                style = RecovoMonoSmall,
                color = if (
                    file.ageBucket == AgeBucket.ONE_TO_TWO_YEARS.name ||
                    file.ageBucket == AgeBucket.MULTI_YEAR.name
                ) ext.repairAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            file.recoveryEvidenceLabel()?.let { evidence ->
                Spacer(modifier = Modifier.height(5.dp))
                StatusPill(
                    text = evidence,
                    textColor = ext.repairAmber,
                    bgColor = ext.repairAmberContainer
                )
            }
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    textColor: Color,
    bgColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = bgColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
