package com.example.data.repository

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import com.example.data.local.MountedFolderEntity
import com.example.data.local.RecovoDao
import com.example.data.local.RecovoPreferences
import com.example.data.local.RecovoSettings
import com.example.data.local.RecoveredFileEntity
import com.example.data.local.ScanMode
import com.example.data.local.ScanSessionEntity
import com.example.engine.DeepScanEngine
import com.example.engine.DiscoveredSource
import com.example.engine.LiveScanProgress
import com.example.engine.MediaStoreTrashScanner
import com.example.engine.RepairedRestoreResult
import com.example.engine.ScanFilterConfig
import com.example.engine.ShadowBinStatus
import com.example.engine.ShadowRecycleBinManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

data class StorageTelemetry(
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val vaultBytes: Long
) {
    val usedFraction: Float
        get() = if (totalBytes <= 0L) 0f else (usedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
}

class RecovoRepository(
    private val context: Context,
    private val dao: RecovoDao,
    private val preferences: RecovoPreferences,
    private val scanEngine: DeepScanEngine,
    private val shadowRecycleBin: ShadowRecycleBinManager
) {
    val recoveredFiles: Flow<List<RecoveredFileEntity>> = dao.observeAllRecoveredFiles()
    val restoredFiles: Flow<List<RecoveredFileEntity>> = dao.observeRestoredFiles()
    val scanSessions: Flow<List<ScanSessionEntity>> = dao.observeScanSessions()
    val mountedFolders: Flow<List<MountedFolderEntity>> = dao.observeMountedFolders()
    val settings: Flow<RecovoSettings> = preferences.settingsFlow
    val shadowBinStatus: StateFlow<ShadowBinStatus> = shadowRecycleBin.status

    fun hasAllFilesAccess(): Boolean = scanEngine.hasAllFilesAccess()

    suspend fun discoverStorageSources(): List<DiscoveredSource> = withContext(Dispatchers.IO) {
        scanEngine.discoverSources()
    }

    fun startShadowMonitoring() = shadowRecycleBin.startMonitoring()

    fun stopShadowMonitoring() = shadowRecycleBin.stopMonitoring()

    suspend fun snapshotShadowBinNow(): Int = withContext(Dispatchers.IO) {
        shadowRecycleBin.snapshotRecentFilesNow()
    }

    fun buildSystemTrashRestoreIntent(items: List<RecoveredFileEntity>): PendingIntent? {
        val uris = items.filter { it.isSystemTrash }.map { Uri.parse(it.sourceUri) }
        return MediaStoreTrashScanner.buildRestoreTrashIntent(context, uris)
    }

    suspend fun markSystemTrashItemsRestored(items: List<RecoveredFileEntity>) {
        val now = System.currentTimeMillis()
        for (item in items) {
            dao.markAsRestored(
                id = item.id,
                restoredPath = item.originalPath,
                restoredAt = now
            )
        }
    }

    suspend fun mountSafFolder(treeUri: Uri): MountedFolderEntity {
        val label = scanEngine.resolveTreeDisplayName(treeUri)
        val entity = MountedFolderEntity(
            treeUri = treeUri.toString(),
            displayName = label
        )
        dao.upsertMountedFolder(entity)
        return entity
    }

    suspend fun unmountSafFolder(treeUri: String) {
        dao.removeMountedFolder(treeUri)
    }

    suspend fun executeScan(
        mode: ScanMode,
        scanFilter: ScanFilterConfig = ScanFilterConfig(),
        onProgress: (LiveScanProgress) -> Unit
    ): ScanSessionEntity {
        val startedAt = System.currentTimeMillis()
        val folders = dao.getMountedFoldersOnce()
        val currentSettings = preferences.settingsFlow.first()
        val effectiveFilter = scanFilter.copy(
            minFileSizeBytes = maxOf(scanFilter.minFileSizeBytes, currentSettings.minFileSizeKb * 1024L)
        )

        val tempSession = ScanSessionEntity(
            mode = mode.name,
            startedAt = startedAt,
            completedAt = startedAt,
            targetsScanned = 1 + folders.size,
            filesInspected = 0,
            bytesScanned = 0L,
            recoverableFound = 0,
            carvedStreamsFound = 0,
            avgIntegrityScore = 0
        )
        val sessionId = dao.insertScanSession(tempSession)

        val summary = scanEngine.runScan(
            mode = mode,
            mountedFolders = folders,
            settings = currentSettings,
            sessionId = sessionId,
            scanFilter = effectiveFilter,
            onProgress = onProgress
        )

        dao.clearUnrestoredResults()
        if (summary.files.isNotEmpty()) {
            dao.insertRecoveredFiles(summary.files)
        }

        summary.folderCounts.forEach { (uri, count) ->
            dao.updateMountedFolderCount(uri, count)
        }

        val avgScore = if (summary.files.isEmpty()) 0
        else summary.files.map { it.integrityScore }.average().toInt()

        val completedSession = tempSession.copy(
            id = sessionId,
            completedAt = System.currentTimeMillis(),
            targetsScanned = summary.targetsScanned,
            filesInspected = summary.filesInspected,
            bytesScanned = summary.bytesScanned,
            recoverableFound = summary.files.size,
            carvedStreamsFound = summary.carvedStreamsFound,
            avgIntegrityScore = avgScore
        )
        dao.insertScanSession(completedSession)
        return completedSession
    }

    suspend fun restoreFiles(items: List<RecoveredFileEntity>): Int {
        val currentSettings = preferences.settingsFlow.first()
        var restoredCount = 0
        for (item in items) {
            try {
                if (currentSettings.autoRepairClippedMedia && item.canBinaryRepair) {
                    val result = scanEngine.repairAndRestoreToVault(item)
                    dao.markRepairedAndRestored(
                        id = item.id,
                        restoredPath = result.restoredFile.absolutePath,
                        restoredAt = System.currentTimeMillis(),
                        newScore = result.updatedScore,
                        newTier = result.updatedTier,
                        newSummary = result.updatedSummary
                    )
                } else {
                    val restoredFile = scanEngine.restoreToVault(item, autoRepairClipped = false)
                    dao.markAsRestored(
                        id = item.id,
                        restoredPath = restoredFile.absolutePath,
                        restoredAt = System.currentTimeMillis()
                    )
                }
                restoredCount++
            } catch (_: Exception) {
                // Skip individual failure and continue batch
            }
        }
        return restoredCount
    }

    suspend fun repairAndRestoreSingleFile(item: RecoveredFileEntity): RepairedRestoreResult {
        val result = scanEngine.repairAndRestoreToVault(item)
        dao.markRepairedAndRestored(
            id = item.id,
            restoredPath = result.restoredFile.absolutePath,
            restoredAt = System.currentTimeMillis(),
            newScore = result.updatedScore,
            newTier = result.updatedTier,
            newSummary = result.updatedSummary
        )
        return result
    }

    suspend fun exportFilesToFolder(items: List<RecoveredFileEntity>, destTreeUri: Uri): Int {
        return scanEngine.exportToSafFolder(items, destTreeUri)
    }

    suspend fun deleteVaultEntry(item: RecoveredFileEntity) {
        item.restoredFilePath?.let { path ->
            runCatching { File(path).delete() }
        }
        dao.deleteRecoveredFile(item.id)
    }

    suspend fun protectMediaUris(uris: List<Uri>): Int {
        return scanEngine.protectMediaUris(uris)
    }

    suspend fun seedRecoveryLabSamples(): Int {
        return scanEngine.seedRecoveryLabSamples()
    }

    suspend fun setCarveEmbeddedStreams(enabled: Boolean) = preferences.setCarveEmbeddedStreams(enabled)
    suspend fun setAutoRepairExtensions(enabled: Boolean) = preferences.setAutoRepairExtensions(enabled)
    suspend fun setAutoRepairClippedMedia(enabled: Boolean) = preferences.setAutoRepairClippedMedia(enabled)
    suspend fun setFlagDuplicates(enabled: Boolean) = preferences.setFlagDuplicates(enabled)
    suspend fun setShadowBinEnabled(enabled: Boolean) = preferences.setShadowBinEnabled(enabled)
    suspend fun setMinFileSizeKb(minKb: Int) = preferences.setMinFileSizeKb(minKb)
    suspend fun setDarkThemeEnabled(enabled: Boolean) = preferences.setDarkThemeEnabled(enabled)

    fun readStorageTelemetry(): StorageTelemetry {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val total = stat.totalBytes
            val avail = stat.availableBytes
            val used = (total - avail).coerceAtLeast(0L)
            val vaultSize = calculateFolderSize(scanEngine.restoredVaultRoot)
            StorageTelemetry(
                totalBytes = total,
                usedBytes = used,
                availableBytes = avail,
                vaultBytes = vaultSize
            )
        } catch (_: Exception) {
            StorageTelemetry(0L, 0L, 0L, 0L)
        }
    }

    private fun calculateFolderSize(dir: File): Long {
        if (!dir.exists()) return 0L
        var sum = 0L
        dir.walkTopDown().forEach { if (it.isFile) sum += it.length() }
        return sum
    }
}
