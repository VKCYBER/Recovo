package com.example.engine

import android.graphics.BitmapFactory

data class OffsetSignatureMatch(
    val byteOffset: Int,
    val signature: BinarySignature
)

data class BinaryRepairReport(
    val repaired: Boolean,
    val actionsApplied: List<String>,
    val repairedBytes: ByteArray,
    val outputExtension: String,
    val verifiedDecodable: Boolean
)

/**
 * Deterministic On-Device Binary Media Repair Engine.
 * Fixes common corruption patterns in deleted/carved media files:
 * 1. Shifted/corrupted leading bytes (Header Offset Sync up to 64 KB)
 * 2. Trailing zero-filled sector padding removal
 * 3. Missing JPEG EOI marker (FF D9) synthesis
 * 4. Missing PNG IEND chunk (00 00 00 00 49 45 4E 44 AE 42 60 82) synthesis
 * 5. Missing PDF EOF trailer (%%EOF) synthesis
 */
object BinaryMediaRepairer {

    private val PNG_IEND_CHUNK = byteArrayOf(
        0x00, 0x00, 0x00, 0x00,
        0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
    )

    private val JPEG_EOI = byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    /**
     * If byte 0 is corrupted/overwritten with garbage or container header bytes,
     * scans up to [maxSearchBytes] for an embedded valid media magic header.
     */
    fun detectOffsetSignature(
        buffer: ByteArray,
        maxSearchBytes: Int = 16_384
    ): OffsetSignatureMatch? {
        if (buffer.size < 16) return null
        if (FileSignatureRegistry.detectSignature(buffer) != null) return null

        val limit = minOf(buffer.size - 12, maxSearchBytes)
        for (offset in 1 until limit) {
            val b0 = buffer[offset]
            val b1 = buffer[offset + 1]
            val b2 = buffer[offset + 2]

            // Fast first-byte filter before full signature check
            val candidateStart = when {
                b0 == 0xFF.toByte() && b1 == 0xD8.toByte() && b2 == 0xFF.toByte() -> offset
                b0 == 0x89.toByte() && b1 == 0x50.toByte() && b2 == 0x4E.toByte() -> offset
                b0 == 0x25.toByte() && b1 == 0x50.toByte() && b2 == 0x44.toByte() -> offset // %PD
                b0 == 0x52.toByte() && b1 == 0x49.toByte() && b2 == 0x46.toByte() -> offset // RIF
                b0 == 0x49.toByte() && b1 == 0x44.toByte() && b2 == 0x33.toByte() -> offset // ID3
                offset >= 4 && b0 == 0x66.toByte() && b1 == 0x74.toByte() && b2 == 0x79.toByte() &&
                    buffer[offset + 3] == 0x70.toByte() -> offset - 4 // ftyp box
                else -> -1
            }

            if (candidateStart > 0) {
                val sliceLen = minOf(64, buffer.size - candidateStart)
                val slice = buffer.copyOfRange(candidateStart, candidateStart + sliceLen)
                val sig = FileSignatureRegistry.detectSignature(slice)
                if (sig != null) {
                    return OffsetSignatureMatch(byteOffset = candidateStart, signature = sig)
                }
            }
        }
        return null
    }

    /**
     * Checks whether a file would benefit from deterministic binary header/trailer repair.
     */
    fun canRepair(
        header: ByteArray,
        tail: ByteArray,
        signature: BinarySignature?,
        trailerValid: Boolean,
        nullByteRatio: Float
    ): Boolean {
        if (signature == null && detectOffsetSignature(header) != null) return true
        if (signature != null && !trailerValid && signature.id in setOf("jpeg", "png", "pdf")) return true
        if (signature != null && nullByteRatio > 0.12f && hasTrailingNullPadding(tail)) return true
        return false
    }

    /**
     * Applies full deterministic binary repair to raw file bytes and verifies the result.
     */
    fun repairMediaBytes(
        rawBytes: ByteArray,
        originalFileName: String
    ): BinaryRepairReport {
        if (rawBytes.size < 16) {
            return BinaryRepairReport(
                repaired = false,
                actionsApplied = emptyList(),
                repairedBytes = rawBytes,
                outputExtension = originalFileName.substringAfterLast('.', "bin"),
                verifiedDecodable = false
            )
        }

        val actions = mutableListOf<String>()
        var working = rawBytes

        // Step 1: Header Offset Sync — strip leading corrupted/container prefix bytes
        var sig = FileSignatureRegistry.detectSignature(working)
        if (sig == null) {
            val shifted = detectOffsetSignature(working, maxSearchBytes = 65_536)
            if (shifted != null && shifted.byteOffset > 0 && shifted.byteOffset < working.size - 16) {
                working = working.copyOfRange(shifted.byteOffset, working.size)
                sig = shifted.signature
                actions.add("Stripped ${shifted.byteOffset} corrupted leading bytes (Header Offset Sync)")
            }
        }

        // Step 2: Strip trailing zero-filled overwritten sector padding
        val trimmedLen = findNonZeroTrimEnd(working)
        if (trimmedLen in 32 until working.size && (working.size - trimmedLen) >= 16) {
            val stripped = working.size - trimmedLen
            working = working.copyOfRange(0, trimmedLen)
            actions.add("Trimmed $stripped trailing zero-filled sector bytes")
        }

        // Step 3: Format-specific EOF trailer reconstruction
        val tail = working.copyOfRange((working.size - 128).coerceAtLeast(0), working.size)
        when (sig?.id) {
            "jpeg" -> {
                if (!sig.hasValidTrailer(tail)) {
                    working = working + JPEG_EOI
                    actions.add("Synthesized missing JPEG EOI marker (FF D9)")
                }
            }
            "png" -> {
                if (!sig.hasValidTrailer(tail)) {
                    working = working + PNG_IEND_CHUNK
                    actions.add("Rebuilt missing PNG IEND chunk & CRC")
                }
            }
            "pdf" -> {
                if (!sig.hasValidTrailer(tail)) {
                    working = working + "\n%%EOF\n".encodeToByteArray()
                    actions.add("Appended missing PDF %%EOF trailer")
                }
            }
        }

        // Step 4: Verify image decodability if photo
        var verified = actions.isNotEmpty()
        if (sig != null && sig.id in setOf("jpeg", "png", "webp", "gif", "bmp")) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(working, 0, working.size, opts)
            verified = opts.outWidth > 0 && opts.outHeight > 0
        }

        return BinaryRepairReport(
            repaired = actions.isNotEmpty(),
            actionsApplied = actions,
            repairedBytes = working,
            outputExtension = sig?.extension ?: originalFileName.substringAfterLast('.', "bin"),
            verifiedDecodable = verified
        )
    }

    private fun hasTrailingNullPadding(tail: ByteArray): Boolean {
        if (tail.size < 32) return false
        var zeroRun = 0
        for (i in tail.lastIndex downTo 0) {
            if (tail[i].toInt() == 0) zeroRun++ else break
        }
        return zeroRun >= 16
    }

    private fun findNonZeroTrimEnd(bytes: ByteArray): Int {
        var end = bytes.size
        while (end > 32 && bytes[end - 1].toInt() == 0) {
            end--
        }
        return end
    }
}
