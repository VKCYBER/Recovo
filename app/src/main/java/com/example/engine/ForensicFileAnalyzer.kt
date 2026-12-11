package com.example.engine

import android.graphics.BitmapFactory
import com.example.data.local.IntegrityTier
import com.example.data.local.MediaCategory
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

data class ForensicAnalysisResult(
    val integrityScore: Int,
    val integrityTier: IntegrityTier,
    val detectedCategory: MediaCategory,
    val detectedFormat: String,
    val mimeType: String,
    val magicHex: String,
    val shannonEntropy: Float,
    val headerScore: Float,
    val trailerValid: Boolean,
    val nullByteRatio: Float,
    val extensionRepaired: Boolean,
    val suggestedFileName: String,
    val sha256Hash: String,
    val hexPreview: String,
    val widthPx: Int,
    val heightPx: Int,
    val effectiveDateMillis: Long,
    val dateSource: String,
    val ageBucket: AgeBucket,
    val relativeAgeLabel: String,
    val sourceApp: String,
    val cameraDevice: String?,
    val recoveryMethod: String,
    val headerOffsetBytes: Int,
    val canBinaryRepair: Boolean,
    val forensicSummary: String
)

/**
 * Deterministic on-device binary forensic analyzer.
 * Verifies magic-byte headers (including shifted-offset header sync), EOF trailers,
 * Shannon entropy, null-sector overwrites, container structure, BitmapFactory decodability,
 * embedded historical EXIF/PDF/MP4 dates, and originating source app attribution.
 */
object ForensicFileAnalyzer {

    fun analyze(
        originalFileName: String,
        originalPath: String = "",
        originTag: String = "",
        sizeBytes: Long,
        lastModifiedMillis: Long,
        headerBuffer: ByteArray,
        tailBuffer: ByteArray,
        fullImageBytesForProbe: ByteArray?,
        isCarvedStream: Boolean,
        isSystemTrash: Boolean = false,
        autoRepairExtensions: Boolean
    ): ForensicAnalysisResult {
        var signature = FileSignatureRegistry.detectSignature(headerBuffer)
        var headerOffsetBytes = 0
        var effectiveHeader = headerBuffer

        // Deep Header Offset Sync: if byte 0 is corrupted/shifted, probe up to 16 KB for real magic bytes
        if (signature == null && headerBuffer.size >= 32) {
            val shifted = BinaryMediaRepairer.detectOffsetSignature(headerBuffer)
            if (shifted != null) {
                signature = shifted.signature
                headerOffsetBytes = shifted.byteOffset
                effectiveHeader = headerBuffer.copyOfRange(shifted.byteOffset, headerBuffer.size)
            }
        }

        val isUtf8Text = if (signature == null) FileSignatureRegistry.isLikelyUtf8Text(headerBuffer) else false

        val detectedCategory: MediaCategory
        val detectedFormat: String
        val mimeType: String
        val targetExtension: String
        val magicHex: String

        when {
            signature != null -> {
                detectedCategory = signature.category
                detectedFormat = signature.formatName
                mimeType = signature.mimeType
                targetExtension = signature.extension
                magicHex = signature.hexDisplay
            }
            isUtf8Text -> {
                detectedCategory = MediaCategory.DOCUMENTS
                detectedFormat = "UTF-8 Text / Log"
                mimeType = "text/plain"
                targetExtension = originalFileName.substringAfterLast('.', "").lowercase()
                    .takeIf { it in setOf("txt", "md", "json", "csv", "xml", "log", "kt") } ?: "txt"
                magicHex = FileSignatureRegistry.formatHeaderHexPrefix(headerBuffer, 6)
            }
            else -> {
                val fallback = FileSignatureRegistry.inferFallbackFromExtension(originalFileName)
                detectedCategory = fallback.first
                detectedFormat = fallback.second
                mimeType = fallback.third
                targetExtension = originalFileName.substringAfterLast('.', "bin").lowercase()
                magicHex = FileSignatureRegistry.formatHeaderHexPrefix(headerBuffer, 6)
            }
        }

        val sample = if (tailBuffer.isNotEmpty() && tailBuffer !== effectiveHeader) {
            effectiveHeader + tailBuffer
        } else {
            effectiveHeader
        }

        val shannonEntropy = computeNormalizedEntropy(sample)
        val nullRatio = computeNullByteRatio(sample)

        val headerScore = when {
            signature != null && headerOffsetBytes == 0 -> 1.0f
            signature != null && headerOffsetBytes > 0 -> 0.88f
            isUtf8Text -> 0.85f
            sizeBytes > 0 -> 0.30f
            else -> 0.0f
        }

        val trailerValid = when {
            signature != null -> signature.hasValidTrailer(tailBuffer)
            isUtf8Text -> nullRatio < 0.05f
            else -> sizeBytes > 64 && nullRatio < 0.25f
        }

        var widthPx = 0
        var heightPx = 0
        var imageDecodable = detectedCategory != MediaCategory.PHOTOS
        if (detectedCategory == MediaCategory.PHOTOS && fullImageBytesForProbe != null && fullImageBytesForProbe.isNotEmpty()) {
            val probeStart = headerOffsetBytes.coerceIn(0, fullImageBytesForProbe.size)
            val probeLen = fullImageBytesForProbe.size - probeStart
            if (probeLen > 16) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(fullImageBytesForProbe, probeStart, probeLen, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    widthPx = opts.outWidth
                    heightPx = opts.outHeight
                    imageDecodable = true
                }
            }
        }

