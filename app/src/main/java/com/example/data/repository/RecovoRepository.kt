package com.example.data.repository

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
import com.example.engine.LiveScanProgress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
    private val scanEngine: DeepScanEngine
) {
    val recoveredFiles: Flow<List<RecoveredFileEntity>> = dao.observeAllRecoveredFiles()
    val restoredFiles: Flow<List<RecoveredFileEntity>> = dao.observeRestoredFiles()
    val scanSessions: Flow<List<ScanSessionEntity>> = dao.observeScanSessions()
    val mountedFolders: Flow<List<MountedFolderEntity>> = dao.observeMountedFolders()
    val settings: Flow<RecovoSettings> = preferences.settingsFlow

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
        onProgress: (LiveScanProgress) -> Unit
    ): ScanSessionEntity {
        val startedAt = System.currentTimeMillis()
        val folders = dao.getMountedFoldersOnce()
        val currentSettings = preferences.settingsFlow.first()

        // Create session placeholder to link discovered files
        val tempSession = ScanSessionEntity(
            mode = mode.name,
            startedAt = startedAt,
            completedAt = startedAt,
            targetsScanned = 1 + folders.size,
            filesInspected = 0,
            bytesScanned = 0L,
            recoverableFound = 0,
            carvedStreamsFound = 0,
            avgAiConfidence = 0
        )
        val sessionId = dao.insertScanSession(tempSession)

        val summary = scanEngine.runScan(
            mode = mode,
            mountedFolders = folders,
            settings = currentSettings,
            sessionId = sessionId,
            onProgress = onProgress
        )

        dao.clearUnrestoredResults()
        if (summary.files.isNotEmpty()) {
            dao.insertRecoveredFiles(summary.files)
        }

        summary.folderCounts.forEach { (uri, count) ->
            dao.updateMountedFolderCount(uri, count)
        }

        val avgConf = if (summary.files.isEmpty()) 0
        else summary.files.map { it.aiConfidence }.average().toInt()

        val completedSession = tempSession.copy(
            id = sessionId,
            completedAt = System.currentTimeMillis(),
            targetsScanned = summary.targetsScanned,
            filesInspected = summary.filesInspected,
            bytesScanned = summary.bytesScanned,
            recoverableFound = summary.files.size,
            carvedStreamsFound = summary.carvedStreamsFound,
            avgAiConfidence = avgConf
        )
        dao.insertScanSession(completedSession)
        return completedSession
    }

    suspend fun restoreFiles(items: List<RecoveredFileEntity>): Int {
        var restoredCount = 0
        for (item in items) {
            try {
                val restoredFile = scanEngine.restoreToVault(item)
                dao.markAsRestored(
                    id = item.id,
                    restoredPath = restoredFile.absolutePath,
                    restoredAt = System.currentTimeMillis()
                )
                restoredCount++
            } catch (_: Exception) {
                // Skip individual failure and continue batch
            }
        }
        return restoredCount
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
    suspend fun setFlagDuplicates(enabled: Boolean) = preferences.setFlagDuplicates(enabled)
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
