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
    val localFile: File? = null
)

data class DeepScanSummary(
    val files: List<RecoveredFileEntity>,
    val targetsScanned: Int,
    val filesInspected: Int,
    val bytesScanned: Long,
    val carvedStreamsFound: Int,
    val folderCounts: Map<String, Int>
)

class DeepScanEngine(private val context: Context) {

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

        onProgress(
            LiveScanProgress(
                isScanning = true,
                mode = mode,
                progressFraction = 0.04f,
                currentStage = "Enumerating storage partitions & SAF trees…",
                currentPath = "/local/recovo_partitions",
                sectorStates = sectors.toList()
            )
        )

        // 1. Collect local on-device app partitions (RecycleShield, RecoveryLab, residual cache)
        collectLocalDirectory(labSandboxDir, "Local Recovery Lab", candidates)
        collectLocalDirectory(recycleShieldDir, "Recycle Shield", candidates)
        collectResidualCache(candidates)

        // 2. Collect real user-mounted Android Storage Access Framework folders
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
                    progressFraction = 0.10f + (index.toFloat() / totalWork) * 0.85f,
                    currentStage = when (mode) {
                        ScanMode.QUICK -> "Pass 1 · Indexing metadata & hidden trash"
                        ScanMode.DEEP -> "Pass 2 · Analyzing binary magic signatures"
                        ScanMode.ULTRA -> "Pass 3 · Carving streams & running RecovoNet-Lite ML"
                    },
                    currentPath = candidate.pathLabel,
                    filesInspected = filesInspected,
                    bytesScanned = bytesScanned,
                    recoverableFound = results.size,
                    carvedStreamsFound = carvedCount,
                    sectorStates = sectors.toList()
                )
            )

            filesInspected++
            val readPayload = readCandidateBytes(candidate, mode)
            bytesScanned += readPayload.bytesRead

            // Skip empty 0-byte placeholders
            if (readPayload.header.isEmpty() && candidate.sizeBytes <= 0L) {
                sectors[sectorIdx] = 4
                continue
            }

            // Quick Scan only inspects hidden/trashed/temp/shield/lab or direct files via metadata
            val isHiddenOrTemp = candidate.displayName.startsWith(".") ||
                candidate.displayName.endsWith(".tmp", ignoreCase = true) ||
                candidate.displayName.endsWith(".bak", ignoreCase = true) ||
                candidate.displayName.endsWith(".chk", ignoreCase = true)

            val isContainerForCarving = candidate.displayName.endsWith(".bin", ignoreCase = true) ||
                candidate.displayName.contains("thumbdata", ignoreCase = true) ||
                candidate.displayName.endsWith(".cache", ignoreCase = true)

            // ULTRA SCAN: Perform real sliding-window binary carving on raw containers!
            if (mode == ScanMode.ULTRA && settings.carveEmbeddedStreams && isContainerForCarving && readPayload.fullBytesForCarve != null) {
                val carvedEntities = carveEmbeddedStreams(
                    sourceCandidate = candidate,
                    rawContainer = readPayload.fullBytesForCarve,
                    sessionId = sessionId,
                    settings = settings,
                    seenHashes = seenHashes
                )
                if (carvedEntities.isNotEmpty()) {
                    results.addAll(carvedEntities)
                    carvedCount += carvedEntities.size
                    sectors[sectorIdx] = 3
                    delay(45)
                    continue
                }
            }

            // Skip raw uncarved containers in Quick Scan
            if (mode == ScanMode.QUICK && isContainerForCarving) {
                sectors[sectorIdx] = 0
                continue
            }

            // Run local ML analysis (Deep & Ultra do full binary + bitmap structural probe;
            // Quick does lightweight header & metadata classification)
            val probeBytes = if (mode == ScanMode.QUICK) null else readPayload.fullImageProbe
            val ml = RecovoLocalMlEngine.analyze(
                originalFileName = candidate.displayName,
                sizeBytes = maxOf(candidate.sizeBytes, readPayload.bytesRead),
                headerBuffer = readPayload.header,
                tailBuffer = readPayload.tail,
                fullImageBytesForProbe = probeBytes,
                isCarvedStream = false,
                autoRepairExtensions = settings.autoRepairExtensions && mode != ScanMode.QUICK
            )

            val isDuplicate = settings.flagDuplicates && !seenHashes.add(ml.sha256Hash)

            val originLabel = when {
                candidate.displayName.startsWith(".trashed-") -> "Hidden Trash"
                candidate.displayName.startsWith(".pending-") -> "Pending Cache"
                ml.extensionRepaired -> "Extension Repaired"
                isHiddenOrTemp -> "Residual Temp"
                else -> candidate.originTag
            }

            val entity = RecoveredFileEntity(
                sessionId = sessionId,
                displayName = ml.suggestedFileName,
                originalPath = candidate.pathLabel,
                sourceUri = candidate.uriString,
                isSafUri = candidate.isSafUri,
                isCarvedStream = false,
                carvedCachePath = null,
                category = ml.detectedCategory.name,
                detectedFormat = ml.detectedFormat,
                mimeType = ml.mimeType,
                magicHex = ml.magicHex,
                sizeBytes = maxOf(candidate.sizeBytes, readPayload.bytesRead),
                lastModified = candidate.lastModified,
                recoveryOrigin = originLabel,
                aiConfidence = ml.aiConfidence,
                integrityTier = ml.integrityTier.name,
                aiDiagnosis = ml.aiDiagnosis,
                shannonEntropy = ml.shannonEntropy,
                headerScore = ml.headerScore,
                trailerValid = ml.trailerValid,
                nullByteRatio = ml.nullByteRatio,
                extensionRepaired = ml.extensionRepaired,
                sha256Hash = ml.sha256Hash,
                isDuplicate = isDuplicate,
                hexPreview = ml.hexPreview,
                widthPx = ml.widthPx,
                heightPx = ml.heightPx
            )
            results.add(entity)

            sectors[sectorIdx] = when (ml.integrityTier.name) {
                "INTACT" -> 2
                "REPAIRABLE" -> 3
                else -> 4
            }

            // Gentle pacing on small datasets so live forensic telemetry feels responsive & observable
            if (totalWork <= 25) {
                delay(when (mode) {
                    ScanMode.QUICK -> 55L
                    ScanMode.DEEP -> 85L
                    ScanMode.ULTRA -> 115L
                })
            }
        }

        // Fill remaining visual sectors smoothly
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
     * Real sliding-window binary file carver for Ultra Scan.
     * Scans raw container bytes for embedded JPEG (FF D8 FF ... FF D9),
     * PNG (89 50 4E 47 ... IEND), and PDF (%PDF- ... %%EOF) byte streams and extracts them!
     */
    private fun carveEmbeddedStreams(
        sourceCandidate: ScanCandidate,
        rawContainer: ByteArray,
        sessionId: Long,
        settings: RecovoSettings,
        seenHashes: MutableSet<String>
    ): List<RecoveredFileEntity> {
        val carvedList = mutableListOf<RecoveredFileEntity>()
        var streamIndex = 0

        // 1. Carve JPEG streams (FF D8 FF ... FF D9)
        var cursor = 0
        while (cursor < rawContainer.size - 16) {
            if (rawContainer[cursor] == 0xFF.toByte() &&
                rawContainer[cursor + 1] == 0xD8.toByte() &&
                rawContainer[cursor + 2] == 0xFF.toByte()
            ) {
                var endPos = -1
                var scan = cursor + 3
                while (scan < rawContainer.size - 1) {
                    if (rawContainer[scan] == 0xFF.toByte() && rawContainer[scan + 1] == 0xD9.toByte()) {
                        endPos = scan + 2
                        break
                    }
                    scan++
                }
                if (endPos > cursor + 256) {
                    val carvedBytes = rawContainer.copyOfRange(cursor, endPos)
                    streamIndex++
                    carveAndAnalyze(
                        carvedBytes = carvedBytes,
                        ext = "jpg",
                        streamIndex = streamIndex,
                        byteOffset = cursor,
                        sourceCandidate = sourceCandidate,
                        sessionId = sessionId,
                        settings = settings,
                        seenHashes = seenHashes
                    )?.let { carvedList.add(it) }
                    cursor = endPos
                    continue
                }
            }
            cursor++
        }

        // 2. Carve PNG streams (89 50 4E 47 0D 0A 1A 0A ... IEND AE 42 60 82)
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val pngTrailer = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        cursor = 0
        while (cursor < rawContainer.size - 32) {
            if (matchesAt(rawContainer, cursor, pngHeader)) {
                val trailerIdx = findBytesAt(rawContainer, cursor + 8, pngTrailer)
                if (trailerIdx > cursor + 64) {
                    val endPos = trailerIdx + pngTrailer.size
                    val carvedBytes = rawContainer.copyOfRange(cursor, endPos)
                    streamIndex++
                    carveAndAnalyze(
                        carvedBytes = carvedBytes,
                        ext = "png",
                        streamIndex = streamIndex,
                        byteOffset = cursor,
                        sourceCandidate = sourceCandidate,
                        sessionId = sessionId,
                        settings = settings,
                        seenHashes = seenHashes
                    )?.let { carvedList.add(it) }
                    cursor = endPos
                    continue
                }
            }
            cursor++
        }

        // 3. Carve PDF streams (%PDF- ... %%EOF)
        val pdfHeader = "%PDF-".encodeToByteArray()
        val pdfTrailer = "%%EOF".encodeToByteArray()
        cursor = 0
        while (cursor < rawContainer.size - 32) {
            if (matchesAt(rawContainer, cursor, pdfHeader)) {
                val trailerIdx = findBytesAt(rawContainer, cursor + 8, pdfTrailer)
                if (trailerIdx > cursor + 48) {
                    val endPos = trailerIdx + pdfTrailer.size
                    val carvedBytes = rawContainer.copyOfRange(cursor, endPos)
                    streamIndex++
                    carveAndAnalyze(
                        carvedBytes = carvedBytes,
                        ext = "pdf",
                        streamIndex = streamIndex,
                        byteOffset = cursor,
                        sourceCandidate = sourceCandidate,
                        sessionId = sessionId,
                        settings = settings,
                        seenHashes = seenHashes
                    )?.let { carvedList.add(it) }
                    cursor = endPos
                    continue
                }
            }
            cursor++
        }

        return carvedList
    }

    private fun carveAndAnalyze(
        carvedBytes: ByteArray,
        ext: String,
        streamIndex: Int,
        byteOffset: Int,
        sourceCandidate: ScanCandidate,
        sessionId: Long,
        settings: RecovoSettings,
        seenHashes: MutableSet<String>
    ): RecoveredFileEntity? {
        val outName = "Carved_${ext.uppercase()}_${String.format("%04X", byteOffset)}_$streamIndex.$ext"
        val outFile = File(carvedCacheDir, outName)
        FileOutputStream(outFile).use { it.write(carvedBytes) }

        val headerSlice = carvedBytes.copyOfRange(0, minOf(carvedBytes.size, 2048))
        val tailStart = (carvedBytes.size - 512).coerceAtLeast(0)
        val tailSlice = carvedBytes.copyOfRange(tailStart, carvedBytes.size)

        val ml = RecovoLocalMlEngine.analyze(
            originalFileName = outName,
            sizeBytes = carvedBytes.size.toLong(),
            headerBuffer = headerSlice,
            tailBuffer = tailSlice,
            fullImageBytesForProbe = if (carvedBytes.size <= 3_500_000) carvedBytes else null,
            isCarvedStream = true,
            autoRepairExtensions = settings.autoRepairExtensions
        )

        val isDuplicate = settings.flagDuplicates && !seenHashes.add(ml.sha256Hash)

        return RecoveredFileEntity(
            sessionId = sessionId,
            displayName = ml.suggestedFileName,
            originalPath = "${sourceCandidate.pathLabel} @ offset 0x${String.format("%X", byteOffset)}",
            sourceUri = Uri.fromFile(outFile).toString(),
            isSafUri = false,
            isCarvedStream = true,
            carvedCachePath = outFile.absolutePath,
            category = ml.detectedCategory.name,
            detectedFormat = ml.detectedFormat,
            mimeType = ml.mimeType,
            magicHex = ml.magicHex,
            sizeBytes = carvedBytes.size.toLong(),
            lastModified = sourceCandidate.lastModified,
            recoveryOrigin = "Ultra Stream Carve",
            aiConfidence = ml.aiConfidence,
            integrityTier = ml.integrityTier.name,
            aiDiagnosis = ml.aiDiagnosis,
            shannonEntropy = ml.shannonEntropy,
            headerScore = ml.headerScore,
            trailerValid = ml.trailerValid,
            nullByteRatio = ml.nullByteRatio,
            extensionRepaired = ml.extensionRepaired,
            sha256Hash = ml.sha256Hash,
            isDuplicate = isDuplicate,
            hexPreview = ml.hexPreview,
            widthPx = ml.widthPx,
            heightPx = ml.heightPx
        )
    }

    private fun matchesAt(haystack: ByteArray, offset: Int, needle: ByteArray): Boolean {
        if (offset + needle.size > haystack.size) return false
        for (i in needle.indices) {
            if (haystack[offset + i] != needle[i]) return false
        }
        return true
    }

    private fun findBytesAt(haystack: ByteArray, start: Int, needle: ByteArray): Int {
        val limit = haystack.size - needle.size
        var i = start
        while (i <= limit) {
            if (matchesAt(haystack, i, needle)) return i
            i++
        }
        return -1
    }

    private data class ReadPayload(
        val header: ByteArray,
        val tail: ByteArray,
        val fullImageProbe: ByteArray?,
        val fullBytesForCarve: ByteArray?,
        val bytesRead: Long
    )

    private fun readCandidateBytes(candidate: ScanCandidate, mode: ScanMode): ReadPayload {
        return try {
            val localFile = candidate.localFile
            if (localFile != null && localFile.exists() && localFile.canRead()) {
                val fileLen = localFile.length()
                if (fileLen <= 0L) {
                    return ReadPayload(ByteArray(0), ByteArray(0), null, null, 0L)
                }
                val readFullLimit = if (mode == ScanMode.ULTRA) 4_000_000L else 1_500_000L
                if (fileLen <= readFullLimit) {
                    val all = localFile.readBytes()
                    val header = all.copyOfRange(0, minOf(all.size, 4096))
                    val tailStart = (all.size - 1024).coerceAtLeast(0)
                    val tail = all.copyOfRange(tailStart, all.size)
                    ReadPayload(
                        header = header,
                        tail = tail,
                        fullImageProbe = all,
                        fullBytesForCarve = if (mode == ScanMode.ULTRA) all else null,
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
                            fullBytesForCarve = null,
                            bytesRead = fileLen
                        )
                    }
                }
            } else {
                val uri = Uri.parse(candidate.uriString)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val maxRead = if (mode == ScanMode.ULTRA) 3_500_000 else 512_000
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
                        fullImageProbe = if (all.size <= 2_500_000) all else null,
                        fullBytesForCarve = if (mode == ScanMode.ULTRA) all else null,
                        bytesRead = maxOf(candidate.sizeBytes, all.size.toLong())
                    )
                } ?: ReadPayload(ByteArray(0), ByteArray(0), null, null, 0L)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ReadPayload(ByteArray(0), ByteArray(0), null, null, 0L)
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
        if (depth > 4 || candidates.size > 400) return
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

            while (cursor.moveToNext() && candidates.size < 400) {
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

    /**
     * Actually copies the recovered or carved bytes onto disk in Recovo's offline Restored Vault.
     */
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
                } ?: error("Source SAF URI is no longer readable")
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
     * Exports recovered files directly into a user-selected destination folder via Android SAF.
     */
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

    /**
     * Copies user-selected media (via Android Photo Picker or SAF OpenMultipleDocuments)
     * into Recovo's local offline Recycle Shield snapshot directory.
     */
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
     * Recovery Lab: Generates authentic on-disk binary artifacts (real JPEGs with stripped .tmp
     * extensions, hidden .trashed-* PNGs, a valid multi-object PDF, a real 16-bit PCM WAV audio
     * recording, a raw .thumbdata_0.bin container with TWO embedded JPEGs for Ultra Scan to carve,
     * and a partially zero-filled corrupted .jpg.bak file) so users can test Deep & Ultra Scan
     * immediately on any fresh device or emulator without granting broad permissions.
     */
    suspend fun seedRecoveryLabSamples(): Int = withContext(Dispatchers.IO) {
        var created = 0

        // 1. Hidden trashed photo with stripped extension (.trashed-...tmp) -> real JPEG bytes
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

        // 2. Hidden PNG design mockup in residual trash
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

        // 3. Raw .thumbdata_0.bin container embedding TWO real JPEG streams surrounded by noise bytes!
        //    Ultra Scan's sliding-window binary carver will locate & extract both JPEGs!
        val carvedJpeg1 = createArtisticBitmapBytes(
            width = 600,
            height = 420,
            topColor = Color.rgb(22, 18, 48),
            bottomColor = Color.rgb(114, 62, 182),
            accentColor = Color.rgb(0, 229, 160),
            title = "CARVED STREAM #1",
            format = Bitmap.CompressFormat.JPEG
        )
        val carvedJpeg2 = createArtisticBitmapBytes(
            width = 600,
            height = 420,
            topColor = Color.rgb(14, 38, 34),
            bottomColor = Color.rgb(28, 124, 118),
            accentColor = Color.rgb(255, 176, 32),
            title = "CARVED STREAM #2",
            format = Bitmap.CompressFormat.JPEG
        )
        val containerStream = ByteArrayOutputStream().apply {
            // Raw cache header padding
            write(ByteArray(384) { idx -> ((idx * 37 + 11) and 0x7F).toByte() })
            write(carvedJpeg1)
            // Unallocated gap between streams
            write(ByteArray(512) { idx -> ((idx * 19 + 5) and 0x7F).toByte() })
            write(carvedJpeg2)
            write(ByteArray(256) { 0x00 })
        }
        File(labSandboxDir, ".thumbdata4_cache.bin").writeBytes(containerStream.toByteArray())
        created++

        // 4. Valid real PDF document (with stripped .chk extension)
        val pdfBytes = buildRealMinimalPdf("Recovo Offline Forensic Recovery — Quarter 4 Project Notes")
        File(labSandboxDir, "Q4_Architecture_Notes.chk").writeBytes(pdfBytes)
        created++

        // 5. Real 16-bit PCM WAV voice/tone memo (1.2 seconds @ 8kHz)
        val wavBytes = buildRealWavBytes(durationSec = 1.2f, sampleRate = 8000)
        File(labSandboxDir, ".trashed-voice_memo_04.wav").writeBytes(wavBytes)
        created++

        // 6. Partially overwritten / zero-filled JPEG backup (tests ML Fragmented detection!)
        val corruptedJpeg = sunsetJpeg.copyOf()
        val zeroStart = (corruptedJpeg.size * 0.58).toInt()
        for (i in zeroStart until corruptedJpeg.size) {
            corruptedJpeg[i] = 0x00
        }
        File(labSandboxDir, "IMG_2026_overwritten_sector.jpg.bak").writeBytes(corruptedJpeg)
        created++

        // 7. Plain UTF-8 Markdown note deleted into temp
        val noteContent = """
            # Trip Itinerary & Backup Checklist
            - Flight confirmation: RCV-8492
            - Offline encrypted backup verified locally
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

        // Geometric horizon / landscape layers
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
        writeShortLE(1) // PCM
        writeShortLE(1) // Mono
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