        val currentExt = originalFileName.substringAfterLast('.', "").lowercase()
        val matchingExtensions = when (targetExtension) {
            "jpg" -> setOf("jpg", "jpeg")
            "mp4" -> setOf("mp4", "mov", "m4v", "3gp")
            "zip" -> setOf("zip", "docx", "xlsx", "pptx", "apk", "jar")
            else -> setOf(targetExtension)
        }
        val extMatches = currentExt in matchingExtensions
        val extensionRepaired = autoRepairExtensions && !extMatches && (signature != null || isUtf8Text)
        val suggestedFileName = buildSuggestedName(originalFileName, targetExtension, extensionRepaired, isCarvedStream)

        val structuralScore = computeStructuralScore(signature, effectiveHeader, tailBuffer, nullRatio)
        val entropyFit = if (signature != null) {
            if (shannonEntropy in signature.expectedEntropyMin..signature.expectedEntropyMax) 1.0f
            else (1.0f - (min(
                abs(shannonEntropy - signature.expectedEntropyMin),
                abs(shannonEntropy - signature.expectedEntropyMax)
            ) * 2.0f)).coerceIn(0.20f, 0.95f)
        } else if (isUtf8Text) {
            if (shannonEntropy in 0.25f..0.78f) 0.95f else 0.60f
        } else {
            0.40f
        }

        val metadataBuffer = fullImageBytesForProbe ?: effectiveHeader
        val metadata = ForensicMetadataExtractor.extract(
            fileName = originalFileName,
            signatureId = signature?.id,
            headerBuffer = metadataBuffer,
            tailBuffer = tailBuffer,
            filesystemLastModified = lastModifiedMillis
        )

        val attribution = SourceAttributionEngine.attribute(
            fileName = originalFileName,
            path = originalPath,
            originTag = originTag,
            signatureId = signature?.id,
            headerBuffer = metadataBuffer,
            isCarvedStream = isCarvedStream,
            isSystemTrash = isSystemTrash,
            extensionRepaired = extensionRepaired,
            trailerValid = trailerValid,
            headerOffsetShifted = headerOffsetBytes > 0
        )

        val canBinaryRepair = !isSystemTrash && (
            headerOffsetBytes > 0 ||
                BinaryMediaRepairer.canRepair(headerBuffer, tailBuffer, signature, trailerValid, nullRatio)
            )

        var score = 0f
        score += headerScore * 34f
        score += (if (trailerValid) 1.0f else 0.20f) * 20f
        score += (1.0f - nullRatio).coerceIn(0f, 1f) * 20f
        score += structuralScore * 14f
        score += entropyFit * 6f
        score += (if (imageDecodable) 1.0f else 0.25f) * 6f

