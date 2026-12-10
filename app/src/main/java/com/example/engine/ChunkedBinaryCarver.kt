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
 * Trick A — Chunked Streaming Binary Carver.
 *
 * Reads arbitrarily large .thumbdata4--*, .cache, or .bin blobs using a fixed 64 KB
 * streaming buffer so 1 GB+ gallery thumbnail caches never cause OutOfMemoryError.
 * Extracts standalone JPEG (FF D8 FF ... FF D9), PNG (89 50 4E 47 ... IEND), and
 * PDF (%PDF- ... %%EOF) streams directly to disk.
 */
object ChunkedBinaryCarver {

    private const val CHUNK_SIZE = 64 * 1024 // 64 KB constant memory footprint
    private const val MIN_CARVED_BYTES = 2_048L
    private const val MAX_SINGLE_FILE_BYTES = 12L * 1024 * 1024 // 12 MB safety cap per carved stream
    private const val MAX_CARVED_PER_BLOB = 60

    private val PNG_HEADER = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_TRAILER = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
    private val PDF_HEADER = "%PDF-".encodeToByteArray()
    private val PDF_TRAILER = "%%EOF".encodeToByteArray()

    private enum class ActiveType(val ext: String) {
        NONE(""),
        JPEG("jpg"),
        PNG("png"),
        PDF("pdf")
    }

    fun carveFromFile(
        blobFile: File,
        outputDir: File,
        isCancelled: () -> Boolean = { false }
    ): List<CarvedArtifact> {
        if (!blobFile.exists() || !blobFile.canRead() || blobFile.length() < MIN_CARVED_BYTES) {
            return emptyList()
        }
        return FileInputStream(blobFile).use { fis ->
            carveFromStream(
                inputStream = fis,
                outputDir = outputDir,
                prefix = blobFile.nameWithoutExtension.take(16).replace(Regex("[^a-zA-Z0-9_-]"), "_"),
                isCancelled = isCancelled
            )
        }
    }

    fun carveFromStream(
        inputStream: InputStream,
        outputDir: File,
        prefix: String = "blob",
        isCancelled: () -> Boolean = { false }
    ): List<CarvedArtifact> {
        outputDir.mkdirs()
        val carved = mutableListOf<CarvedArtifact>()
        val bis = BufferedInputStream(inputStream, CHUNK_SIZE)
        val buffer = ByteArray(CHUNK_SIZE)

        // Small rolling window of last 8 bytes to detect signatures across chunk boundaries
        val tailWindow = ByteArray(8)
        var tailCount = 0

        var activeType = ActiveType.NONE
        var activeFile: File? = null
        var activeOut: BufferedOutputStream? = null
        var activeStartOffset = 0L
        var activeWritten = 0L
        var globalOffset = 0L
        var streamIndex = 0

        fun abortActive() {
            runCatching { activeOut?.close() }
            activeOut = null
            activeFile?.delete()
            activeFile = null
            activeType = ActiveType.NONE
            activeWritten = 0L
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

            runCatching {
                out?.flush()
                out?.close()
            }
            if (file != null && size >= MIN_CARVED_BYTES) {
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

        fun startCarving(type: ActiveType, headerBytes: ByteArray, startOffset: Long) {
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
            activeOut = BufferedOutputStream(FileOutputStream(outFile), 16 * 1024)
            activeOut?.write(headerBytes)
            activeWritten = headerBytes.size.toLong()
        }

        try {
            while (!isCancelled() && carved.size < MAX_CARVED_PER_BLOB) {
                val read = bis.read(buffer)
                if (read <= 0) break

                for (i in 0 until read) {
                    val b = buffer[i]
                    globalOffset++

                    // Shift rolling 8-byte window
                    if (tailCount < 8) {
                        tailWindow[tailCount++] = b
                    } else {
                        System.arraycopy(tailWindow, 1, tailWindow, 0, 7)
                        tailWindow[7] = b
                    }

                    if (activeType == ActiveType.NONE) {
                        // Detect JPEG SOI: FF D8 FF (last 3 bytes)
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
                        // Detect PNG header (8 bytes)
                        if (tailCount == 8 && matchesTail(tailWindow, tailCount, PNG_HEADER)) {
                            startCarving(
                                type = ActiveType.PNG,
                                headerBytes = PNG_HEADER,
                                startOffset = globalOffset - PNG_HEADER.size
                            )
                            continue
                        }
                        // Detect PDF header (%PDF-)
                        if (tailCount >= PDF_HEADER.size && matchesTail(tailWindow, tailCount, PDF_HEADER)) {
                            startCarving(
                                type = ActiveType.PDF,
                                headerBytes = PDF_HEADER,
                                startOffset = globalOffset - PDF_HEADER.size
                            )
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
                                // JPEG EOI: FF D9
                                if (tailCount >= 2 &&
                                    tailWindow[tailCount - 2] == 0xFF.toByte() &&
                                    tailWindow[tailCount - 1] == 0xD9.toByte()
                                ) {
                                    finalizeActive()
                                    if (carved.size >= MAX_CARVED_PER_BLOB) break
                                }
                            }
                            ActiveType.PNG -> {
                                if (tailCount == 8 && matchesTail(tailWindow, tailCount, PNG_TRAILER)) {
                                    finalizeActive()
                                    if (carved.size >= MAX_CARVED_PER_BLOB) break
                                }
                            }
                            ActiveType.PDF -> {
                                if (tailCount >= PDF_TRAILER.size && matchesTail(tailWindow, tailCount, PDF_TRAILER)) {
                                    finalizeActive()
                                    if (carved.size >= MAX_CARVED_PER_BLOB) break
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
