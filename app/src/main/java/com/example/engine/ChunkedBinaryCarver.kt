package com.example.engine

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

data class CarvedArtifact(
    val file: File,
    val extension: String,
    val byteOffset: Long,
    val sizeBytes: Long
)

/**
 * Upgraded 9-Format Chunked Streaming Binary Carver (with MP4 Box-Walker & MP3 ID3 Carving).
 *
 * Reads arbitrarily large .thumbdata4--*, .cache, .db, .sqlite, .exo, .vcache, or .bin blobs
 * using a constant 64 KB buffer (zero OutOfMemoryError on 1 GB+ blobs). Extracts standalone:
 * 1. JPEG (FF D8 FF ... FF D9)
 * 2. PNG  (89 50 4E 47 0D 0A 1A 0A ... IEND AE 42 60 82)
 * 3. PDF  (%PDF- ... %%EOF)
 * 4. GIF  (GIF87a / GIF89a ... 00 3B)
 * 5. WebP (RIFF <le32-size> WEBP — exact payload length slicing)
 * 6. WAV  (RIFF <le32-size> WAVE — exact payload length slicing)
 * 7. ZIP  (PK\x03\x04 ... PK\x05\x06 + 18-byte EOCD tail)
 * 8. MP4/MOV ([be32 boxSize] "ftyp" <brand> — live ISO BMFF top-level box-walker)
 * 9. MP3  (ID3v2 header + syncsafe tag size + MPEG audio frames)
 */
object ChunkedBinaryCarver {

    private const val CHUNK_SIZE = 64 * 1024
    private const val MAX_SINGLE_FILE_BYTES = 32L * 1024 * 1024

    private val PNG_HEADER = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_TRAILER = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
    private val PDF_HEADER = "%PDF-".encodeToByteArray()
    private val PDF_TRAILER = "%%EOF".encodeToByteArray()
    private val GIF89_HEADER = "GIF89a".encodeToByteArray()
    private val GIF87_HEADER = "GIF87a".encodeToByteArray()
    private val ZIP_HEADER = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val ZIP_EOCD = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

    private val VALID_MP4_BRANDS = setOf(
        "isom", "iso2", "mp41", "mp42", "avc1", "M4V ", "M4A ", "qt  ", "3gp4", "3gp5", "3gp6", "MSNV", "dash"
    )
    private val VALID_MP4_TOP_BOXES = setOf(
        "ftyp", "moov", "mdat", "free", "skip", "wide", "udta", "meta", "uuid", "pdin", "moof", "mfra", "styp", "sidx"
    )

    private enum class ActiveType(val ext: String) {
        NONE(""),
        JPEG("jpg"),
        PNG("png"),
        PDF("pdf"),
        GIF("gif"),
        WEBP("webp"),
        WAV("wav"),
        ZIP("zip"),
        MP4("mp4"),
        MP3("mp3")
    }

    fun carveFromFile(
        blobFile: File,
        outputDir: File,
        deepestMode: Boolean = false,
        isCancelled: () -> Boolean = { false }
    ): List<CarvedArtifact> {
        val minBytes = if (deepestMode) 1_536L else 2_048L
        if (!blobFile.exists() || !blobFile.canRead() || blobFile.length() < minBytes) {
            return emptyList()
        }
        return FileInputStream(blobFile).use { fis ->
            carveFromStream(
                inputStream = fis,
                outputDir = outputDir,
                prefix = blobFile.nameWithoutExtension.take(16).replace(Regex("[^a-zA-Z0-9_-]"), "_"),
                deepestMode = deepestMode,
                isCancelled = isCancelled
            )
        }
    }