        if (headerOffsetBytes > 0) {
            score -= 8f
        }
        if (nullRatio > 0.20f) {
            score -= (nullRatio - 0.15f) * 55f
        }
        if (!trailerValid && signature?.trailerBytes != null) {
            score -= 12f
        }
        if (isCarvedStream && score > 94f) {
            score = 94f
        }

        val integrityScore = score.toInt().coerceIn(18, 99)

        val integrityTier = when {
            nullRatio > 0.25f || integrityScore < 62 -> IntegrityTier.FRAGMENTED
            headerOffsetBytes > 0 || !trailerValid || extensionRepaired || isCarvedStream ->
                if (integrityScore >= 88 && trailerValid && !extensionRepaired && headerOffsetBytes == 0) IntegrityTier.INTACT
                else IntegrityTier.REPAIRABLE
            integrityScore >= 82 -> IntegrityTier.INTACT
            else -> IntegrityTier.REPAIRABLE
        }

        val summary = buildSummary(
            signature = signature,
            isUtf8Text = isUtf8Text,
            trailerValid = trailerValid,
            nullRatio = nullRatio,
            extensionRepaired = extensionRepaired,
            isCarvedStream = isCarvedStream,
            headerOffsetBytes = headerOffsetBytes,
            widthPx = widthPx,
            heightPx = heightPx,
            metadata = metadata,
            attribution = attribution,
            tier = integrityTier
        )

        val sha256 = computeSha256(fullImageBytesForProbe ?: sample)
        val hexDump = FileSignatureRegistry.formatHexDump(effectiveHeader, 64)

