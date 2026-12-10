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
 * Upgraded 7-Format Chunked Streaming Binary Carver.
 *
 * Reads arbitrarily large .thumbdata4--*, .cache, .db, or .bin blobs using a constant
 * 64 KB buffer (zero OutOfMemoryError on 1 GB+ blobs). Extracts standalone:
 * 1. JPEG (FF D8 FF ... FF D9)
 * 2. PNG  (89 50 4E 47 0D 0A 1A 0A ... IEND AE 42 60 82)
 * 3. PDF  (%PDF- ... %%EOF)
 * 4. GIF  (GIF87a / GIF89a ... 00 3B)
 * 5. WebP (RIFF <le32-size> WEBP — exact payload length slicing)
 * 6. WAV  (RIFF <le32-size> WAVE — exact payload length slicing)
 * 7. ZIP  (PK\x03\x04 ... PK\x05\x06 + 18-byte EOCD tail)
 */
object ChunkedBinaryCarver {

    private const val CHUNK_SIZE = 64 * 1024
    private const val MAX_SINGLE_FILE_BYTES = 16L * 1024 * 1024

    private val PNG_HEADER = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_TRAILER = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
    private val PDF_HEADER = "%PDF-".encodeToByteArray()
    private val PDF_TRAILER = "%%EOF".encodeToByteArray()
    private val GIF89_HEADER = "GIF89a".encodeToByteArray()
    private val GIF87_HEADER = "GIF87a".encodeToByteArray()
    private val ZIP_HEADER = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val ZIP_EOCD = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

    private enum class ActiveType(val ext: String) {
        NONE(""),
        JPEG("jpg"),
        PNG("png"),
        PDF("pdf"),
        GIF("gif"),
        WEBP("webp"),
        WAV("wav"),
        ZIP("zip")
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
        val maxItems = if (deepestMode) 150 else 60

        // 12-byte rolling window to match RIFF <4-byte size> WEBP/WAVE across chunk edges
        val tailWindow = ByteArray(12)
        var tailCount = 0

        var activeType = ActiveType.NONE
        var activeFile: File? = null
        var activeOut: BufferedOutputStream? = null
        var activeStartOffset = 0L
        var activeWritten = 0L
        var activeExpectedTotalBytes = -1L
        var zipEocdCountdown = -1
        var globalOffset = 0L
        var streamIndex = 0

        fun abortActive() {
            runCatching { activeOut?.close() }
            activeOut = null
            activeFile?.delete()
            activeFile = null
            activeType = ActiveType.NONE
            activeWritten = 0L
            activeExpectedTotalBytes = -1L
            zipEocdCountdown = -1
        }

        fun finalizeActive() {
            val out = activeOut
            val file = activeFile
            val ext = activeType.ext
            val size = activeWritten
            val startOff = activeStartOffset
            activeOut = null
            activeFile = null
            activeType = ActiveType.NONE
            activeWritten = 0L
            activeExpectedTotalBytes = -1L
            zipEocdCountdown = -1

            runCatching {
                out?.flush()
                out?.close()
            }
            if (file != null && size >= minBytes) {
                carved.add(
                    CarvedArtifact(
                        file = file,
                        extension = ext,
                        byteOffset = startOff,
                        sizeBytes = size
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
            zipEocdCountdown = -1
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
                        // 5. GIF89a / GIF87a (deepest mode)
                        if (deepestMode && tailCount >= 6) {
                            if (matchesTail(tailWindow, tailCount, GIF89_HEADER)) {
                                startCarving(ActiveType.GIF, GIF89_HEADER, globalOffset - 6L)
                                continue
                            } else if (matchesTail(tailWindow, tailCount, GIF87_HEADER)) {
                                startCarving(ActiveType.GIF, GIF87_HEADER, globalOffset - 6L)
                                continue
                            }
                        }
                        // 6. ZIP / Office archive (deepest mode)
                        if (deepestMode && tailCount >= 4 && matchesTail(tailWindow, tailCount, ZIP_HEADER)) {
                            startCarving(ActiveType.ZIP, ZIP_HEADER, globalOffset - 4L)
                            continue
                        }
                    } else {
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
                                    // 18 remaining bytes in ZIP End-of-Central-Directory record
                                    zipEocdCountdown = 18
                                }
                            }
                            ActiveType.NONE -> Unit
                        }
                    }
                }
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

    private fun matchesTail(window: ByteArray, count: Int, target: ByteArray): Boolean {
        if (count < target.size) return false
        val start = count - target.size
        for (j in target.indices) {
            if (window[start + j] != target[j]) return false
        }
        return true
    }
}