    fun carveFromStream(
        inputStream: InputStream,
        outputDir: File,
        prefix: String = "blob",
        deepestMode: Boolean = false,
        isCancelled: () -> Boolean = { false }
    ): List<CarvedArtifact> {
        outputDir.mkdirs()
        val carved = mutableListOf<CarvedArtifact>()
        val bis = BufferedInputStream(inputStream, CHUNK_SIZE)
        val buffer = ByteArray(CHUNK_SIZE)

        val minBytes = if (deepestMode) 1_536L else 2_048L
        val maxItems = if (deepestMode) 200 else 75

        // 12-byte rolling window to match RIFF / ftyp / ID3 across chunk boundaries
        val tailWindow = ByteArray(12)
        var tailCount = 0

        var activeType = ActiveType.NONE
        var activeFile: File? = null
        var activeOut: BufferedOutputStream? = null
        var activeStartOffset = 0L
        var activeWritten = 0L
        var activeExpectedTotalBytes = -1L
        var zipEocdCountdown = -1

        // ISO BMFF (MP4/MOV) streaming box-walker state
        var mp4BoxRemaining = 0L
        var mp4ReadingHeader = false
        val mp4HeaderBuf = ByteArray(8)
        var mp4HeaderPos = 0
        var mp4HasMoovOrMdat = false

        // MP3 ID3 + audio frame streaming state
        var mp3MinEndBytes = 0L
        var mp3ZeroRun = 0

        var globalOffset = 0L
        var streamIndex = 0

        fun resetTypeState() {
            activeExpectedTotalBytes = -1L
            zipEocdCountdown = -1
            mp4BoxRemaining = 0L
            mp4ReadingHeader = false
            mp4HeaderPos = 0
            mp4HasMoovOrMdat = false
            mp3MinEndBytes = 0L
            mp3ZeroRun = 0
        }

        fun abortActive() {
            runCatching { activeOut?.close() }
            activeOut = null
            activeFile?.delete()
            activeFile = null
            activeType = ActiveType.NONE
            activeWritten = 0L
            resetTypeState()
        }

        fun finalizeActive(trimTrailingBytes: Long = 0L) {
            val out = activeOut
            val file = activeFile
            val ext = activeType.ext
            val size = (activeWritten - trimTrailingBytes).coerceAtLeast(0L)
            val startOff = activeStartOffset
            activeOut = null
            activeFile = null
            activeType = ActiveType.NONE
            activeWritten = 0L
            resetTypeState()

            runCatching {
                out?.flush()
                out?.close()
            }
            if (file != null && size >= minBytes) {
                if (trimTrailingBytes > 0L && file.length() > size) {
                    runCatching {
                        java.io.RandomAccessFile(file, "rw").use { raf -> raf.setLength(size) }
                    }
                }
                carved.add(
                    CarvedArtifact(
                        file = file,
                        extension = ext,
                        byteOffset = startOff,
                        sizeBytes = file.length()
                    )
                )
            } else {
                file?.delete()
            }
        }

        fun startCarving(
            type: ActiveType,
            headerBytes: ByteArray,
            startOffset: Long,
            expectedTotalBytes: Long = -1L
        ) {
            abortActive()
            streamIndex++
            val safePrefix = prefix.ifBlank { "blob" }
            val outFile = File(
                outputDir,
                "Carved_${safePrefix}_${type.ext.uppercase()}_${String.format("%X", startOffset)}_$streamIndex.${type.ext}"
            )
            activeType = type
            activeFile = outFile
            activeStartOffset = startOffset
            activeExpectedTotalBytes = expectedTotalBytes
            activeOut = BufferedOutputStream(FileOutputStream(outFile), 16 * 1024)
            activeOut?.write(headerBytes)
            activeWritten = headerBytes.size.toLong()
        }

        try {
            while (!isCancelled() && carved.size < maxItems) {
                val read = bis.read(buffer)
                if (read <= 0) break

                for (i in 0 until read) {
                    val b = buffer[i]
                    globalOffset++

                    if (tailCount < 12) {
                        tailWindow[tailCount++] = b
                    } else {
                        System.arraycopy(tailWindow, 1, tailWindow, 0, 11)
                        tailWindow[11] = b
                    }

                    if (activeType == ActiveType.NONE) {
                        // 1. JPEG SOI: FF D8 FF
                        if (tailCount >= 3 &&
                            tailWindow[tailCount - 3] == 0xFF.toByte() &&
                            tailWindow[tailCount - 2] == 0xD8.toByte() &&
                            tailWindow[tailCount - 1] == 0xFF.toByte()
                        ) {
                            startCarving(
                                type = ActiveType.JPEG,
                                headerBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                                startOffset = globalOffset - 3L
                            )
                            continue
                        }
                        // 2. PNG header (8 bytes)
                        if (tailCount >= 8 && matchesTail(tailWindow, tailCount, PNG_HEADER)) {
                            startCarving(
                                type = ActiveType.PNG,
                                headerBytes = PNG_HEADER,
                                startOffset = globalOffset - PNG_HEADER.size
                            )
                            continue
                        }
                        // 3. PDF header (%PDF-)
                        if (tailCount >= PDF_HEADER.size && matchesTail(tailWindow, tailCount, PDF_HEADER)) {
                            startCarving(
                                type = ActiveType.PDF,
                                headerBytes = PDF_HEADER,
                                startOffset = globalOffset - PDF_HEADER.size
                            )
                            continue
                        }
                        // 4. WebP / WAV via RIFF <4-byte LE size> WEBP/WAVE (12 bytes)
                        if (tailCount == 12 &&
                            tailWindow[0] == 'R'.code.toByte() &&
                            tailWindow[1] == 'I'.code.toByte() &&
                            tailWindow[2] == 'F'.code.toByte() &&
                            tailWindow[3] == 'F'.code.toByte()
                        ) {
                            val chunkSize = ((tailWindow[4].toLong() and 0xFF)) or
                                ((tailWindow[5].toLong() and 0xFF) shl 8) or
                                ((tailWindow[6].toLong() and 0xFF) shl 16) or
                                ((tailWindow[7].toLong() and 0xFF) shl 24)
                            val totalRiffSize = chunkSize + 8L

                            if (totalRiffSize in minBytes..MAX_SINGLE_FILE_BYTES) {
                                val isWebP = tailWindow[8] == 'W'.code.toByte() &&
                                    tailWindow[9] == 'E'.code.toByte() &&
                                    tailWindow[10] == 'B'.code.toByte() &&
                                    tailWindow[11] == 'P'.code.toByte()
                                val isWave = tailWindow[8] == 'W'.code.toByte() &&
                                    tailWindow[9] == 'A'.code.toByte() &&
                                    tailWindow[10] == 'V'.code.toByte() &&
                                    tailWindow[11] == 'E'.code.toByte()

                                if (isWebP) {
                                    startCarving(
                                        type = ActiveType.WEBP,
                                        headerBytes = tailWindow.copyOf(),
                                        startOffset = globalOffset - 12L,
                                        expectedTotalBytes = totalRiffSize
                                    )
                                    continue
                                } else if (isWave && deepestMode) {
                                    startCarving(
                                        type = ActiveType.WAV,
                                        headerBytes = tailWindow.copyOf(),
                                        startOffset = globalOffset - 12L,
                                        expectedTotalBytes = totalRiffSize
                                    )
                                    continue
                                }
                            }
                        }
                        // 5. MP4 / MOV ISO BMFF ftyp box ([4-byte BE size] "ftyp" <4-byte brand>)
                        if (deepestMode && tailCount == 12 &&
                            tailWindow[4] == 'f'.code.toByte() &&
                            tailWindow[5] == 't'.code.toByte() &&
                            tailWindow[6] == 'y'.code.toByte() &&
                            tailWindow[7] == 'p'.code.toByte()
                        ) {
                            val ftypSize = readBigEndianUInt32(tailWindow, 0)
                            val brand = String(tailWindow, 8, 4, Charsets.ISO_8859_1)
                            if (ftypSize in 16L..128L && brand in VALID_MP4_BRANDS) {
                                startCarving(
                                    type = ActiveType.MP4,
                                    headerBytes = tailWindow.copyOf(),
                                    startOffset = globalOffset - 12L
                                )
                                mp4BoxRemaining = ftypSize - 12L
                                mp4ReadingHeader = mp4BoxRemaining <= 0L
                                mp4HeaderPos = 0
                                mp4HasMoovOrMdat = false
                                continue
                            }
                        }
                        // 6. MP3 with ID3v2 header ("ID3" + version 2..4 + flags + 4-byte syncsafe size)
                        if (deepestMode && tailCount >= 10 &&
                            tailWindow[tailCount - 10] == 'I'.code.toByte() &&
                            tailWindow[tailCount - 9] == 'D'.code.toByte() &&
                            tailWindow[tailCount - 8] == '3'.code.toByte()
                        ) {
                            val verMajor = tailWindow[tailCount - 7].toInt() and 0xFF
                            val verMinor = tailWindow[tailCount - 6].toInt() and 0xFF
                            val s0 = tailWindow[tailCount - 4].toInt() and 0xFF
                            val s1 = tailWindow[tailCount - 3].toInt() and 0xFF
                            val s2 = tailWindow[tailCount - 2].toInt() and 0xFF
                            val s3 = tailWindow[tailCount - 1].toInt() and 0xFF
                            val validSyncsafe = verMajor in 2..4 && verMinor == 0 &&
                                (s0 and 0x80) == 0 && (s1 and 0x80) == 0 &&
                                (s2 and 0x80) == 0 && (s3 and 0x80) == 0
                            if (validSyncsafe) {
                                val tagSize = ((s0 shl 21) or (s1 shl 14) or (s2 shl 7) or s3).toLong()
                                if (tagSize in 10L..(4L * 1024 * 1024)) {
                                    val headerSlice = tailWindow.copyOfRange(tailCount - 10, tailCount)
                                    startCarving(
                                        type = ActiveType.MP3,
                                        headerBytes = headerSlice,
                                        startOffset = globalOffset - 10L
                                    )
                                    mp3MinEndBytes = 10L + tagSize + 1_024L
                                    mp3ZeroRun = 0
                                    continue
                                }
                            }
                        }
                        // 7. GIF89a / GIF87a (deepest mode)
                        if (deepestMode && tailCount >= 6) {
                            if (matchesTail(tailWindow, tailCount, GIF89_HEADER)) {
                                startCarving(ActiveType.GIF, GIF89_HEADER, globalOffset - 6L)
                                continue
                            } else if (matchesTail(tailWindow, tailCount, GIF87_HEADER)) {
                                startCarving(ActiveType.GIF, GIF87_HEADER, globalOffset - 6L)
                                continue
                            }
                        }
                        // 8. ZIP / Office archive (deepest mode)
                        if (deepestMode && tailCount >= 4 && matchesTail(tailWindow, tailCount, ZIP_HEADER)) {
                            startCarving(ActiveType.ZIP, ZIP_HEADER, globalOffset - 4L)
                            continue
                        }
                    } else {
                        if (activeType == ActiveType.MP4) {
                            if (mp4ReadingHeader) {
                                mp4HeaderBuf[mp4HeaderPos++] = b
                                if (mp4HeaderPos == 8) {
                                    val boxSize = readBigEndianUInt32(mp4HeaderBuf, 0)
                                    val boxType = String(mp4HeaderBuf, 4, 4, Charsets.ISO_8859_1)
                                    if (boxType in VALID_MP4_TOP_BOXES && boxSize in 8L..MAX_SINGLE_FILE_BYTES) {
                                        activeOut?.write(mp4HeaderBuf)
                                        activeWritten += 8L
                                        if (boxType == "moov" || boxType == "mdat") {
                                            mp4HasMoovOrMdat = true
                                        }
                                        mp4BoxRemaining = boxSize - 8L
                                        mp4ReadingHeader = mp4BoxRemaining <= 0L
                                        mp4HeaderPos = 0
                                    } else {
                                        // End of contiguous MP4 top-level atoms
                                        if (mp4HasMoovOrMdat) {
                                            finalizeActive()
                                        } else {
                                            abortActive()
                                        }
                                        if (carved.size >= maxItems) break
                                    }
                                }
                            } else {
                                activeOut?.write(b.toInt() and 0xFF)
                                activeWritten++
                                mp4BoxRemaining--
                                if (activeWritten > MAX_SINGLE_FILE_BYTES) {
                                    abortActive()
                                    continue
                                }
                                if (mp4BoxRemaining <= 0L) {
                                    mp4ReadingHeader = true
                                    mp4HeaderPos = 0
                                }
                            }
                            continue
                        }

                        activeOut?.write(b.toInt() and 0xFF)
                        activeWritten++

                        if (activeWritten > MAX_SINGLE_FILE_BYTES) {
                            abortActive()
                            continue
                        }

                        when (activeType) {
                            ActiveType.JPEG -> {
                                if (tailCount >= 2 &&
                                    tailWindow[tailCount - 2] == 0xFF.toByte() &&
                                    tailWindow[tailCount - 1] == 0xD9.toByte()
                                ) {
                                    finalizeActive()
                                    if (carved.size >= maxItems) break
                                }
                            }
                            ActiveType.PNG -> {
                                if (tailCount >= 8 && matchesTail(tailWindow, tailCount, PNG_TRAILER)) {
                                    finalizeActive()
                                    if (carved.size >= maxItems) break
                                }
                            }
                            ActiveType.PDF -> {
                                if (tailCount >= PDF_TRAILER.size && matchesTail(tailWindow, tailCount, PDF_TRAILER)) {
                                    finalizeActive()
                                    if (carved.size >= maxItems) break
                                }
                            }
                            ActiveType.GIF -> {
                                if (tailCount >= 2 &&
                                    tailWindow[tailCount - 2] == 0x00.toByte() &&
                                    tailWindow[tailCount - 1] == 0x3B.toByte()
                                ) {
                                    finalizeActive()
                                    if (carved.size >= maxItems) break
                                }
                            }
                            ActiveType.WEBP, ActiveType.WAV -> {
                                if (activeExpectedTotalBytes > 0L && activeWritten >= activeExpectedTotalBytes) {
                                    finalizeActive()
                                    if (carved.size >= maxItems) break
                                }
                            }
                            ActiveType.ZIP -> {
                                if (zipEocdCountdown > 0) {
                                    zipEocdCountdown--
                                    if (zipEocdCountdown == 0) {
                                        finalizeActive()
                                        if (carved.size >= maxItems) break
                                    }
                                } else if (tailCount >= 4 && matchesTail(tailWindow, tailCount, ZIP_EOCD)) {
                                    zipEocdCountdown = 18
                                }
                            }
                            ActiveType.MP3 -> {
                                if (b.toInt() == 0) mp3ZeroRun++ else mp3ZeroRun = 0
                                if (activeWritten >= mp3MinEndBytes && mp3ZeroRun >= 64) {
                                    finalizeActive(trimTrailingBytes = mp3ZeroRun.toLong())
                                    if (carved.size >= maxItems) break
                                }
                            }
                            ActiveType.MP4, ActiveType.NONE -> Unit
                        }
                    }
                }
            }
            // Finalize MP4 or MP3 cleanly if stream ended right at EOF boundary
            if (activeType == ActiveType.MP4 && mp4HasMoovOrMdat && activeWritten >= minBytes) {
                finalizeActive()
            } else if (activeType == ActiveType.MP3 && activeWritten >= mp3MinEndBytes) {
                finalizeActive(trimTrailingBytes = mp3ZeroRun.toLong())
            }
        } catch (_: Exception) {
            abortActive()
        } finally {
            if (activeType != ActiveType.NONE) {
                abortActive()
            }
        }
        return carved
    }

    private fun readBigEndianUInt32(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun matchesTail(window: ByteArray, count: Int, target: ByteArray): Boolean {
        if (count < target.size) return false
        val start = count - target.size
        for (j in target.indices) {
            if (window[start + j] != target[j]) return false
        }
        return true
    }
}
