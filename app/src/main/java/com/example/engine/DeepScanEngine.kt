package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.data.local.MediaCategory
import com.example.data.local.MountedFolderEntity
import com.example.data.local.RecovoSettings
import com.example.data.local.RecoveredFileEntity
import com.example.data.local.ScanMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.sin

data class LiveScanProgress(
    val isScanning: Boolean = false,
    val mode: ScanMode = ScanMode.DEEPEST,
    val progressFraction: Float = 0f,
    val currentStage: String = "Ready",
    val currentPath: String = "",
    val filesInspected: Int = 0,
    val bytesScanned: Long = 0L,
    val recoverableFound: Int = 0,
    val carvedStreamsFound: Int = 0,
    val systemTrashFound: Int = 0,
    val sectorStates: List<Int> = List(64) { 0 }
)

data class ScanCandidate(
    val displayName: String,
    val pathLabel: String,
    val uriString: String,
    val isSafUri: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val originTag: String,
    val localFile: File? = null,
    val isSystemTrash: Boolean = false,
    val trashExpiresAt: Long? = null
)

data class ScanFilterConfig(
    val targetMediaFocus: MediaCategory? = null,
    val minFileSizeBytes: Long = 1_024L,
    val targetedSource: DiscoveredSource? = null
)

data class RepairedRestoreResult(
    val restoredFile: File,
    val report: BinaryRepairReport,
    val updatedScore: Int,
    val updatedTier: String,
    val updatedSummary: String
)

data class DeepScanSummary(
    val files: List<RecoveredFileEntity>,
    val targetsScanned: Int,
    val filesInspected: Int,
    val bytesScanned: Long,
    val carvedStreamsFound: Int,
    val folderCounts: Map<String, Int>
)