        return ForensicAnalysisResult(
            integrityScore = integrityScore,
            integrityTier = integrityTier,
            detectedCategory = detectedCategory,
            detectedFormat = detectedFormat,
            mimeType = mimeType,
            magicHex = magicHex,
            shannonEntropy = shannonEntropy,
            headerScore = headerScore,
            trailerValid = trailerValid,
            nullByteRatio = nullRatio,
            extensionRepaired = extensionRepaired,
            suggestedFileName = suggestedFileName,
            sha256Hash = sha256,
            hexPreview = hexDump,
            widthPx = widthPx,
            heightPx = heightPx,
            effectiveDateMillis = metadata.effectiveDateMillis,
            dateSource = metadata.dateSource,
            ageBucket = metadata.ageBucket,
            relativeAgeLabel = metadata.relativeAgeLabel,
            sourceApp = attribution.sourceApp,
            cameraDevice = attribution.cameraDevice,
            recoveryMethod = attribution.recoveryMethod,
            headerOffsetBytes = headerOffsetBytes,
            canBinaryRepair = canBinaryRepair,
            forensicSummary = summary
        )
    }

    private fun buildSuggestedName(
        original: String,
        targetExt: String,
        repaired: Boolean,
        isCarved: Boolean
    ): String {
        val cleaned = original
            .removePrefix(".trashed-")
            .removePrefix(".pending-")
            .removePrefix(".")
            .replace(Regex("^[0-9]{8,14}_"), "")
            .ifBlank { "recovered_stream" }

        if (!repaired && !isCarved) return cleaned

        val base = cleaned.substringBeforeLast('.', cleaned)
            .removeSuffix(".bak")
            .removeSuffix(".tmp")
            .removeSuffix(".chk")
            .ifBlank { "recovo_file" }
        return "$base.$targetExt"
    }

    private fun buildSummary(
        signature: BinarySignature?,
        isUtf8Text: Boolean,
        trailerValid: Boolean,
        nullRatio: Float,
        extensionRepaired: Boolean,
        isCarvedStream: Boolean,
        headerOffsetBytes: Int,
        widthPx: Int,
        heightPx: Int,
        metadata: HistoricalMetadata,
        attribution: SourceAttribution,
        tier: IntegrityTier
    ): String {
        val parts = mutableListOf<String>()
        if (headerOffsetBytes > 0) {
            parts.add("Shifted ${signature?.formatName ?: "media"} header found @ +${headerOffsetBytes}B — binary repair ready")
        } else if (isCarvedStream) {
            parts.add("Carved embedded ${signature?.formatName ?: "stream"} (${attribution.recoveryMethod})")
        } else if (signature != null) {
            parts.add("Verified ${signature.formatName} magic header (${signature.hexDisplay})")
        } else if (isUtf8Text) {
            parts.add("Structured UTF-8 text payload verified")
        } else {
            parts.add("Unrecognized binary header — extension-based inspection")
        }

        parts.add("Source: ${attribution.sourceApp}")
        attribution.cameraDevice?.let { parts.add("Device: $it") }
        parts.add("${metadata.dateSource}: ${metadata.formattedDate} (${metadata.relativeAgeLabel})")

        if (widthPx > 0 && heightPx > 0) {
            parts.add("Decoded ${widthPx}×${heightPx}px frame")
        }
        if (extensionRepaired) {
            parts.add("Stripped/corrupted extension auto-repaired")
        }
        if (nullRatio > 0.22f) {
            parts.add("Zero-filled sector overwrite detected (${(nullRatio * 100).toInt()}% null bytes)")
        } else if (!trailerValid && signature?.trailerBytes != null) {
            parts.add("EOF trailer clipped — one-tap binary repair ready")
        } else if (tier == IntegrityTier.INTACT) {
            parts.add("Full header-to-EOF structural integrity confirmed")
        }
        return parts.joinToString(" · ")
    }

    private fun computeNormalizedEntropy(bytes: ByteArray): Float {
        if (bytes.isEmpty()) return 0f
        val counts = IntArray(256)
        for (b in bytes) {
            counts[b.toInt() and 0xFF]++
        }
        val n = bytes.size.toDouble()
        var entropy = 0.0
        for (c in counts) {
            if (c > 0) {
                val p = c / n
                entropy -= p * (ln(p) / ln(2.0))
            }
        }
        return (entropy / 8.0).toFloat().coerceIn(0f, 1f)
    }

    private fun computeNullByteRatio(bytes: ByteArray): Float {
        if (bytes.isEmpty()) return 1f
        var nulls = 0
        for (b in bytes) {
            if (b.toInt() == 0) nulls++
        }
        return nulls.toFloat() / bytes.size
    }

    private fun computeStructuralScore(
        signature: BinarySignature?,
        header: ByteArray,
        tail: ByteArray,
        nullRatio: Float
    ): Float {
        if (nullRatio > 0.45f) return 0.20f
        if (signature == null) return if (nullRatio < 0.1f) 0.55f else 0.30f
        return when (signature.id) {
            "jpeg" -> {
                val hasMarker = header.size > 4 && header[2] == 0xFF.toByte() &&
                    ((header[3].toInt() and 0xFF) in 0xE0..0xFE || (header[3].toInt() and 0xFF) == 0xDB)
                if (hasMarker && signature.hasValidTrailer(tail)) 1.0f else if (hasMarker) 0.72f else 0.45f
            }
            "png" -> {
                val hasIhdr = header.size >= 16 &&
                    header[12] == 'I'.code.toByte() && header[13] == 'H'.code.toByte() &&
                    header[14] == 'D'.code.toByte() && header[15] == 'R'.code.toByte()
                if (hasIhdr && signature.hasValidTrailer(tail)) 1.0f else if (hasIhdr) 0.75f else 0.50f
            }
            "pdf" -> {
                val text = String(header, Charsets.ISO_8859_1)
                if (text.contains("%PDF-1.") || text.contains("%PDF-2.")) 0.95f else 0.65f
            }
            "wav" -> {
                val hasFmt = header.size >= 16 &&
                    header[12] == 'f'.code.toByte() && header[13] == 'm'.code.toByte()
                if (hasFmt) 0.96f else 0.70f
            }
            else -> if (signature.hasValidTrailer(tail)) 0.90f else 0.65f
        }
    }

    private fun computeSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(12).joinToString("") { String.format("%02x", it) }
    }
}
