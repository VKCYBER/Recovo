package com.example.engine

import com.example.data.local.MediaCategory

data class BinarySignature(
    val id: String,
    val formatName: String,
    val extension: String,
    val mimeType: String,
    val category: MediaCategory,
    val headerBytes: ByteArray,
    val headerOffset: Int = 0,
    val secondaryBytes: ByteArray? = null,
    val secondaryOffset: Int = 0,
    val trailerBytes: ByteArray? = null,
    val expectedEntropyMin: Float = 0.65f,
    val expectedEntropyMax: Float = 1.0f,
    val hexDisplay: String
) {
    fun matches(buffer: ByteArray, length: Int = buffer.size): Boolean {
        if (length < headerOffset + headerBytes.size) return false
        for (i in headerBytes.indices) {
            if (buffer[headerOffset + i] != headerBytes[i]) return false
        }
        val sec = secondaryBytes
        if (sec != null) {
            if (length < secondaryOffset + sec.size) return false
            for (i in sec.indices) {
                if (buffer[secondaryOffset + i] != sec[i]) return false
            }
        }
        return true
    }

    fun hasValidTrailer(tail: ByteArray): Boolean {
        val tr = trailerBytes ?: return true
        if (tail.size < tr.size) return false
        val searchStart = (tail.size - 128).coerceAtLeast(0)
        for (i in tail.size - tr.size downTo searchStart) {
            var match = true
            for (j in tr.indices) {
                if (tail[i + j] != tr[j]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }
}

object FileSignatureRegistry {

    val signatures: List<BinarySignature> = listOf(
        BinarySignature(
            id = "jpeg",
            formatName = "JPEG Image",
            extension = "jpg",
            mimeType = "image/jpeg",
            category = MediaCategory.PHOTOS,
            headerBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
            trailerBytes = byteArrayOf(0xFF.toByte(), 0xD9.toByte()),
            expectedEntropyMin = 0.72f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "FF D8 FF … FF D9"
        ),
        BinarySignature(
            id = "png",
            formatName = "PNG Image",
            extension = "png",
            mimeType = "image/png",
            category = MediaCategory.PHOTOS,
            headerBytes = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
            ),
            trailerBytes = byteArrayOf(
                0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
            ),
            expectedEntropyMin = 0.60f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "89 50 4E 47 0D 0A 1A 0A"
        ),
        BinarySignature(
            id = "webp",
            formatName = "WebP Media",
            extension = "webp",
            mimeType = "image/webp",
            category = MediaCategory.PHOTOS,
            headerBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46),
            secondaryBytes = byteArrayOf(0x57, 0x45, 0x42, 0x50),
            secondaryOffset = 8,
            expectedEntropyMin = 0.70f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "52 49 46 46 · WEBP"
        ),
        BinarySignature(
            id = "heic",
            formatName = "HEIC / HEIF Photo",
            extension = "heic",
            mimeType = "image/heic",
            category = MediaCategory.PHOTOS,
            headerBytes = byteArrayOf(0x66, 0x74, 0x79, 0x70),
            headerOffset = 4,
            secondaryBytes = byteArrayOf(0x68, 0x65, 0x69, 0x63),
            secondaryOffset = 8,
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "66 74 79 70 68 65 69 63 (ftypheic)"
        ),
        BinarySignature(
            id = "gif",
            formatName = "GIF Animation",
            extension = "gif",
            mimeType = "image/gif",
            category = MediaCategory.PHOTOS,
            headerBytes = byteArrayOf(0x47, 0x49, 0x46, 0x38),
            trailerBytes = byteArrayOf(0x00, 0x3B),
            expectedEntropyMin = 0.50f,
            expectedEntropyMax = 0.99f,
            hexDisplay = "47 49 46 38 (GIF8)"
        ),
        BinarySignature(
            id = "bmp",
            formatName = "BMP Bitmap",
            extension = "bmp",
            mimeType = "image/bmp",
            category = MediaCategory.PHOTOS,
            headerBytes = byteArrayOf(0x42, 0x4D),
            expectedEntropyMin = 0.25f,
            expectedEntropyMax = 0.99f,
            hexDisplay = "42 4D"
        ),
        BinarySignature(
            id = "m4a",
            formatName = "M4A / AAC Audio",
            extension = "m4a",
            mimeType = "audio/mp4",
            category = MediaCategory.AUDIO,
            headerBytes = byteArrayOf(0x66, 0x74, 0x79, 0x70),
            headerOffset = 4,
            secondaryBytes = byteArrayOf(0x4D, 0x34, 0x41, 0x20),
            secondaryOffset = 8,
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "66 74 79 70 4D 34 41 (ftypM4A)"
        ),
        BinarySignature(
            id = "3gp",
            formatName = "3GP Mobile Video",
            extension = "3gp",
            mimeType = "video/3gpp",
            category = MediaCategory.VIDEOS,
            headerBytes = byteArrayOf(0x66, 0x74, 0x79, 0x70),
            headerOffset = 4,
            secondaryBytes = byteArrayOf(0x33, 0x67, 0x70),
            secondaryOffset = 8,
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "66 74 79 70 33 67 70 (ftyp3gp)"
        ),
        BinarySignature(
            id = "mp4",
            formatName = "MP4 / MOV Video",
            extension = "mp4",
            mimeType = "video/mp4",
            category = MediaCategory.VIDEOS,
            headerBytes = byteArrayOf(0x66, 0x74, 0x79, 0x70),
            headerOffset = 4,
            expectedEntropyMin = 0.78f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "00 00 00 xx 66 74 79 70"
        ),
        BinarySignature(
            id = "avi",
            formatName = "AVI Video",
            extension = "avi",
            mimeType = "video/x-msvideo",
            category = MediaCategory.VIDEOS,
            headerBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46),
            secondaryBytes = byteArrayOf(0x41, 0x56, 0x49, 0x20),
            secondaryOffset = 8,
            expectedEntropyMin = 0.72f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "52 49 46 46 · AVI "
        ),
        BinarySignature(
            id = "mkv",
            formatName = "MKV / WebM Video",
            extension = "mkv",
            mimeType = "video/x-matroska",
            category = MediaCategory.VIDEOS,
            headerBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()),
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "1A 45 DF A3"
        ),
        BinarySignature(
            id = "mp3_id3",
            formatName = "MP3 Audio (ID3)",
            extension = "mp3",
            mimeType = "audio/mpeg",
            category = MediaCategory.AUDIO,
            headerBytes = byteArrayOf(0x49, 0x44, 0x33),
            expectedEntropyMin = 0.72f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "49 44 33 (ID3)"
        ),
        BinarySignature(
            id = "wav",
            formatName = "WAV PCM Audio",
            extension = "wav",
            mimeType = "audio/wav",
            category = MediaCategory.AUDIO,
            headerBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46),
            secondaryBytes = byteArrayOf(0x57, 0x41, 0x56, 0x45),
            secondaryOffset = 8,
            expectedEntropyMin = 0.35f,
            expectedEntropyMax = 0.99f,
            hexDisplay = "52 49 46 46 · WAVE"
        ),
        BinarySignature(
            id = "ogg",
            formatName = "OGG / Opus Audio",
            extension = "ogg",
            mimeType = "audio/ogg",
            category = MediaCategory.AUDIO,
            headerBytes = byteArrayOf(0x4F, 0x67, 0x67, 0x53),
            expectedEntropyMin = 0.72f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "4F 67 67 53 (OggS)"
        ),
        BinarySignature(
            id = "flac",
            formatName = "FLAC Lossless Audio",
            extension = "flac",
            mimeType = "audio/flac",
            category = MediaCategory.AUDIO,
            headerBytes = byteArrayOf(0x66, 0x4C, 0x61, 0x43),
            expectedEntropyMin = 0.70f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "66 4C 61 43 (fLaC)"
        ),
        BinarySignature(
            id = "pdf",
            formatName = "PDF Document",
            extension = "pdf",
            mimeType = "application/pdf",
            category = MediaCategory.DOCUMENTS,
            headerBytes = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D),
            trailerBytes = byteArrayOf(0x25, 0x25, 0x45, 0x4F, 0x46),
            expectedEntropyMin = 0.42f,
            expectedEntropyMax = 0.99f,
            hexDisplay = "25 50 44 46 2D (%PDF-)"
        ),
        BinarySignature(
            id = "zip",
            formatName = "ZIP / Office Archive",
            extension = "zip",
            mimeType = "application/zip",
            category = MediaCategory.ARCHIVES,
            headerBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04),
            trailerBytes = byteArrayOf(0x50, 0x4B, 0x05, 0x06),
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "50 4B 03 04 (PK..)"
        ),
        BinarySignature(
            id = "rar",
            formatName = "RAR Archive",
            extension = "rar",
            mimeType = "application/vnd.rar",
            category = MediaCategory.ARCHIVES,
            headerBytes = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07),
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "52 61 72 21 1A 07 (Rar!)"
        ),
        BinarySignature(
            id = "7z",
            formatName = "7-Zip Archive",
            extension = "7z",
            mimeType = "application/x-7z-compressed",
            category = MediaCategory.ARCHIVES,
            headerBytes = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C),
            expectedEntropyMin = 0.75f,
            expectedEntropyMax = 1.0f,
            hexDisplay = "37 7A BC AF 27 1C"
        ),
        BinarySignature(
            id = "sqlite",
            formatName = "SQLite Database",
            extension = "db",
            mimeType = "application/vnd.sqlite3",
            category = MediaCategory.OTHER,
            headerBytes = "SQLite format 3".encodeToByteArray(),
            expectedEntropyMin = 0.25f,
            expectedEntropyMax = 0.95f,
            hexDisplay = "53 51 4C 69 74 65 20 66"
        )
    )

    fun detectSignature(headerBytes: ByteArray, length: Int = headerBytes.size): BinarySignature? {
        for (sig in signatures) {
            if (sig.matches(headerBytes, length)) return sig
        }
        return null
    }

    fun inferFallbackFromExtension(fileName: String): Triple<MediaCategory, String, String> {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "dng", "raw" ->
                Triple(MediaCategory.PHOTOS, "${ext.uppercase()} Image", "image/$ext")
            "mp4", "mov", "mkv", "avi", "3gp", "webm", "m4v" ->
                Triple(MediaCategory.VIDEOS, "${ext.uppercase()} Video", "video/$ext")
            "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" ->
                Triple(MediaCategory.AUDIO, "${ext.uppercase()} Audio", "audio/$ext")
            "pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "csv", "json", "xml", "log", "rtf" ->
                Triple(
                    MediaCategory.DOCUMENTS,
                    if (ext == "txt" || ext == "md" || ext == "log") "Text Document" else "${ext.uppercase()} Document",
                    if (ext == "txt" || ext == "log" || ext == "md") "text/plain" else "application/octet-stream"
                )
            "zip", "rar", "7z", "tar", "gz", "apk" ->
                Triple(MediaCategory.ARCHIVES, "${ext.uppercase()} Archive", "application/zip")
            else -> Triple(MediaCategory.OTHER, "Binary Payload", "application/octet-stream")
        }
    }

    fun isLikelyUtf8Text(sample: ByteArray): Boolean {
        if (sample.isEmpty()) return false
        var printable = 0
        var controlBad = 0
        for (b in sample) {
            val v = b.toInt() and 0xFF
            when {
                v == 9 || v == 10 || v == 13 || v in 32..126 -> printable++
                v in 128..244 -> printable++
                else -> controlBad++
            }
        }
        val ratio = printable.toFloat() / sample.size
        return ratio >= 0.88f && controlBad <= sample.size * 0.04f
    }

    fun formatHexDump(bytes: ByteArray, maxBytes: Int = 64): String {
        val count = minOf(bytes.size, maxBytes)
        if (count == 0) return "0000: <empty sector>"
        val sb = StringBuilder()
        var offset = 0
        while (offset < count) {
            sb.append(String.format("%04X: ", offset))
            val rowEnd = minOf(offset + 8, count)
            for (i in offset until offset + 8) {
                if (i < rowEnd) {
                    sb.append(String.format("%02X ", bytes[i].toInt() and 0xFF))
                } else {
                    sb.append("   ")
                }
            }
            sb.append("| ")
            for (i in offset until rowEnd) {
                val c = bytes[i].toInt() and 0xFF
                sb.append(if (c in 32..126) c.toChar() else '.')
            }
            if (offset + 8 < count) sb.append('\n')
            offset += 8
        }
        return sb.toString()
    }

    fun formatHeaderHexPrefix(bytes: ByteArray, count: Int = 8): String {
        val n = minOf(bytes.size, count)
        if (n == 0) return "00"
        return (0 until n).joinToString(" ") { idx ->
            String.format("%02X", bytes[idx].toInt() and 0xFF)
        }
    }
}