class DeepScanEngine(
    private val context: Context,
    private val shadowRecycleBin: ShadowRecycleBinManager
) {

    private val carvedCacheDir: File
        get() = File(context.cacheDir, "recovo_carved").apply { mkdirs() }

    private val labSandboxDir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "Recovo_RecoveryLab")
            .apply { mkdirs() }

    private val recycleShieldDir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "Recovo_RecycleShield")
            .apply { mkdirs() }

    val restoredVaultRoot: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "Recovo_Restored")
            .apply { mkdirs() }

    fun hasAllFilesAccess(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    }

    fun discoverSources(): List<DiscoveredSource> {
        return StorageSourceScanner.discoverSources(
            context = context,
            shadowRecycleBin = shadowRecycleBin,
            hasAllFilesAccess = hasAllFilesAccess()
        )
    }

    suspend fun runScan(
        mode: ScanMode,
        mountedFolders: List<MountedFolderEntity>,
        settings: RecovoSettings,
        sessionId: Long,
        scanFilter: ScanFilterConfig = ScanFilterConfig(),
        onProgress: (LiveScanProgress) -> Unit
    ): DeepScanSummary = withContext(Dispatchers.IO) {
        val sectors = MutableList(64) { 0 }
        val candidates = mutableListOf<ScanCandidate>()
        val seenCandidateKeys = HashSet<String>()
        val folderCounts = mutableMapOf<String, Int>()
        var targetsScanned = 1
        var systemTrashFound = 0
        val isDeepest = mode == ScanMode.DEEPEST
        val targetSource = scanFilter.targetedSource

        fun addUniqueCandidate(c: ScanCandidate) {
            val key = c.localFile?.absolutePath ?: c.uriString
            if (seenCandidateKeys.add(key)) {
                candidates.add(c)
            }
        }

        onProgress(
            LiveScanProgress(
                isScanning = true,
                mode = mode,
                progressFraction = 0.04f,
                currentStage = when {
                    targetSource != null -> "Targeted Source Scan · Crawling ${targetSource.name}…"
                    isDeepest -> "Deepest Pass · Mapping multi-year archives, SD volumes, LOST.DIR & trash…"
                    else -> "Enumerating trash, shadow bin, caches & mounted folders…"
                },
                currentPath = targetSource?.pathDisplay ?: "/storage/local_partitions",
                sectorStates = sectors.toList()
            )
        )

        if (targetSource != null) {
            // Laser-focused deep scan on the exact user-selected DiscoveredSource
            when {
                targetSource.isSystemTrash && MediaStoreTrashScanner.isSupported() -> {
                    val trashedItems = MediaStoreTrashScanner.queryTrashedMedia(context)
                    for (trash in trashedItems) {
                        addUniqueCandidate(
                            ScanCandidate(
                                displayName = trash.displayName,
                                pathLabel = trash.relativePath,
                                uriString = trash.contentUri.toString(),
                                isSafUri = true,
                                sizeBytes = trash.sizeBytes,
                                lastModified = trash.dateModifiedMillis,
                                originTag = "System Trash",
                                localFile = null,
                                isSystemTrash = true,
                                trashExpiresAt = trash.dateExpiresMillis
                            )
                        )
                    }
                    systemTrashFound = trashedItems.size
                }
                targetSource.id == "shadow_bin" -> {
                    val shadowEntries = shadowRecycleBin.listShadowEntries()
                    for (entry in shadowEntries) {
                        addUniqueCandidate(
                            ScanCandidate(
                                displayName = entry.originalName,
                                pathLabel = entry.originalPath,
                                uriString = Uri.fromFile(entry.shadowFile).toString(),
                                isSafUri = false,
                                sizeBytes = entry.shadowFile.length(),
                                lastModified = entry.shadowFile.lastModified(),
                                originTag = if (entry.originalDeleted) "Shadow Bin · Deleted" else "Shadow Recycle Bin",
                                localFile = entry.shadowFile
                            )
                        )
                    }
                }
                targetSource.id == "local_lab_shield" -> {
                    collectLocalDirectory(labSandboxDir, "Local Recovery Lab", ::addUniqueCandidate, maxDepth = 10)
                    collectLocalDirectory(recycleShieldDir, "Recycle Shield", ::addUniqueCandidate, maxDepth = 10)
                }
                targetSource.directory != null -> {
                    collectTargetedDirectoryDeep(
                        rootDir = targetSource.directory,
                        originLabel = targetSource.name,
                        maxDepth = if (isDeepest) 12 else 8,
                        maxItems = if (isDeepest) 2_000 else 800,
                        addCandidate = ::addUniqueCandidate
                    )
                }
            }
        } else {
            // TRICK C: Android 11+ Native MediaStore System Trash Query
            if (MediaStoreTrashScanner.isSupported()) {
                val trashedItems = MediaStoreTrashScanner.queryTrashedMedia(context)
                for (trash in trashedItems) {
                    addUniqueCandidate(
                        ScanCandidate(
                            displayName = trash.displayName,
                            pathLabel = trash.relativePath,
                            uriString = trash.contentUri.toString(),
                            isSafUri = true,
                            sizeBytes = trash.sizeBytes,
                            lastModified = trash.dateModifiedMillis,
                            originTag = "System Trash",
                            localFile = null,
                            isSystemTrash = true,
                            trashExpiresAt = trash.dateExpiresMillis
                        )
                    )
                }
                systemTrashFound = trashedItems.size
                if (trashedItems.isNotEmpty()) targetsScanned++
            }

            // TRICK B: Preventative Shadow Recycle Bin backups (FileObserver snapshots)
            val shadowEntries = shadowRecycleBin.listShadowEntries()
            for (entry in shadowEntries) {
                addUniqueCandidate(
                    ScanCandidate(
                        displayName = entry.originalName,
                        pathLabel = entry.originalPath,
                        uriString = Uri.fromFile(entry.shadowFile).toString(),
                        isSafUri = false,
                        sizeBytes = entry.shadowFile.length(),
                        lastModified = entry.shadowFile.lastModified(),
                        originTag = if (entry.originalDeleted) "Shadow Bin · Deleted" else "Shadow Recycle Bin",
                        localFile = entry.shadowFile
                    )
                )
            }
            if (shadowEntries.isNotEmpty()) targetsScanned++

            // TRICK A (External + Removable SD/OTG Volumes): Deep multi-year crawl
            if (hasAllFilesAccess()) {
                onProgress(
                    LiveScanProgress(
                        isScanning = true,
                        mode = mode,
                        progressFraction = 0.08f,
                        currentStage = if (isDeepest) {
                            "Deepest Walk · Scanning SD cards, LOST.DIR, WhatsApp/Telegram & .thumbdata…"
                        } else {
                            "Scanning external .thumbnails, .thumbdata & hidden caches…"
                        },
                        currentPath = Environment.getExternalStorageDirectory().absolutePath,
                        systemTrashFound = systemTrashFound,
                        sectorStates = sectors.toList()
                    )
                )
                collectExternalHiddenAndHistoricalCaches(mode, ::addUniqueCandidate)
                targetsScanned++

                // Also sweep mounted removable MicroSD / USB OTG volumes
                val primaryRoot = Environment.getExternalStorageDirectory()
                val removableVolumes = StorageSourceScanner.detectRemovableStorageRoots(context, primaryRoot)
                for (vol in removableVolumes) {
                    collectTargetedDirectoryDeep(
                        rootDir = vol,
                        originLabel = "SD Card (${vol.name})",
                        maxDepth = if (isDeepest) 8 else 5,
                        maxItems = if (isDeepest) 600 else 250,
                        addCandidate = ::addUniqueCandidate
                    )
                    targetsScanned++
                }
            }

            // Local app partitions (RecoveryLab, RecycleShield, residual cache)
            collectLocalDirectory(labSandboxDir, "Local Recovery Lab", ::addUniqueCandidate, maxDepth = if (isDeepest) 8 else 5)
            collectLocalDirectory(recycleShieldDir, "Recycle Shield", ::addUniqueCandidate, maxDepth = if (isDeepest) 8 else 5)
            collectResidualCache(::addUniqueCandidate)

            // User-mounted Android Storage Access Framework folders
            val safMaxDepth = if (isDeepest) 8 else 4
            val safMaxItems = if (isDeepest) 1_000 else 450
            for (folder in mountedFolders) {
                coroutineContext.ensureActive()
                val treeUri = Uri.parse(folder.treeUri)
                val beforeCount = candidates.size
                try {
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    collectSafTreeRecursive(
                        treeUri = treeUri,
                        parentDocId = rootDocId,
                        pathPrefix = folder.displayName,
                        addCandidate = ::addUniqueCandidate,
                        currentCount = { candidates.size },
                        maxItems = safMaxItems,
                        maxDepth = safMaxDepth,
                        depth = 0
                    )
                    targetsScanned++
                } catch (_: SecurityException) {
                    // Skip revoked tree safely
                } catch (_: Exception) {
                    // Skip unreadable tree safely
                }
                folderCounts[folder.treeUri] = candidates.size - beforeCount
            }
        }

        val results = mutableListOf<RecoveredFileEntity>()
        val seenHashes = mutableSetOf<String>()
        var filesInspected = 0
        var bytesScanned = 0L
        var carvedCount = 0

        val totalWork = maxOf(candidates.size, 1)

        val shouldCarve = (mode == ScanMode.ULTRA || mode == ScanMode.DEEPEST) && settings.carveEmbeddedStreams
        if (shouldCarve) {
            carvedCacheDir.listFiles()?.forEach { it.delete() }
        }

        for ((index, candidate) in candidates.withIndex()) {
            coroutineContext.ensureActive()

            val sectorIdx = (index * 64 / totalWork).coerceIn(0, 63)
            sectors[sectorIdx] = 1

            onProgress(
                LiveScanProgress(
                    isScanning = true,
                    mode = mode,
                    progressFraction = 0.12f + (index.toFloat() / totalWork) * 0.84f,
                    currentStage = when (mode) {
                        ScanMode.QUICK -> "Pass 1 · Indexing system trash, shadow bin & metadata"
                        ScanMode.DEEP -> "Pass 2 · Analyzing hidden caches & 20 binary magic headers"
                        ScanMode.ULTRA -> "Pass 3 · Chunked .thumbdata carving & integrity check"
                        ScanMode.DEEPEST -> "Pass 4 · Deepest 7-format carving & multi-year EXIF date recovery"
                    },
                    currentPath = candidate.pathLabel,
                    filesInspected = filesInspected,
                    bytesScanned = bytesScanned,
                    recoverableFound = results.size,
                    carvedStreamsFound = carvedCount,
                    systemTrashFound = systemTrashFound,
                    sectorStates = sectors.toList()
                )
            )

            filesInspected++

            val nameLower = candidate.displayName.lowercase()
            val isContainerForCarving = nameLower.endsWith(".bin") ||
                nameLower.contains("thumbdata") ||
                nameLower.endsWith(".cache") ||
                nameLower.endsWith(".vcache") ||
                (isDeepest && (
                    nameLower.endsWith(".db") ||
                        nameLower.endsWith(".sqlite") ||
                        nameLower.endsWith(".dat") ||
                        nameLower.endsWith(".exo") ||
                        (nameLower == ".nomedia" && candidate.sizeBytes >= 2_048L)
                    ))

            if (shouldCarve && isContainerForCarving) {
                val carvedArtifacts = carveCandidateStreaming(candidate, deepestMode = isDeepest) { !coroutineContext.isActive }
                bytesScanned += candidate.sizeBytes
                if (carvedArtifacts.isNotEmpty()) {
                    for (artifact in carvedArtifacts) {
                        coroutineContext.ensureActive()
                        analyzeCarvedArtifact(
                            artifact = artifact,
                            sourceCandidate = candidate,
                            sessionId = sessionId,
                            settings = settings,
                            seenHashes = seenHashes
                        )?.let { entity ->
                            val matchesFocus = scanFilter.targetMediaFocus == null ||
                                entity.category == scanFilter.targetMediaFocus.name
                            val matchesMinSize = entity.sizeBytes >= scanFilter.minFileSizeBytes
                            if (matchesFocus && matchesMinSize) {
                                results.add(entity)
                                carvedCount++
                            }
                        }
                    }
                    sectors[sectorIdx] = 3
                    delay(25)
                    continue
                }
            }

            if (mode == ScanMode.QUICK && isContainerForCarving) {
                sectors[sectorIdx] = 0
                continue
            }

            if (candidate.sizeBytes in 1 until scanFilter.minFileSizeBytes && !candidate.isSystemTrash) {
                sectors[sectorIdx] = 0
                continue
            }

            val readPayload = readCandidateBytes(candidate, mode)
            bytesScanned += readPayload.bytesRead

            if (readPayload.header.isEmpty() && candidate.sizeBytes <= 0L) {
                sectors[sectorIdx] = 4
                continue
            }

            val isHiddenOrTemp = candidate.displayName.startsWith(".") ||
                nameLower.endsWith(".tmp") ||
                nameLower.endsWith(".bak") ||
                nameLower.endsWith(".chk") ||
                !candidate.displayName.contains('.')

            val probeBytes = if (mode == ScanMode.QUICK) null else readPayload.fullImageProbe
            val analysis = ForensicFileAnalyzer.analyze(
                originalFileName = candidate.displayName,
                originalPath = candidate.pathLabel,
                originTag = candidate.originTag,
                sizeBytes = maxOf(candidate.sizeBytes, readPayload.bytesRead),
                lastModifiedMillis = candidate.lastModified,
                headerBuffer = readPayload.header,
                tailBuffer = readPayload.tail,
                fullImageBytesForProbe = probeBytes,
                isCarvedStream = false,
                isSystemTrash = candidate.isSystemTrash,
                autoRepairExtensions = settings.autoRepairExtensions && mode != ScanMode.QUICK && !candidate.isSystemTrash
            )

            // Apply optional pre-scan Media Focus filter
            if (scanFilter.targetMediaFocus != null && analysis.detectedCategory != scanFilter.targetMediaFocus) {
                sectors[sectorIdx] = 0
                continue
            }

            // Skip unrecognized random extensionless junk files that have no valid binary header
            if (!candidate.displayName.contains('.') &&
                analysis.headerScore < 0.8f &&
                !candidate.isSystemTrash &&
                !candidate.originTag.startsWith("Shadow")
            ) {
                sectors[sectorIdx] = 0
                continue
            }

            val isDuplicate = settings.flagDuplicates && !seenHashes.add(analysis.sha256Hash)

            val originLabel = when {
                candidate.isSystemTrash -> "System Trash"
                candidate.originTag.startsWith("Shadow") -> candidate.originTag
                analysis.headerOffsetBytes > 0 -> "Header Offset +${analysis.headerOffsetBytes}B"
                candidate.pathLabel.contains("LOST.DIR", ignoreCase = true) -> "LOST.DIR Orphan"
                candidate.displayName.startsWith(".trashed-") -> "Hidden Trash"
                candidate.displayName.startsWith(".pending-") -> "Pending Cache"
                !candidate.displayName.contains('.') && analysis.extensionRepaired -> "Orphan Header Fixed"
                analysis.extensionRepaired -> "Extension Repaired"
                isHiddenOrTemp -> "Hidden Cache"
                else -> candidate.originTag
            }

            val entity = RecoveredFileEntity(
                sessionId = sessionId,
                displayName = if (candidate.isSystemTrash) candidate.displayName else analysis.suggestedFileName,
                originalPath = candidate.pathLabel,
                sourceUri = candidate.uriString,
                isSafUri = candidate.isSafUri,
                isCarvedStream = false,
                carvedCachePath = null,
                category = analysis.detectedCategory.name,
                detectedFormat = analysis.detectedFormat,
                mimeType = analysis.mimeType,
                magicHex = analysis.magicHex,
                sizeBytes = maxOf(candidate.sizeBytes, readPayload.bytesRead),
                lastModified = candidate.lastModified,
                effectiveDateMillis = analysis.effectiveDateMillis,
                dateSource = analysis.dateSource,
                ageBucket = analysis.ageBucket.name,
                relativeAgeLabel = analysis.relativeAgeLabel,
                recoveryOrigin = originLabel,
                sourceApp = analysis.sourceApp,
                cameraDevice = analysis.cameraDevice,
                recoveryMethod = analysis.recoveryMethod,
                containerOffsetHex = if (analysis.headerOffsetBytes > 0) String.format("0x%X", analysis.headerOffsetBytes) else null,
                canBinaryRepair = analysis.canBinaryRepair,
                integrityScore = analysis.integrityScore,
                integrityTier = analysis.integrityTier.name,
                forensicSummary = analysis.forensicSummary,
                shannonEntropy = analysis.shannonEntropy,
                headerScore = analysis.headerScore,
                trailerValid = analysis.trailerValid,
                nullByteRatio = analysis.nullByteRatio,
                extensionRepaired = analysis.extensionRepaired,
                sha256Hash = analysis.sha256Hash,
                isDuplicate = isDuplicate,
                hexPreview = analysis.hexPreview,
                widthPx = analysis.widthPx,
                heightPx = analysis.heightPx,
                isSystemTrash = candidate.isSystemTrash,
                trashExpiresAt = candidate.trashExpiresAt
            )
            results.add(entity)

            sectors[sectorIdx] = when (analysis.integrityTier.name) {
                "INTACT" -> 2
                "REPAIRABLE" -> 3
                else -> 4
            }

            if (totalWork <= 25) {
                delay(
                    when (mode) {
                        ScanMode.QUICK -> 40L
                        ScanMode.DEEP -> 65L
                        ScanMode.ULTRA -> 85L
                        ScanMode.DEEPEST -> 95L
                    }
                )
            }
        }

        for (i in sectors.indices) {
            if (sectors[i] == 0) sectors[i] = if (results.isNotEmpty()) 2 else 0
        }

        onProgress(
            LiveScanProgress(
                isScanning = false,
                mode = mode,
                progressFraction = 1f,
                currentStage = "Scan Complete",
                currentPath = "${results.size} recoverable items across all dates",
                filesInspected = filesInspected,
                bytesScanned = bytesScanned,
                recoverableFound = results.size,
                carvedStreamsFound = carvedCount,
                systemTrashFound = systemTrashFound,
                sectorStates = sectors.toList()
            )
        )

        DeepScanSummary(
            files = results,
            targetsScanned = targetsScanned,
            filesInspected = filesInspected,
            bytesScanned = bytesScanned,
            carvedStreamsFound = carvedCount,
            folderCounts = folderCounts
        )
    }

    /**
     * Deepest multi-year external storage harvester:
     * Walks /storage/emulated/0 up to depth 10 (in DEEPEST mode), scanning:
     * - Historical LOST.DIR & extensionless orphaned media files
     * - Legacy & modern WhatsApp, Telegram, Snapchat, Instagram, Messenger caches
     * - .thumbnails, .thumbdata4--*, .Trash, .RecycleBin, hidden dot-directories
     */
    private fun collectExternalHiddenAndHistoricalCaches(
        mode: ScanMode,
        addCandidate: (ScanCandidate) -> Unit
    ) {
        val rootDir = Environment.getExternalStorageDirectory()
        if (!rootDir.exists() || !rootDir.canRead()) return

        val isDeepest = mode == ScanMode.DEEPEST
        val maxDepth = when (mode) {
            ScanMode.QUICK -> 3
            ScanMode.DEEP -> 5
            ScanMode.ULTRA -> 7
            ScanMode.DEEPEST -> 10
        }
        val maxExternalItems = when (mode) {
            ScanMode.QUICK -> 150
            ScanMode.DEEP -> 300
            ScanMode.ULTRA -> 600
            ScanMode.DEEPEST -> 1_500
        }
        val minFileBytes = if (isDeepest) 1_536L else 3_000L

        val targetExts = setOf(
            "jpg", "jpeg", "png", "webp", "heic", "gif", "bmp",
            "mp4", "mov", "3gp", "mkv", "avi",
            "mp3", "wav", "m4a", "ogg", "opus", "flac",
            "pdf", "zip", "rar", "7z", "txt", "doc", "docx",
            "tmp", "bak", "chk", "bin", "cache", "dat", "db"
        )
        var added = 0

        // Priority historical locations scanned first so multi-year artifacts are never truncated
        val priorityDirs = listOf(
            File(rootDir, "LOST.DIR") to "LOST.DIR Orphan",
            File(rootDir, "DCIM/.thumbnails") to "Gallery Thumbnail Cache",
            File(rootDir, "Pictures/.thumbnails") to "Pictures Thumbnail Cache",
            File(rootDir, "WhatsApp/Media/.Shared") to "WhatsApp Legacy Cache",
            File(rootDir, "WhatsApp/Media/.Statuses") to "WhatsApp Status Cache",
            File(rootDir, "Android/media/com.whatsapp/WhatsApp/Media") to "WhatsApp Media Archive",
            File(rootDir, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media") to "WhatsApp Business Archive",
            File(rootDir, "Telegram") to "Telegram Archive",
            File(rootDir, ".Trash") to "Hidden Trash",
            File(rootDir, ".Trash-1000") to "Hidden Trash",
            File(rootDir, ".RecycleBin") to "Hidden Recycle Bin",
            File(rootDir, "\$RECYCLE.BIN") to "Windows Recycle Bin",
            File(rootDir, "Recycler") to "Recycle Bin"
        )

        for ((dir, label) in priorityDirs) {
            if (added >= maxExternalItems) break
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
            try {
                dir.walkTopDown().maxDepth(if (isDeepest) 6 else 4).forEach { file ->
                    if (added >= maxExternalItems) return@forEach
                    if (!file.isFile || !file.canRead() || file.length() < minFileBytes) return@forEach
                    val nameLower = file.name.lowercase()
                    val ext = file.extension.lowercase()
                    val allowExtensionless = isDeepest && !file.name.contains('.') && file.length() <= 25L * 1024 * 1024
                    if (ext in targetExts || nameLower.contains("thumbdata") || allowExtensionless) {
                        addCandidate(
                            ScanCandidate(
                                displayName = file.name,
                                pathLabel = file.absolutePath.removePrefix(rootDir.absolutePath),
                                uriString = Uri.fromFile(file).toString(),
                                isSafUri = false,
                                sizeBytes = file.length(),
                                lastModified = file.lastModified(),
                                originTag = label,
                                localFile = file
                            )
                        )
                        added++
                    }
                }
            } catch (_: Exception) {
                // Skip restricted subdirectory
            }
        }

        // Full recursive sweep across external storage (skipping restricted Android/data & Android/obb)
        try {
            rootDir.walkTopDown()
                .maxDepth(maxDepth)
                .onEnter { dir ->
                    val parent = dir.parentFile
                    val isRestrictedAndroidSub = parent != null &&
                        parent.name.equals("Android", ignoreCase = true) &&
                        parent.parentFile == rootDir &&
                        (dir.name.equals("data", ignoreCase = true) || dir.name.equals("obb", ignoreCase = true))
                    !isRestrictedAndroidSub
                }
                .forEach { file ->
                    if (added >= maxExternalItems) return@forEach
                    if (!file.isFile || !file.canRead() || file.length() < minFileBytes) return@forEach

                    val path = file.absolutePath
                    val nameLower = file.name.lowercase()
                    val ext = file.extension.lowercase()

                    val isThumbdataBlob = nameLower.contains("thumbdata")
                    val isHiddenOrCache = path.contains("/.") ||
                        path.contains("cache", ignoreCase = true) ||
                        path.contains("thumbnails", ignoreCase = true) ||
                        path.contains("trash", ignoreCase = true) ||
                        path.contains("LOST.DIR", ignoreCase = true) ||
                        nameLower.endsWith(".tmp") ||
                        nameLower.endsWith(".bak") ||
                        nameLower.endsWith(".chk")

                    val isOldHistoricalArchive = isDeepest &&
                        (System.currentTimeMillis() - file.lastModified() > 90L * 86_400_000L) &&
                        ext in targetExts

                    val isOrphanNoExt = isDeepest &&
                        !file.name.contains('.') &&
                        isHiddenOrCache &&
                        file.length() <= 20L * 1024 * 1024

                    if (isThumbdataBlob && file.length() > 4_096L) {
                        addCandidate(
                            ScanCandidate(
                                displayName = file.name,
                                pathLabel = path.removePrefix(rootDir.absolutePath),
                                uriString = Uri.fromFile(file).toString(),
                                isSafUri = false,
                                sizeBytes = file.length(),
                                lastModified = file.lastModified(),
                                originTag = "Gallery Thumbdata Blob",
                                localFile = file
                            )
                        )
                        added++
                    } else if ((isHiddenOrCache && (ext in targetExts || nameLower.startsWith(".trashed-") || isOrphanNoExt)) || isOldHistoricalArchive) {
                        addCandidate(
                            ScanCandidate(
                                displayName = file.name,
                                pathLabel = path.removePrefix(rootDir.absolutePath),
                                uriString = Uri.fromFile(file).toString(),
                                isSafUri = false,
                                sizeBytes = file.length(),
                                lastModified = file.lastModified(),
                                originTag = when {
                                    path.contains("thumbnails", ignoreCase = true) -> "Thumbnail Cache"
                                    isOldHistoricalArchive && !isHiddenOrCache -> "Historical Archive"
                                    else -> "Hidden Cache"
                                },
                                localFile = file
                            )
                        )
                        added++
                    }
                }
        } catch (_: Exception) {
            // Gracefully handle unreadable OS directories
        }
    }

    private fun carveCandidateStreaming(
        candidate: ScanCandidate,
        deepestMode: Boolean,
        isCancelled: () -> Boolean
    ): List<CarvedArtifact> {
        return try {
            val localFile = candidate.localFile
            if (localFile != null && localFile.exists() && localFile.canRead()) {
                ChunkedBinaryCarver.carveFromFile(
                    blobFile = localFile,
                    outputDir = carvedCacheDir,
                    deepestMode = deepestMode,
                    isCancelled = isCancelled
                )
            } else {
                val uri = Uri.parse(candidate.uriString)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ChunkedBinaryCarver.carveFromStream(
                        inputStream = stream,
                        outputDir = carvedCacheDir,
                        prefix = candidate.displayName.substringBeforeLast('.').take(16),
                        deepestMode = deepestMode,
                        isCancelled = isCancelled
                    )
                } ?: emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun collectTargetedDirectoryDeep(
        rootDir: File,
        originLabel: String,
        maxDepth: Int,
        maxItems: Int,
        addCandidate: (ScanCandidate) -> Unit
    ) {
        if (!rootDir.exists() || !rootDir.isDirectory || !rootDir.canRead()) return
        var added = 0
        try {
            rootDir.walkTopDown()
                .maxDepth(maxDepth)
                .onEnter { dir ->
                    val name = dir.name
                    name != "Recovo_Restored" && name != "recovo_carved"
                }
                .forEach { file ->
                    if (added >= maxItems) return@forEach
                    if (!file.isFile || !file.canRead() || file.length() < 1_024L) return@forEach
                    val rel = file.absolutePath.removePrefix(rootDir.absolutePath).ifBlank { "/${file.name}" }
                    addCandidate(
                        ScanCandidate(
                            displayName = file.name,
                            pathLabel = "${rootDir.name}$rel",
                            uriString = Uri.fromFile(file).toString(),
                            isSafUri = false,
                            sizeBytes = file.length(),
                            lastModified = file.lastModified(),
                            originTag = originLabel,
                            localFile = file
                        )
                    )
                    added++
                }
        } catch (_: Exception) {
            // Skip restricted directory safely
        }
    }

    private fun analyzeCarvedArtifact(
        artifact: CarvedArtifact,
        sourceCandidate: ScanCandidate,
        sessionId: Long,
        settings: RecovoSettings,
        seenHashes: MutableSet<String>
    ): RecoveredFileEntity? {
        val file = artifact.file
        if (!file.exists() || file.length() < 1024L) return null
        val bytes = try {
            if (file.length() <= 3_500_000L) file.readBytes() else readHeadAndTail(file)
        } catch (_: Exception) {
            return null
        }

        val headerSlice = bytes.copyOfRange(0, minOf(bytes.size, 8192))
        val tailStart = (bytes.size - 1024).coerceAtLeast(0)
        val tailSlice = bytes.copyOfRange(tailStart, bytes.size)
        val offsetHex = "0x${String.format("%X", artifact.byteOffset)}"

        val analysis = ForensicFileAnalyzer.analyze(
            originalFileName = file.name,
            originalPath = "${sourceCandidate.pathLabel} @ offset $offsetHex",
            originTag = sourceCandidate.originTag,
            sizeBytes = artifact.sizeBytes,
            lastModifiedMillis = sourceCandidate.lastModified,
            headerBuffer = headerSlice,
            tailBuffer = tailSlice,
            fullImageBytesForProbe = if (file.length() <= 3_500_000L) bytes else null,
            isCarvedStream = true,
            isSystemTrash = false,
            autoRepairExtensions = settings.autoRepairExtensions
        )

        val isDuplicate = settings.flagDuplicates && !seenHashes.add(analysis.sha256Hash)

        return RecoveredFileEntity(
            sessionId = sessionId,
            displayName = analysis.suggestedFileName,
            originalPath = "${sourceCandidate.pathLabel} @ offset $offsetHex",
            sourceUri = Uri.fromFile(file).toString(),
            isSafUri = false,
            isCarvedStream = true,
            carvedCachePath = file.absolutePath,
            category = analysis.detectedCategory.name,
            detectedFormat = analysis.detectedFormat,
            mimeType = analysis.mimeType,
            magicHex = analysis.magicHex,
            sizeBytes = artifact.sizeBytes,
            lastModified = sourceCandidate.lastModified,
            effectiveDateMillis = analysis.effectiveDateMillis,
            dateSource = analysis.dateSource,
            ageBucket = analysis.ageBucket.name,
            relativeAgeLabel = analysis.relativeAgeLabel,
            recoveryOrigin = analysis.recoveryMethod,
            sourceApp = analysis.sourceApp,
            cameraDevice = analysis.cameraDevice,
            recoveryMethod = analysis.recoveryMethod,
            containerOffsetHex = offsetHex,
            canBinaryRepair = analysis.canBinaryRepair,
            integrityScore = analysis.integrityScore,
            integrityTier = analysis.integrityTier.name,
            forensicSummary = analysis.forensicSummary,
            shannonEntropy = analysis.shannonEntropy,
            headerScore = analysis.headerScore,
            trailerValid = analysis.trailerValid,
            nullByteRatio = analysis.nullByteRatio,
            extensionRepaired = analysis.extensionRepaired,
            sha256Hash = analysis.sha256Hash,
            isDuplicate = isDuplicate,
            hexPreview = analysis.hexPreview,
            widthPx = analysis.widthPx,
            heightPx = analysis.heightPx
        )
    }

    private fun readHeadAndTail(file: File): ByteArray {
        val len = file.length()
        return RandomAccessFile(file, "r").use { raf ->
            val h = ByteArray(4096)
            val hr = raf.read(h).coerceAtLeast(0)
            raf.seek((len - 512).coerceAtLeast(0))
            val t = ByteArray(512)
            val tr = raf.read(t).coerceAtLeast(0)
            h.copyOf(hr) + t.copyOf(tr)
        }
    }

    private data class ReadPayload(
        val header: ByteArray,
        val tail: ByteArray,
        val fullImageProbe: ByteArray?,
        val bytesRead: Long
    )

    private fun readCandidateBytes(candidate: ScanCandidate, mode: ScanMode): ReadPayload {
        return try {
            val localFile = candidate.localFile
            if (localFile != null && localFile.exists() && localFile.canRead()) {
                val fileLen = localFile.length()
                if (fileLen <= 0L) {
                    return ReadPayload(ByteArray(0), ByteArray(0), null, 0L)
                }
                val readFullLimit = when (mode) {
                    ScanMode.DEEPEST -> 3_500_000L
                    ScanMode.ULTRA -> 2_500_000L
                    else -> 1_200_000L
                }
                if (fileLen <= readFullLimit) {
                    val all = localFile.readBytes()
                    val header = all.copyOfRange(0, minOf(all.size, 8192))
                    val tailStart = (all.size - 1024).coerceAtLeast(0)
                    val tail = all.copyOfRange(tailStart, all.size)
                    ReadPayload(
                        header = header,
                        tail = tail,
                        fullImageProbe = all,
                        bytesRead = all.size.toLong()
                    )
                } else {
                    RandomAccessFile(localFile, "r").use { raf ->
                        val header = ByteArray(8192)
                        val hRead = raf.read(header).coerceAtLeast(0)
                        val tailSize = 1024
                        raf.seek((fileLen - tailSize).coerceAtLeast(0))
                        val tail = ByteArray(tailSize)
                        val tRead = raf.read(tail).coerceAtLeast(0)
                        ReadPayload(
                            header = header.copyOf(hRead),
                            tail = tail.copyOf(tRead),
                            fullImageProbe = null,
                            bytesRead = fileLen
                        )
                    }
                }
            } else {
                val uri = Uri.parse(candidate.uriString)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val maxRead = if (mode == ScanMode.DEEPEST || mode == ScanMode.ULTRA) 2_500_000 else 512_000
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(16_384)
                    var total = 0
                    while (total < maxRead) {
                        val n = stream.read(buf, 0, minOf(buf.size, maxRead - total))
                        if (n <= 0) break
                        baos.write(buf, 0, n)
                        total += n
                    }
                    val all = baos.toByteArray()
                    val header = all.copyOfRange(0, minOf(all.size, 8192))
                    val tailStart = (all.size - 1024).coerceAtLeast(0)
                    val tail = all.copyOfRange(tailStart, all.size)
                    ReadPayload(
                        header = header,
                        tail = tail,
                        fullImageProbe = if (all.size <= 2_500_000) all else null,
                        bytesRead = maxOf(candidate.sizeBytes, all.size.toLong())
                    )
                } ?: ReadPayload(ByteArray(0), ByteArray(0), null, 0L)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ReadPayload(ByteArray(0), ByteArray(0), null, 0L)
        }
    }

    private fun collectLocalDirectory(
        dir: File,
        originTag: String,
        addCandidate: (ScanCandidate) -> Unit,
        maxDepth: Int = 5,
        depth: Int = 0
    ) {
        if (depth > maxDepth || !dir.exists() || !dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (file in children) {
            if (file.isDirectory) {
                if (file.name == "Recovo_Restored" || file.name == "recovo_carved") continue
                collectLocalDirectory(file, originTag, addCandidate, maxDepth, depth + 1)
            } else if (file.isFile) {
                addCandidate(
                    ScanCandidate(
                        displayName = file.name,
                        pathLabel = "${dir.name}/${file.name}",
                        uriString = Uri.fromFile(file).toString(),
                        isSafUri = false,
                        sizeBytes = file.length(),
                        lastModified = file.lastModified(),
                        originTag = originTag,
                        localFile = file
                    )
                )
            }
        }
    }

    private fun collectResidualCache(addCandidate: (ScanCandidate) -> Unit) {
        val extCache = context.externalCacheDir ?: return
        if (!extCache.exists()) return
        collectLocalDirectory(extCache, "Residual Cache", addCandidate, maxDepth = 4, depth = 0)
    }

    private fun collectSafTreeRecursive(
        treeUri: Uri,
        parentDocId: String,
        pathPrefix: String,
        addCandidate: (ScanCandidate) -> Unit,
        currentCount: () -> Int,
        maxItems: Int,
        maxDepth: Int,
        depth: Int
    ) {
        if (depth > maxDepth || currentCount() >= maxItems) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            while (cursor.moveToNext() && currentCount() < maxItems) {
                val docId = if (idCol >= 0) cursor.getString(idCol) else continue
                val name = if (nameCol >= 0) cursor.getString(nameCol) ?: "unknown" else "unknown"
                val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""
                val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                val mod = if (modCol >= 0 && !cursor.isNull(modCol)) cursor.getLong(modCol) else System.currentTimeMillis()

                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    collectSafTreeRecursive(
                        treeUri = treeUri,
                        parentDocId = docId,
                        pathPrefix = "$pathPrefix/$name",
                        addCandidate = addCandidate,
                        currentCount = currentCount,
                        maxItems = maxItems,
                        maxDepth = maxDepth,
                        depth = depth + 1
                    )
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    addCandidate(
                        ScanCandidate(
                            displayName = name,
                            pathLabel = "$pathPrefix/$name",
                            uriString = docUri.toString(),
                            isSafUri = true,
                            sizeBytes = size,
                            lastModified = mod,
                            originTag = "SAF Mounted Folder",
                            localFile = null
                        )
                    )
                }
            }
        }
    }

    suspend fun restoreToVault(
        item: RecoveredFileEntity,
        autoRepairClipped: Boolean = false
    ): File = withContext(Dispatchers.IO) {
        if (autoRepairClipped && item.canBinaryRepair) {
            return@withContext repairAndRestoreToVault(item).restoredFile
        }
        val categoryDir = File(restoredVaultRoot, item.category.lowercase()).apply { mkdirs() }
        val safeName = item.displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        var destFile = File(categoryDir, safeName)
        if (destFile.exists()) {
            val base = safeName.substringBeforeLast('.', safeName)
            val ext = safeName.substringAfterLast('.', "")
            val suffix = System.currentTimeMillis() % 10000
            destFile = File(categoryDir, if (ext.isNotEmpty()) "${base}_$suffix.$ext" else "${base}_$suffix")
        }

        val carvedPath = item.carvedCachePath
        when {
            carvedPath != null && File(carvedPath).exists() -> {
                File(carvedPath).copyTo(destFile, overwrite = true)
            }
            item.isSafUri -> {
                val uri = Uri.parse(item.sourceUri)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output -> input.copyTo(output) }
                } ?: error("Source URI is no longer readable")
            }
            else -> {
                val uri = Uri.parse(item.sourceUri)
                val srcFile = uri.path?.let { File(it) }
                if (srcFile != null && srcFile.exists()) {
                    srcFile.copyTo(destFile, overwrite = true)
                } else {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destFile).use { output -> input.copyTo(output) }
                    } ?: error("Source file is no longer accessible")
                }
            }
        }
        destFile
    }

    /**
     * Reads raw bytes of a corrupted/shifted/clipped media file, applies BinaryMediaRepairer
     * (Header Offset Sync + zero-sector trimming + JPEG/PNG/PDF trailer synthesis), writes
     * the repaired file to the Offline Vault, and re-scores its forensic integrity.
     */
    suspend fun repairAndRestoreToVault(item: RecoveredFileEntity): RepairedRestoreResult = withContext(Dispatchers.IO) {
        val rawBytes = readAllBytesForItem(item) ?: error("Unable to read source bytes for binary repair")
        val report = BinaryMediaRepairer.repairMediaBytes(rawBytes, item.displayName)

        val categoryDir = File(restoredVaultRoot, item.category.lowercase()).apply { mkdirs() }
        val baseSafe = item.displayName
            .substringBeforeLast('.', item.displayName)
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val ext = report.outputExtension.ifBlank { item.displayName.substringAfterLast('.', "bin") }
        val destFile = File(categoryDir, "${baseSafe}_repaired_${System.currentTimeMillis() % 10000}.$ext")
        destFile.writeBytes(report.repairedBytes)

        val repairedBytes = report.repairedBytes
        val header = repairedBytes.copyOfRange(0, minOf(repairedBytes.size, 8192))
        val tail = repairedBytes.copyOfRange((repairedBytes.size - 1024).coerceAtLeast(0), repairedBytes.size)
        val recheck = ForensicFileAnalyzer.analyze(
            originalFileName = destFile.name,
            originalPath = item.originalPath,
            originTag = item.recoveryOrigin,
            sizeBytes = repairedBytes.size.toLong(),
            lastModifiedMillis = item.effectiveDateMillis,
            headerBuffer = header,
            tailBuffer = tail,
            fullImageBytesForProbe = if (repairedBytes.size <= 3_500_000) repairedBytes else null,
            isCarvedStream = item.isCarvedStream,
            autoRepairExtensions = true
        )

        val patchNote = if (report.actionsApplied.isNotEmpty()) {
            "Binary Repaired (${report.actionsApplied.joinToString("; ")}) · ${recheck.forensicSummary}"
        } else {
            recheck.forensicSummary
        }

        RepairedRestoreResult(
            restoredFile = destFile,
            report = report,
            updatedScore = maxOf(item.integrityScore, recheck.integrityScore),
            updatedTier = recheck.integrityTier.name,
            updatedSummary = patchNote
        )
    }

    private fun readAllBytesForItem(item: RecoveredFileEntity): ByteArray? {
        return try {
            when {
                item.restoredFilePath != null && File(item.restoredFilePath).exists() ->
                    File(item.restoredFilePath).readBytes()
                item.carvedCachePath != null && File(item.carvedCachePath).exists() ->
                    File(item.carvedCachePath).readBytes()
                else -> {
                    val uri = Uri.parse(item.sourceUri)
                    val file = if (!item.isSafUri) uri.path?.let { File(it) } else null
                    if (file != null && file.exists()) file.readBytes()
                    else context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun exportToSafFolder(
        items: List<RecoveredFileEntity>,
        destinationTreeUri: Uri
    ): Int = withContext(Dispatchers.IO) {
        val parentDocId = DocumentsContract.getTreeDocumentId(destinationTreeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(destinationTreeUri, parentDocId)
        var exported = 0

        for (item in items) {
            try {
                val createdUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocUri,
                    item.mimeType.ifBlank { "application/octet-stream" },
                    item.displayName
                ) ?: continue

                val sourceBytes: ByteArray? = when {
                    item.restoredFilePath != null && File(item.restoredFilePath).exists() ->
                        File(item.restoredFilePath).readBytes()
                    item.carvedCachePath != null && File(item.carvedCachePath).exists() ->
                        File(item.carvedCachePath).readBytes()
                    else -> {
                        val uri = Uri.parse(item.sourceUri)
                        val file = if (!item.isSafUri) uri.path?.let { File(it) } else null
                        if (file != null && file.exists()) file.readBytes()
                        else context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }
                }

                if (sourceBytes != null) {
                    context.contentResolver.openOutputStream(createdUri)?.use { out ->
                        out.write(sourceBytes)
                    }
                    exported++
                }
            } catch (_: Exception) {
                // Continue exporting remaining items
            }
        }
        exported
    }

    suspend fun protectMediaUris(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        var count = 0
        for (uri in uris) {
            try {
                val name = resolveDisplayName(uri) ?: "shielded_${System.currentTimeMillis()}_$count.bin"
                val dest = File(recycleShieldDir, name)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
                count++
            } catch (_: Exception) {
                // Skip unreadable URI
            }
        }
        shadowRecycleBin.snapshotRecentFilesNow()
        count
    }

    fun resolveTreeDisplayName(treeUri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val cleaned = docId.substringAfter(':', docId)
            if (cleaned.isBlank()) "External Storage" else cleaned
        } catch (_: Exception) {
            treeUri.lastPathSegment ?: "Mounted Folder"
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Seeds realistic multi-year historical artifacts (spanning days, months, 1-2 years, and 3-4+ years)
     * with real embedded EXIF timestamps, PDF /CreationDate headers, extensionless LOST.DIR orphans,
     * and a multi-stream .thumbdata4 blob for immediate Deepest Scan verification.
     */
    suspend fun seedRecoveryLabSamples(): Int = withContext(Dispatchers.IO) {
        var created = 0
        val now = System.currentTimeMillis()
        val dayMs = 86_400_000L

        // 1. Multi-year (2022) photo with real injected JPEG APP1 EXIF DateTimeOriginal & stripped extension
        val alpine2022 = injectExifDateIntoJpeg(
            jpegBytes = createArtisticBitmapBytes(
                width = 720,
                height = 480,
                topColor = Color.rgb(16, 42, 67),
                bottomColor = Color.rgb(240, 128, 72),
                accentColor = Color.rgb(255, 214, 102),
                title = "ALPINE TRIP · JUL 2022",
                format = Bitmap.CompressFormat.JPEG
            ),
            exifDateString = "2022:07:14 18:32:10"
        )
        File(labSandboxDir, ".trashed-IMG_20220714_alpine_sunset.tmp").apply {
            writeBytes(alpine2022)
            setLastModified(now - 1_520L * dayMs)
        }
        created++

        // 2. Extensionless LOST.DIR orphan from 2023 (no extension at all — recovered via FF D8 FF!)
        val lostDir = File(labSandboxDir, "LOST.DIR").apply { mkdirs() }
        val orphan2023 = injectExifDateIntoJpeg(
            jpegBytes = createArtisticBitmapBytes(
                width = 640,
                height = 480,
                topColor = Color.rgb(18, 52, 62),
                bottomColor = Color.rgb(42, 168, 146),
                accentColor = Color.rgb(255, 224, 118),
                title = "LOST.DIR ORPHAN · 2023",
                format = Bitmap.CompressFormat.JPEG
            ),
            exifDateString = "2023:11:03 09:15:44"
        )
        File(lostDir, "1699002944").apply {
            writeBytes(orphan2023)
            setLastModified(now - 1_130L * dayMs)
        }
        created++

        // 3. 1–2 Years Old PDF document with embedded /CreationDate (D:20250415143000) and stripped .chk ext
        val pdf2025 = buildRealMinimalPdf(
            text = "Recovo Historical Archive — Tax & Contract Summary (April 2025)",
            creationDate = "D:20250415143000"
        )
        File(labSandboxDir, "Annual_Tax_Summary_2025.chk").apply {
            writeBytes(pdf2025)
            setLastModified(now - 600L * dayMs)
        }
        created++

        // 4. Multi-stream .thumbdata4--1967290299.bin blob embedding TWO historical JPEGs (2021 + 2024)
        val carved2021 = injectExifDateIntoJpeg(
            jpegBytes = createArtisticBitmapBytes(
                width = 600,
                height = 420,
                topColor = Color.rgb(22, 18, 48),
                bottomColor = Color.rgb(114, 62, 182),
                accentColor = Color.rgb(0, 229, 160),
                title = "THUMBDATA · AUG 2021",
                format = Bitmap.CompressFormat.JPEG
            ),
            exifDateString = "2021:08:22 14:11:05"
        )
        val carved2024 = injectExifDateIntoJpeg(
            jpegBytes = createArtisticBitmapBytes(
                width = 600,
                height = 420,
                topColor = Color.rgb(14, 38, 34),
                bottomColor = Color.rgb(28, 124, 118),
                accentColor = Color.rgb(255, 176, 32),
                title = "THUMBDATA · OCT 2024",
                format = Bitmap.CompressFormat.JPEG
            ),
            exifDateString = "2024:10:08 19:45:22"
        )
        val containerStream = ByteArrayOutputStream().apply {
            write(ByteArray(384) { idx -> ((idx * 37 + 11) and 0x7F).toByte() })
            write(carved2021)
            write(ByteArray(512) { idx -> ((idx * 19 + 5) and 0x7F).toByte() })
            write(carved2024)
            write(ByteArray(256) { 0x00 })
        }
        File(labSandboxDir, ".thumbdata4--1967290299.bin").writeBytes(containerStream.toByteArray())
        created++

        // 5. Months-ago PNG design mockup (5 months ago)
        val studioPng = createArtisticBitmapBytes(
            width = 640,
            height = 640,
            topColor = Color.rgb(10, 28, 36),
            bottomColor = Color.rgb(0, 168, 120),
            accentColor = Color.rgb(0, 212, 255),
            title = "STUDIO MOCKUP · 5MO AGO",
            format = Bitmap.CompressFormat.PNG
        )
        File(labSandboxDir, ".pending-studio_mockup.png.bak").apply {
            writeBytes(studioPng)
            setLastModified(now - 155L * dayMs)
        }
        created++

        // 6. Months-ago WAV audio recording (3 months ago)
        val wavBytes = buildRealWavBytes(durationSec = 1.2f, sampleRate = 8000)
        File(labSandboxDir, ".trashed-voice_memo_sep.wav").apply {
            writeBytes(wavBytes)
            setLastModified(now - 95L * dayMs)
        }
        created++

        // 7. Recent (12 days ago) partially overwritten JPEG sector test
        val corruptedJpeg = alpine2022.copyOf()
        val zeroStart = (corruptedJpeg.size * 0.58).toInt()
        for (i in zeroStart until corruptedJpeg.size) {
            corruptedJpeg[i] = 0x00
        }
        File(labSandboxDir, "IMG_overwritten_sector.jpg.bak").apply {
            writeBytes(corruptedJpeg)
            setLastModified(now - 12L * dayMs)
        }
        created++

        // 8. Recent (2 days ago) plain UTF-8 backup note
        val noteContent = """
            # Trip Itinerary & Backup Checklist
            - Flight confirmation: RCV-8492
            - Offline backup verified locally
            - Camera RAW photos stored in DCIM/Vacation
            - Important receipts scanned to Documents/Receipts
        """.trimIndent().encodeToByteArray()
        File(labSandboxDir, ".trashed-itinerary_backup.txt").apply {
            writeBytes(noteContent)
            setLastModified(now - 2L * dayMs)
        }
        created++

        // 9. WhatsApp Media Archive photo (2023) with EXIF Camera Model tag
        val waDir = File(labSandboxDir, "WhatsApp/Media").apply { mkdirs() }
        val waPhoto2023 = injectExifDateIntoJpeg(
            jpegBytes = createArtisticBitmapBytes(
                width = 640,
                height = 480,
                topColor = Color.rgb(12, 46, 38),
                bottomColor = Color.rgb(34, 158, 114),
                accentColor = Color.rgb(164, 245, 206),
                title = "WHATSAPP MEDIA · MAY 2023",
                format = Bitmap.CompressFormat.JPEG
            ),
            exifDateString = "2023:05:18 11:24:09",
            cameraTag = "Pixel 8 Pro"
        )
        File(waDir, "IMG-20230518-WA0042.jpg").apply {
            writeBytes(waPhoto2023)
            setLastModified(now - 930L * dayMs)
        }
        created++

        // 10. Shifted-Header + Clipped-EOF Corrupted JPEG (96 bytes garbage prefix + stripped FF D9)
        // Demonstrates Header Offset Sync & One-Tap Binary Media Repair!
        val shiftedRaw = ByteArrayOutputStream().apply {
            write(ByteArray(96) { idx -> ((idx * 13 + 7) and 0x7E).toByte() })
            // Strip trailing 2-byte FF D9 EOI marker so repair synthesizes it back
            val trimmed = if (alpine2022.size > 4) alpine2022.copyOfRange(0, alpine2022.size - 2) else alpine2022
            write(trimmed)
        }.toByteArray()
        File(labSandboxDir, "DCIM_shifted_header_2022.chk").apply {
            writeBytes(shiftedRaw)
            setLastModified(now - 1_480L * dayMs)
        }
        created++

        // 11. Video Cache (.vcache) blob with embedded ISO BMFF MP4 (ftyp + moov/mvhd + mdat)
        // Demonstrates 9-Format MP4 Atom Carver + MP4 mvhd Historical Date Extraction!
        val mp4Blob = ByteArrayOutputStream().apply {
            write(ByteArray(128) { idx -> ((idx * 23 + 3) and 0x7F).toByte() })
            write(buildRealMinimalMp4Container())
            write(ByteArray(192) { 0x00 })
        }.toByteArray()
        File(labSandboxDir, "exo_video_cache_2024.vcache").apply {
            writeBytes(mp4Blob)
            setLastModified(now - 740L * dayMs)
        }
        created++

        created
    }

    private fun buildRealMinimalMp4Container(): ByteArray {
        fun be32(v: Int): ByteArray = byteArrayOf(
            ((v shr 24) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(),
            ((v shr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )
        // ftyp box (24 bytes): isom / mp42
        val ftyp = be32(24) + "ftypisom".encodeToByteArray() + be32(512) + "isommp42".encodeToByteArray()

        // mvhd box (108 bytes) with 2024-06-15 creation timestamp in Mac 1904 epoch
        val unix2024Sec = 1_718_452_800L // 2024-06-15 12:00:00 UTC
        val macSec = (unix2024Sec + 2_082_844_800L).toInt()
        val mvhdPayload = ByteArray(100)
        val ts = be32(macSec)
        System.arraycopy(ts, 0, mvhdPayload, 4, 4) // creation_time
        System.arraycopy(ts, 0, mvhdPayload, 8, 4) // modification_time
        System.arraycopy(be32(1000), 0, mvhdPayload, 12, 4) // timescale
        System.arraycopy(be32(12000), 0, mvhdPayload, 16, 4) // duration (12s)
        val mvhd = be32(108) + "mvhd".encodeToByteArray() + mvhdPayload
        val moov = be32(8 + mvhd.size) + "moov".encodeToByteArray() + mvhd

        // mdat box (4096 bytes of structured non-zero media payload)
        val mdatPayload = ByteArray(4088) { idx -> (((idx * 73 + 19) xor (idx shr 2)) and 0xFF).toByte() }
        val mdat = be32(8 + mdatPayload.size) + "mdat".encodeToByteArray() + mdatPayload

        return ftyp + moov + mdat
    }

    /**
     * Inserts a minimal valid JPEG APP1 (FF E1) EXIF ASCII block immediately after SOI (FF D8)
     * so ForensicMetadataExtractor recovers authentic EXIF timestamps from test artifacts.
     */
    private fun injectExifDateIntoJpeg(
        jpegBytes: ByteArray,
        exifDateString: String,
        cameraTag: String = "Recovo Lab"
    ): ByteArray {
        if (jpegBytes.size < 4 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return jpegBytes
        }
        val payload = ("Exif\u0000\u0000$cameraTag\u0000$exifDateString\u0000").encodeToByteArray()
        val segLen = payload.size + 2
        val out = ByteArrayOutputStream(jpegBytes.size + segLen + 2)
        out.write(0xFF)
        out.write(0xD8)
        out.write(0xFF)
        out.write(0xE1)
        out.write((segLen shr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(payload)
        out.write(jpegBytes, 2, jpegBytes.size - 2)
        return out.toByteArray()
    }

    private fun createArtisticBitmapBytes(
        width: Int,
        height: Int,
        topColor: Int,
        bottomColor: Int,
        accentColor: Int,
        title: String,
        format: Bitmap.CompressFormat
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                topColor, bottomColor, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            alpha = 210
        }
        canvas.drawCircle(width * 0.72f, height * 0.32f, minOf(width, height) * 0.14f, circlePaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = 70
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawCircle(width * 0.72f, height * 0.32f, minOf(width, height) * 0.22f, ringPaint)

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(135, 7, 11, 14)
        }
        canvas.drawRoundRect(
            RectF(width * 0.06f, height * 0.68f, width * 0.94f, height * 0.90f),
            24f, 24f, cardPaint
        )

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height * 0.052f
            isFakeBoldText = true
        }
        canvas.drawText(title, width * 0.10f, height * 0.81f, textPaint)

        val baos = ByteArrayOutputStream()
        bitmap.compress(format, 88, baos)
        bitmap.recycle()
        return baos.toByteArray()
    }

    private fun buildRealMinimalPdf(text: String, creationDate: String): ByteArray {
        val safeText = text.replace("(", "[").replace(")", "]")
        val contentStream = "BT /F1 14 Tf 50 740 Td ($safeText) Tj ET"
        val pdf = """
            %PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R] /Count 1 >>
            endobj
            3 0 obj
            << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>
            endobj
            4 0 obj
            << /Length ${contentStream.length} >>
            stream
            $contentStream
            endstream
            endobj
            5 0 obj
            << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>
            endobj
            6 0 obj
            << /CreationDate ($creationDate) /Producer (Recovo Lab) >>
            endobj
            xref
            0 7
            0000000000 65535 f 
            trailer
            << /Size 7 /Root 1 0 R /Info 6 0 R >>
            startxref
            0
            %%EOF
        """.trimIndent()
        return pdf.encodeToByteArray()
    }

    private fun buildRealWavBytes(durationSec: Float, sampleRate: Int): ByteArray {
        val numSamples = (durationSec * sampleRate).toInt()
        val dataSize = numSamples * 2
        val totalSize = 36 + dataSize
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }

        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }

        out.write("RIFF".encodeToByteArray())
        writeIntLE(totalSize)
        out.write("WAVE".encodeToByteArray())
        out.write("fmt ".encodeToByteArray())
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(1)
        writeIntLE(sampleRate)
        writeIntLE(sampleRate * 2)
        writeShortLE(2)
        writeShortLE(16)
        out.write("data".encodeToByteArray())
        writeIntLE(dataSize)

        for (i in 0 until numSamples) {
            val t = i.toDouble() / sampleRate
            val sample = (sin(2.0 * PI * 440.0 * t) * 0.45 * Short.MAX_VALUE).toInt()
            writeShortLE(sample)
        }
        return out.toByteArray()
    }
}
