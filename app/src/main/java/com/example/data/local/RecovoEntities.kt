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
        description = "Fast directory index, system trash, shadow bin & recent metadata scan",
        depthLevel = 1
    ),
    DEEP(
        displayName = "Deep Scan",
        badge = "PASS 2",
        description = "Binary magic-byte verification across 20 formats, entropy & extension repair",
        depthLevel = 2
    ),
    ULTRA(
        displayName = "Ultra Scan",
        badge = "CARVE",
        description = "64 KB chunked .thumbdata carving (JPEG/PNG/PDF/WebP) & structural check",
        depthLevel = 3
    ),
    DEEPEST(
        displayName = "Deepest Scan",
        badge = "ALL-TIME",
        description = "Maximum-depth multi-year archive walk, LOST.DIR & messaging caches, 7-format carving & EXIF historical date extraction",
        depthLevel = 4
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
    val effectiveDateMillis: Long = lastModified,
    val dateSource: String = "Filesystem",
    val ageBucket: String = "LAST_7_DAYS",
    val relativeAgeLabel: String = "Today",
    val recoveryOrigin: String,
    val sourceApp: String = "Device Storage",
    val cameraDevice: String? = null,
    val recoveryMethod: String = "Direct Signature Match",
    val containerOffsetHex: String? = null,
    val canBinaryRepair: Boolean = false,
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

fun RecoveredFileEntity.recoveryEvidenceLabel(): String? {
    val pathParts = originalPath
        .replace('\\', '/')
        .split('/')
        .map { it.lowercase() }
    val sourceName = originalPath.substringAfterLast('/').lowercase()

    return when {
        isSystemTrash -> "SYSTEM TRASH"
        recoveryOrigin.startsWith("Shadow", ignoreCase = true) &&
            recoveryOrigin.contains("deleted", ignoreCase = true) -> "DELETED BACKUP"
        displayName.startsWith(".trashed-", ignoreCase = true) ||
            sourceName.startsWith(".trashed-") -> "TRASH MARKER"
        "lost.dir" in pathParts -> "ORPHANED"
        pathParts.any {
            it == ".trash" ||
                it.startsWith(".trash-") ||
                it == ".recyclebin" ||
                it == "\$recycle.bin" ||
                it == "recycler" ||
                it == "recycle.bin"
        } -> "TRASH FOLDER"
        else -> null
    }
}

fun RecoveredFileEntity.isDeletedOrOrphaned(): Boolean = recoveryEvidenceLabel() != null

@Entity(tableName = "mounted_folders")
data class MountedFolderEntity(
    @PrimaryKey val treeUri: String,
    val displayName: String,
    val addedAt: Long = System.currentTimeMillis(),
    val lastScannedCount: Int = 0
)
