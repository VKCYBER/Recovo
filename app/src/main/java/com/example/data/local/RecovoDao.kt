package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RecovoDao {

    // --- Scan Sessions ---
    @Query("SELECT * FROM scan_sessions ORDER BY completedAt DESC LIMIT 30")
    fun observeScanSessions(): Flow<List<ScanSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScanSession(session: ScanSessionEntity): Long

    // --- Recovered Files ---
    @Query("SELECT * FROM recovered_files ORDER BY integrityScore DESC, lastModified DESC")
    fun observeAllRecoveredFiles(): Flow<List<RecoveredFileEntity>>

    @Query("SELECT * FROM recovered_files WHERE isRestored = 1 ORDER BY restoredAt DESC")
    fun observeRestoredFiles(): Flow<List<RecoveredFileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecoveredFiles(files: List<RecoveredFileEntity>)

    @Query("DELETE FROM recovered_files WHERE isRestored = 0")
    suspend fun clearUnrestoredResults()

    @Query(
        "UPDATE recovered_files SET isRestored = 1, restoredFilePath = :restoredPath, restoredAt = :restoredAt WHERE id = :id"
    )
    suspend fun markAsRestored(id: Long, restoredPath: String, restoredAt: Long)

    @Query(
        "UPDATE recovered_files SET isRestored = 1, restoredFilePath = :restoredPath, restoredAt = :restoredAt, " +
            "integrityScore = :newScore, integrityTier = :newTier, trailerValid = 1, canBinaryRepair = 0, " +
            "forensicSummary = :newSummary WHERE id = :id"
    )
    suspend fun markRepairedAndRestored(
        id: Long,
        restoredPath: String,
        restoredAt: Long,
        newScore: Int,
        newTier: String,
        newSummary: String
    )

    @Query("DELETE FROM recovered_files WHERE id = :id")
    suspend fun deleteRecoveredFile(id: Long)

    // --- Mounted SAF Folders ---
    @Query("SELECT * FROM mounted_folders ORDER BY addedAt DESC")
    fun observeMountedFolders(): Flow<List<MountedFolderEntity>>

    @Query("SELECT * FROM mounted_folders ORDER BY addedAt DESC")
    suspend fun getMountedFoldersOnce(): List<MountedFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMountedFolder(folder: MountedFolderEntity)

    @Query("UPDATE mounted_folders SET lastScannedCount = :count WHERE treeUri = :treeUri")
    suspend fun updateMountedFolderCount(treeUri: String, count: Int)

    @Query("DELETE FROM mounted_folders WHERE treeUri = :treeUri")
    suspend fun removeMountedFolder(treeUri: String)
}
