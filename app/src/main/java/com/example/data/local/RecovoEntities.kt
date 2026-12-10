package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class ScanMode(
    val displayName: String,
    val badge: String,
    val description: String,
    val depthLevel: Int
) {
    QUICK(
        displayName = "Quick Scan",
        badge = "PASS 1",
        description = "Fast directory index, hidden trash & residual file metadata scan",
        depthLevel = 1
    ),
    DEEP(
        displayName = "Deep Scan",
        badge = "PASS 2",
        description = "Raw binary magic-byte header verification, entropy & stripped extension repair",
        depthLevel = 2
    ),
    ULTRA(
        displayName = "Ultra Scan",
        badge = "MAX DEEP",
        description = "Sliding-window embedded media carving & full structural verification",
        depthLevel = 3
    )
}

enum class MediaCategory(val label: String) {
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    OTHER("System")
}

enum class IntegrityTier(val label: String) {
    INTACT("Intact"),
    REPAIRABLE("Repairable"),
    FRAGMENTED("Fragmented")
}

@Entity(tableName = "scan_sessions")
data class ScanSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mode: String,
    val startedAt: Long,
    val completedAt: Long,
    val targetsScanned: Int,
    val filesInspected: Int,
    val bytesScanned: Long,
    val recoverableFound: Int,
    val carvedStreamsFound: Int,
    val avgIntegrityScore: Int
)

@Entity(tableName = "recovered_files")
data class RecoveredFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val displayName: String,
    val originalPath: String,
    val sourceUri: String,
    val isSafUri: Boolean,
    val isCarvedStream: Boolean,
    val carvedCachePath: String?,
    val category: String,
    val detectedFormat: String,
    val mimeType: String,
    val magicHex: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val recoveryOrigin: String,
    val integrityScore: Int,
    val integrityTier: String,
    val forensicSummary: String,
    val shannonEntropy: Float,
    val headerScore: Float,
    val trailerValid: Boolean,
    val nullByteRatio: Float,
    val extensionRepaired: Boolean,
    val sha256Hash: String,
    val isDuplicate: Boolean,
    val hexPreview: String,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val isSystemTrash: Boolean = false,
    val trashExpiresAt: Long? = null,
    val isRestored: Boolean = false,
    val restoredFilePath: String? = null,
    val restoredAt: Long? = null
)

@Entity(tableName = "mounted_folders")
data class MountedFolderEntity(
    @PrimaryKey val treeUri: String,
    val displayName: String,
    val addedAt: Long = System.currentTimeMillis(),
    val lastScannedCount: Int = 0
)
