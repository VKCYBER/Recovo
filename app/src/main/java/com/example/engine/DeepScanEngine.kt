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
    val mode: ScanMode = ScanMode.ULTRA,
    val progressFraction: Float = 0f,
    val currentStage: String = "Ready",
    val currentPath: String = "",
    val filesInspected: Int = 0,
    val bytesScanned: Long = 0L,
    val recoverableFound: Int = 0,
    val carvedStreamsFound: Int = 0,
    val systemTrashFound: Int = 0,
    // 64 sector telemetry states: 0=idle, 1=scanning, 2=intact, 3=carved/repairable, 4=fragmented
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

    suspend fun runScan(
        mode: ScanMode,
        mountedFolders: List<MountedFolderEntity>,
        settings: RecovoSettings,
        sessionId: Long,
        onProgress: (LiveScanProgress) -> Unit
    ): DeepScanSummary = withContext(Dispatchers.IO) {
        val sectors = MutableList(64) { 0 }
        val candidates = mutableListOf<ScanCandidate>()
        val folderCounts = mutableMapOf<String, Int>()
        var targetsScanned = 1 // Local partitions always scanned
        var systemTrashFound = 0

        onProgress(
            LiveScanProgress(
                isScanning = true,
                mode = mode,
                progressFraction = 0.04f,
                currentStage = "Enumerating trash, shadow bin, caches & mounted folders…",
                currentPath = "/storage/local_partitions",
                sectorStates = sectors.toList()
            )
        )

        // TRICK C: Android 11+ Native MediaStore System Trash Query
        if (MediaStoreTrashScanner.isSupported()) {
            val trashedItems = MediaStoreTrashScanner.queryTrashedMedia(context)
            for (trash in trashedItems) {
                candidates.add(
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
            candidates.add(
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

        // TRICK A (External): When Android 11+ All Files Access is granted, scan external storage
        // hidden directories (/.thumbnails, /.Trash, cache folders, .thumbdata4--* blobs)
        if (hasAllFilesAccess()) {
            onProgress(
                LiveScanProgress(
                    isScanning = true,
                    mode = mode,
                    progressFraction = 0.08f,
                    currentStage = "Scanning external .thumbnails, .thumbdata & hidden caches…",
                    currentPath = Environment.getExternalStorageDirectory().absolutePath,
                    systemTrashFound = systemTrashFound,
                    sectorStates = sectors.toList()
                )
            )
            collectExternalHiddenAndCaches(mode, candidates)
            targetsScanned++
        }

        // Local on-device app partitions (RecoveryLab, RecycleShield, residual cache)
        collectLocalDirectory(labSandboxDir, "Local Recovery Lab", candidates)
        collectLocalDirectory(recycleShieldDir, "Recycle Shield", candidates)
        collectResidualCache(candidates)

        // User-mounted Android Storage Access Framework folders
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
                    candidates = candidates,
                    depth = 0
                )
                targetsScanned++
            } catch (_: SecurityException) {
                // Permission revoked externally; skip safely
            } catch (_: Exception) {
                // Skip unreadable tree safely
            }
            folderCounts[folder.treeUri] = candidates.size - beforeCount
        }

        val results = mutableListOf<RecoveredFileEntity>()
        val seenHashes = mutableSetOf<String>()
        var filesInspected = 0
        var bytesScanned = 0L
        var carvedCount = 0

        val totalWork = maxOf(candidates.size, 1)

        // Clear stale carved files before a fresh Ultra Scan
        if (mode == ScanMode.ULTRA && settings.carveEmbeddedStreams) {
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
                        ScanMode.DEEP -> "Pass 2 · Analyzing hidden caches & binary magic headers"
                        ScanMode.ULTRA -> "Pass 3 · Chunked .thumbdata carving & full integrity scan"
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

            val isContainerForCarving = candidate.displayName.endsWith(".bin", ignoreCase = true) ||
                candidate.displayName.contains("thumbdata", ignoreCase = true) ||
                candidate.displayName.endsWith(".cache", ignoreCase = true)

            // TRICK A (ULTRA SCAN): OOM-safe 64 KB chunked streaming carver for .thumbdata / .bin / .cache
            if (mode == ScanMode.ULTRA && settings.carveEmbeddedStreams && isContainerForCarving) {
                val carvedArtifacts = carveCandidateStreaming(candidate) { !coroutineContext.isActive }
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
                            results.add(entity)
                            carvedCount++
                        }
                    }
                    sectors[sectorIdx] = 3
                    delay(35)
                    continue
                }
            }

            // Skip raw uncarved binary containers in Quick Scan
            if (mode == ScanMode.QUICK && isContainerForCarving) {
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
                candidate.displayName.endsWith(".tmp", ignoreCase = true) ||
                candidate.displayName.endsWith(".bak", ignoreCase = true) ||
                candidate.displayName.endsWith(".chk", ignoreCase = true)

            val probeBytes = if (mode == ScanMode.QUICK) null else readPayload.fullImageProbe
            val analysis = ForensicFileAnalyzer.analyze(
                originalFileName = candidate.displayName,
                sizeBytes = maxOf(candidate.sizeBytes, readPayload.bytesRead),
                headerBuffer = readPayload.header,
                tailBuffer = readPayload.tail,
                fullImageBytesForProbe = probeBytes,
                isCarvedStream = false,
                autoRepairExtensions = settings.autoRepairExtensions && mode != ScanMode.QUICK && !candidate.isSystemTrash
            )

            val isDuplicate = settings.flagDuplicates && !seenHashes.add(analysis.sha256Hash)

            val originLabel = when {
                candidate.isSystemTrash -> "System Trash"
                candidate.originTag.startsWith("Shadow") -> candidate.originTag
                candidate.displayName.startsWith(".trashed-") -> "Hidden Trash"
                candidate.displayName.startsWith(".pending-") -> "Pending Cache"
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
                recoveryOrigin = originLabel,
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
                        ScanMode.QUICK -> 45L
                        ScanMode.DEEP -> 70L
                        ScanMode.ULTRA -> 95L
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
                currentPath = "${results.size} recoverable items indexed",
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
     * Trick A External Walk: Scans /storage/emulated/0 for hidden directories (/.thumbnails,
     * /.Trash, cache leftovers, .thumbdata4--* blobs) while skipping restricted Android/data.
     */
    private fun collectExternalHiddenAndCaches(mode: ScanMode, out: MutableList<ScanCandidate>) {
        val rootDir = Environment.getExternalStorageDirectory()
        if (!rootDir.exists() || !rootDir.canRead()) return

        val targetExts = setOf("jpg", "jpeg", "png", "webp", "mp4", "pdf", "mp3", "wav", "tmp", "bak", "chk", "bin", "cache")
        var added = 0
        val maxExternalItems = if (mode == ScanMode.ULTRA) 350 else 200

        try {
            rootDir.walkTopDown()
                .maxDepth(5)
                .onEnter { dir ->
                    val name = dir.name
                    // Skip restricted Android/data and Android/obb on Android 11+
                    !(name.equals("Android", ignoreCase = true) && dir.parentFile == rootDir)
                }
                .forEach { file ->
                    if (added >= maxExternalItems) return@forEach
                    if (!file.isFile || !file.canRead()) return@forEach

                    val path = file.absolutePath
                    val nameLower = file.name.lowercase()
                    val ext = file.extension.lowercase()

                    val isThumbdataBlob = nameLower.contains("thumbdata")
                    val isHiddenOrCache = path.contains("/.") ||
                        path.contains("cache", ignoreCase = true) ||
                        path.contains("thumbnails", ignoreCase = true) ||
                        path.contains("trash", ignoreCase = true) ||
                        nameLower.endsWith(".tmp") ||
                        nameLower.endsWith(".bak")

                    if (isThumbdataBlob && file.length() > 4_096L) {
                        out.add(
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
                    } else if (isHiddenOrCache && (ext in targetExts || nameLower.startsWith(".trashed-")) && file.length() > 3_000L) {
                        out.add(
                            ScanCandidate(
                                displayName = file.name,
                                pathLabel = path.removePrefix(rootDir.absolutePath),
                                uriString = Uri.fromFile(file).toString(),
                                isSafUri = false,
                                sizeBytes = file.length(),
                                lastModified = file.lastModified(),
                                originTag = if (path.contains("thumbnails", ignoreCase = true)) {
                                    "Thumbnail Cache"
                                } else {
                                    "Hidden Cache"
                                },
                                localFile = file
                            )
                        )
                        added++
                    }
                }
        } catch (_: Exception) {
            // Gracefully handle any unreadable OS directory
        }
    }

    private fun carveCandidateStreaming(
        candidate: ScanCandidate,
        isCancelled: () -> Boolean
    ): List<CarvedArtifact> {
        return try {
            val localFile = candidate.localFile
            if (localFile != null && localFile.exists() && localFile.canRead()) {
                ChunkedBinaryCarver.carveFromFile(
                    blobFile = localFile,
                    outputDir = carvedCacheDir,
                    isCancelled = isCancelled
                )
            } else {
                val uri = Uri.parse(candidate.uriString)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ChunkedBinaryCarver.carveFromStream(
                        inputStream = stream,
                        outputDir = carvedCacheDir,
                        prefix = candidate.displayName.substringBeforeLast('.').take(16),
                        isCancelled = isCancelled
                    )
                } ?: emptyList()
            }
        } catch (_: Exception) {
            emptyList()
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

        val headerSlice = bytes.copyOfRange(0, minOf(bytes.size, 2048))
        val tailStart = (bytes.size - 512).coerceAtLeast(0)
        val tailSlice = bytes.copyOfRange(tailStart, bytes.size)

        val analysis = ForensicFileAnalyzer.analyze(
            originalFileName = file.name,
            sizeBytes = artifact.sizeBytes,
            headerBuffer = headerSlice,
            tailBuffer = tailSlice,
            fullImageBytesForProbe = if (file.length() <= 3_500_000L) bytes else null,
            isCarvedStream = true,
            autoRepairExtensions = settings.autoRepairExtensions
        )

        val isDuplicate = settings.flagDuplicates && !seenHashes.add(analysis.sha256Hash)

        return RecoveredFileEntity(
            sessionId = sessionId,
            displayName = analysis.suggestedFileName,
            originalPath = "${sourceCandidate.pathLabel} @ offset 0x${String.format("%X", artifact.byteOffset)}",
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
            recoveryOrigin = "Chunked Stream Carve",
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
            val h = ByteArray(2048)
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
                val readFullLimit = if (mode == ScanMode.ULTRA) 2_500_000L else 1_200_000L
                if (fileLen <= readFullLimit) {
                    val all = localFile.readBytes()
                    val header = all.copyOfRange(0, minOf(all.size, 4096))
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
                        val header = ByteArray(4096)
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
                    val maxRead = if (mode == ScanMode.ULTRA) 2_000_000 else 512_000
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
                    val header = all.copyOfRange(0, minOf(all.size, 4096))
                    val tailStart = (all.size - 1024).coerceAtLeast(0)
                    val tail = all.copyOfRange(tailStart, all.size)
                    ReadPayload(
                        header = header,
                        tail = tail,
                        fullImageProbe = if (all.size <= 2_000_000) all else null,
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
        out: MutableList<ScanCandidate>,
        depth: Int = 0
    ) {
        if (depth > 5 || !dir.exists() || !dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (file in children) {
            if (file.isDirectory) {
                if (file.name == "Recovo_Restored" || file.name == "recovo_carved") continue
                collectLocalDirectory(file, originTag, out, depth + 1)
            } else if (file.isFile) {
                out.add(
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

    private fun collectResidualCache(out: MutableList<ScanCandidate>) {
        val extCache = context.externalCacheDir ?: return
        if (!extCache.exists()) return
        collectLocalDirectory(extCache, "Residual Cache", out, depth = 0)
    }

    private fun collectSafTreeRecursive(
        treeUri: Uri,
        parentDocId: String,
        pathPrefix: String,
        candidates: MutableList<ScanCandidate>,
        depth: Int
    ) {
        if (depth > 4 || candidates.size > 450) return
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

            while (cursor.moveToNext() && candidates.size < 450) {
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
                        candidates = candidates,
                        depth = depth + 1
                    )
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    candidates.add(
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

    suspend fun restoreToVault(item: RecoveredFileEntity): File = withContext(Dispatchers.IO) {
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

    suspend fun seedRecoveryLabSamples(): Int = withContext(Dispatchers.IO) {
        var created = 0

        val sunsetJpeg = createArtisticBitmapBytes(
            width = 720,
            height = 480,
            topColor = Color.rgb(16, 42, 67),
            bottomColor = Color.rgb(240, 128, 72),
            accentColor = Color.rgb(255, 214, 102),
            title = "ALPINE GOLDEN HOUR",
            format = Bitmap.CompressFormat.JPEG
        )
        File(labSandboxDir, ".trashed-17340291_sunset_ridge.tmp").writeBytes(sunsetJpeg)
        created++

        val studioPng = createArtisticBitmapBytes(
            width = 640,
            height = 640,
            topColor = Color.rgb(10, 28, 36),
            bottomColor = Color.rgb(0, 168, 120),
            accentColor = Color.rgb(0, 212, 255),
            title = "PRODUCT ARCHIVE v3",
            format = Bitmap.CompressFormat.PNG
        )
        File(labSandboxDir, ".pending-studio_mockup.png.bak").writeBytes(studioPng)
        created++

        // .thumbdata4--1967290299 realistic gallery thumbnail cache blob with TWO embedded JPEGs
        val carvedJpeg1 = createArtisticBitmapBytes(
            width = 600,
            height = 420,
            topColor = Color.rgb(22, 18, 48),
            bottomColor = Color.rgb(114, 62, 182),
            accentColor = Color.rgb(0, 229, 160),
            title = "THUMBDATA CARVE #1",
            format = Bitmap.CompressFormat.JPEG
        )
        val carvedJpeg2 = createArtisticBitmapBytes(
            width = 600,
            height = 420,
            topColor = Color.rgb(14, 38, 34),
            bottomColor = Color.rgb(28, 124, 118),
            accentColor = Color.rgb(255, 176, 32),
            title = "THUMBDATA CARVE #2",
            format = Bitmap.CompressFormat.JPEG
        )
        val containerStream = ByteArrayOutputStream().apply {
            write(ByteArray(384) { idx -> ((idx * 37 + 11) and 0x7F).toByte() })
            write(carvedJpeg1)
            write(ByteArray(512) { idx -> ((idx * 19 + 5) and 0x7F).toByte() })
            write(carvedJpeg2)
            write(ByteArray(256) { 0x00 })
        }
        File(labSandboxDir, ".thumbdata4--1967290299.bin").writeBytes(containerStream.toByteArray())
        created++

        val pdfBytes = buildRealMinimalPdf("Recovo Offline Forensic Recovery — Quarter 4 Project Notes")
        File(labSandboxDir, "Q4_Architecture_Notes.chk").writeBytes(pdfBytes)
        created++

        val wavBytes = buildRealWavBytes(durationSec = 1.2f, sampleRate = 8000)
        File(labSandboxDir, ".trashed-voice_memo_04.wav").writeBytes(wavBytes)
        created++

        val corruptedJpeg = sunsetJpeg.copyOf()
        val zeroStart = (corruptedJpeg.size * 0.58).toInt()
        for (i in zeroStart until corruptedJpeg.size) {
            corruptedJpeg[i] = 0x00
        }
        File(labSandboxDir, "IMG_2026_overwritten_sector.jpg.bak").writeBytes(corruptedJpeg)
        created++

        val noteContent = """
            # Trip Itinerary & Backup Checklist
            - Flight confirmation: RCV-8492
            - Offline backup verified locally
            - Camera RAW photos stored in DCIM/Vacation_2026
            - Important receipts scanned to Documents/Receipts
        """.trimIndent().encodeToByteArray()
        File(labSandboxDir, ".trashed-itinerary_backup.txt").writeBytes(noteContent)
        created++

        created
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
            color = Color.argb(120, 7, 11, 14)
        }
        canvas.drawRoundRect(
            RectF(width * 0.07f, height * 0.68f, width * 0.93f, height * 0.90f),
            24f, 24f, cardPaint
        )

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height * 0.055f
            isFakeBoldText = true
        }
        canvas.drawText(title, width * 0.11f, height * 0.81f, textPaint)

        val baos = ByteArrayOutputStream()
        bitmap.compress(format, 88, baos)
        bitmap.recycle()
        return baos.toByteArray()
    }

    private fun buildRealMinimalPdf(text: String): ByteArray {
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
            xref
            0 6
            0000000000 65535 f 
            trailer
            << /Size 6 /Root 1 0 R >>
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
