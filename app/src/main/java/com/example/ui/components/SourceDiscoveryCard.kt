package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.MediaCategory
import com.example.engine.DiscoveredSource
import com.example.engine.SourceGroup
import com.example.ui.theme.RecovoMonoSmall
import com.example.ui.theme.RecovoThemeExtras

@Composable
fun SourceDiscoveryCard(
    sources: List<DiscoveredSource>,
    isProbing: Boolean,
    isScanning: Boolean,
    targetMediaFocus: MediaCategory?,
    onSelectMediaFocus: (MediaCategory?) -> Unit,
    onRefreshSources: () -> Unit,
    onScanSingleSource: (DiscoveredSource) -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = RecovoThemeExtras.colors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, ext.subtleBorder, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(ext.ultraCyanContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.TravelExplore,
                    contentDescription = null,
                    tint = ext.ultraCyan,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.source_radar_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${sources.size} live source(s) mapped · Tap any source for laser-focused deep scan",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onRefreshSources,
                enabled = !isProbing && !isScanning,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("refresh_sources_button")
            ) {
                if (isProbing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = ext.ultraCyan
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.cd_refresh_sources),
                        tint = ext.ultraCyan
                    )
                }
            }
        }

        // Pre-Scan Target Media Focus Chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.media_focus_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = targetMediaFocus == null,
                        enabled = !isScanning,
                        onClick = { onSelectMediaFocus(null) },
                        modifier = Modifier.testTag("media_focus_all"),
                        label = { Text("All Media") }
                    )
                }
                items(
                    listOf(
                        MediaCategory.PHOTOS,
                        MediaCategory.VIDEOS,
                        MediaCategory.AUDIO,
                        MediaCategory.DOCUMENTS,
                        MediaCategory.ARCHIVES
                    )
                ) { cat ->
                    FilterChip(
                        selected = targetMediaFocus == cat,
                        enabled = !isScanning,
                        onClick = {
                            onSelectMediaFocus(if (targetMediaFocus == cat) null else cat)
                        },
                        modifier = Modifier.testTag("media_focus_${cat.name.lowercase()}"),
                        label = { Text(cat.label) }
                    )
                }
            }
        }

        // Discovered Live Sources List
        if (sources.isEmpty()) {
            Text(
                text = "Tap Refresh or grant All Files Access to map hidden .thumbnails, WhatsApp, Telegram, LOST.DIR & SD Card volumes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sources.forEach { source ->
                    DiscoveredSourceRow(
                        source = source,
                        enabled = !isScanning,
                        onDeepScanClick = { onScanSingleSource(source) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveredSourceRow(
    source: DiscoveredSource,
    enabled: Boolean,
    onDeepScanClick: () -> Unit
) {
    val ext = RecovoThemeExtras.colors
    val iconAndAccent: Pair<ImageVector, Color> = when (source.group) {
        SourceGroup.CAMERA_GALLERY -> Icons.Filled.PhotoLibrary to ext.ultraCyan
        SourceGroup.MESSAGING -> Icons.Filled.Forum to ext.intactGreen
        SourceGroup.ORPHAN_TRASH -> Icons.Filled.DeleteSweep to ext.repairAmber
        SourceGroup.REMOVABLE_STORAGE -> Icons.Filled.SdStorage to MaterialTheme.colorScheme.primary
        SourceGroup.LOCAL_VAULT -> Icons.Filled.Shield to ext.intactGreen
    }
    val (icon, accent) = iconAndAccent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                StatusPill(
                    text = source.badge,
                    textColor = accent,
                    bgColor = accent.copy(alpha = 0.16f)
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${source.pathDisplay} · ${source.fileCount} item(s)" +
                    if (source.totalBytes > 0L) " (${formatByteSize(source.totalBytes)})" else "",
                style = RecovoMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        FilledTonalButton(
            onClick = onDeepScanClick,
            enabled = enabled,
            modifier = Modifier
                .height(48.dp)
                .testTag("scan_source_${source.id}"),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Radar,
                contentDescription = "Deep scan ${source.name}",
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Scan",
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}
