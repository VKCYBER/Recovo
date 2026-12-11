package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.MediaCategory
import com.example.data.local.RecoveredFileEntity
import com.example.ui.components.RecoveredFileGridCard
import com.example.ui.components.RecoveredFileRowCard
import com.example.ui.theme.RecovoThemeExtras
import com.example.ui.viewmodel.FilterState
import com.example.ui.viewmodel.IntegrityFilter
import com.example.ui.viewmodel.TimeRangeFilter

@Composable
fun RecoveredFilesScreen(
    files: List<RecoveredFileEntity>,
    availableSourceApps: List<String>,
    filterState: FilterState,
    selectedIds: Set<Long>,
    onSearchChange: (String) -> Unit,
    onSelectCategory: (MediaCategory?) -> Unit,
    onSelectSourceApp: (String?) -> Unit,
    onSelectIntegrity: (IntegrityFilter) -> Unit,
    onSelectTimeRange: (TimeRangeFilter) -> Unit,
    onCycleSortOrder: () -> Unit,
    onToggleGridView: () -> Unit,
    onToggleSelectFile: (Long) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onInspectFile: (RecoveredFileEntity) -> Unit,
    onRestoreSelected: () -> Unit,
    onExportSelected: () -> Unit,
    onGoToScanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = RecovoThemeExtras.colors

    Column(modifier = modifier.fillMaxSize()) {
        // Header + Search + View Toggle
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.recovered_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${files.size} recoverable artifact(s) · Verified via binary signature & header scan",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Deleted labels require trash/orphan evidence; raw-sector undelete is restricted by Android.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = onToggleGridView,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("toggle_grid_button")
                ) {
                    Icon(
                        imageVector = if (filterState.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                        contentDescription = if (filterState.isGridView) "Switch to list view" else "Switch to grid view",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            OutlinedTextField(
                value = filterState.searchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_recovered_input"),
                placeholder = { Text(stringResource(R.string.search_files_hint)) },
                leadingIcon = {
                    Icon(imageVector = Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (filterState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.cd_clear_search)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )

            // Category Filter Chips
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = filterState.selectedCategory == null,
                        onClick = { onSelectCategory(null) },
                        label = { Text("All Types") }
                    )
                }
                items(MediaCategory.entries) { cat ->
                    FilterChip(
                        selected = filterState.selectedCategory == cat,
                        onClick = {
                            onSelectCategory(if (filterState.selectedCategory == cat) null else cat)
                        },
                        label = { Text(cat.label) }
                    )
                }
            }

            // Integrity / Carving Filter Row + Sort Order toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onCycleSortOrder,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("cycle_sort_button"),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Sort,
                        contentDescription = stringResource(R.string.cd_sort_order),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = filterState.sortOrder.label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }

                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(IntegrityFilter.entries) { filter ->
                        FilterChip(
                            selected = filterState.integrityFilter == filter,
                            onClick = { onSelectIntegrity(filter) },
                            label = { Text(filter.label) }
                        )
                    }
                }
            }

            // Historical Date / Multi-Year Age Timeline Filter Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = ext.repairAmber,
                        modifier = Modifier.size(18.dp)
                    )
                }
                items(TimeRangeFilter.entries) { range ->
                    FilterChip(
                        selected = filterState.timeRangeFilter == range,
                        onClick = { onSelectTimeRange(range) },
                        modifier = Modifier.testTag("time_filter_${range.name.lowercase()}"),
                        label = { Text(range.label) }
                    )
                }
            }

            // Originating Source App Filter Row (WhatsApp, Camera, LOST.DIR, Gallery Cache, etc.)
            if (availableSourceApps.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        Icon(
                            imageVector = Icons.Filled.TravelExplore,
                            contentDescription = null,
                            tint = ext.intactGreen,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    item {
                        FilterChip(
                            selected = filterState.selectedSourceApp == null,
                            onClick = { onSelectSourceApp(null) },
                            modifier = Modifier.testTag("source_filter_all"),
                            label = { Text("All Sources") }
                        )
                    }
                    items(availableSourceApps) { sourceApp ->
                        FilterChip(
                            selected = filterState.selectedSourceApp == sourceApp,
                            onClick = {
                                onSelectSourceApp(if (filterState.selectedSourceApp == sourceApp) null else sourceApp)
                            },
                            modifier = Modifier.testTag("source_filter_${sourceApp.lowercase().replace(" ", "_")}"),
                            label = { Text(sourceApp) }
                        )
                    }
                }
            }
        }

        // Batch Selection Action Bar
        AnimatedVisibility(visible = selectedIds.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${selectedIds.size} selected",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onSelectAll) {
                            Icon(Icons.Filled.SelectAll, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.btn_select_all))
                        }
                        TextButton(onClick = onClearSelection) {
                            Text(stringResource(R.string.btn_clear_selection))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onRestoreSelected,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_restore_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_restore_selected, selectedIds.size))
                        }
                        FilledTonalButton(
                            onClick = onExportSelected,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_export_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_export_selected))
                        }
                    }
                }
            }
        }

        // Empty State or File Explorer List/Grid
        if (files.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .border(1.dp, ext.subtleBorder, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FindInPage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Text(
                        text = stringResource(R.string.empty_recovered_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(R.string.empty_recovered_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onGoToScanner,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("empty_go_scanner_button")
                    ) {
                        Text("Open Deepest Scanner")
                    }
                }
            }
        } else if (filterState.isGridView) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(files, key = { it.id }) { file ->
                    RecoveredFileGridCard(
                        file = file,
                        isSelected = file.id in selectedIds,
                        onToggleSelect = { onToggleSelectFile(file.id) },
                        onInspect = { onInspectFile(file) }
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(files, key = { it.id }) { file ->
                    RecoveredFileRowCard(
                        file = file,
                        isSelected = file.id in selectedIds,
                        onToggleSelect = { onToggleSelectFile(file.id) },
                        onInspect = { onInspectFile(file) }
                    )
                }
            }
        }
    }
}
