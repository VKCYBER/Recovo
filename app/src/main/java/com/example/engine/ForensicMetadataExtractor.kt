package com.example.engine

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class AgeBucket(val label: String) {
    LAST_7_DAYS("Last 7 Days"),
    LAST_30_DAYS("Last 30 Days"),
    MONTHS_AGO("Months Ago"),
    ONE_TO_TWO_YEARS("1–2 Years Old"),
    MULTI_YEAR("2+ Years Old")
}

data class HistoricalMetadata(
    val effectiveDateMillis: Long,
    val dateSource: String,
    val ageBucket: AgeBucket,
    val relativeAgeLabel: String,
    val formattedDate: String
)

/**
 * Pure-Kotlin binary metadata & historical timestamp extractor.
 * Recovers original capture/creation dates from inside file bytes even when
 * filesystem mtime was reset during deletion, caching, or carving:
 * - JPEG EXIF DateTimeOriginal / DateTime (YYYY:MM:DD HH:MM:SS)
 * - PDF /CreationDate (D:YYYYMMDDHHmmSS)
 * - MP4 / MOV mvhd atom 32-bit creation timestamp (1904 epoch)
 * - Filename date stamps (IMG_20210714_..., VID-20220309-WA..., 2020-11-25)
 */
object ForensicMetadataExtractor {

    private const val MIN_VALID_EPOCH_MS = 946_684_800_000L // 2000-01-01
    private const val MAC_TO_UNIX_EPOCH_SEC = 2_082_844_800L // 1904 -> 1970 offset

    private val exifDateRegex = Regex("(199\\d|20[0-3]\\d):([01]\\d):([0-3]\\d) ([0-2]\\d):([0-5]\\d):([0-5]\\d)")
    private val pdfDateRegex = Regex("/(?:CreationDate|ModDate)\\s*\\(D:(199\\d|20[0-3]\\d)([01]\\d)([0-3]\\d)([0-2]\\d)?([0-5]\\d)?([0-5]\\d)?")
    private val filenameCompactDateRegex = Regex("(?:^|[^0-9])(20[0-3]\\d)([01]\\d)([0-3]\\d)(?:[_-]([0-2]\\d)([0-5]\\d)([0-5]\\d))?(?:[^0-9]|$)")
    private val filenameDashedDateRegex = Regex("(?:^|[^0-9])(20[0-3]\\d)[-_]([01]\\d)[-_]([0-3]\\d)(?:[^0-9]|$)")

    fun extract(
        fileName: String,
        signatureId: String?,
        headerBuffer: ByteArray,
        tailBuffer: ByteArray,
        filesystemLastModified: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): HistoricalMetadata {
        val maxValidMs = nowMillis + 86_400_000L // allow 1 day clock skew
        var bestDate: Long? = null
        var source = "Filesystem"

        // 1. Binary EXIF scan for JPEG / PNG / WebP / HEIC
        if (signatureId in setOf("jpeg", "png", "webp", "heic", null)) {
            val exifMs = parseExifTimestamp(headerBuffer, maxValidMs)
            if (exifMs != null) {
                bestDate = exifMs
                source = "EXIF Original"
            }
        }

        // 2. PDF /CreationDate & /ModDate parser
        if (bestDate == null && (signatureId == "pdf" || fileName.endsWith(".pdf", ignoreCase = true))) {
            val pdfMs = parsePdfTimestamp(headerBuffer, maxValidMs)
                ?: parsePdfTimestamp(tailBuffer, maxValidMs)
            if (pdfMs != null) {
                bestDate = pdfMs
                source = "PDF CreationDate"
            }
        }

        // 3. MP4 / MOV / 3GP / M4A mvhd atom creation time parser
        if (bestDate == null && signatureId in setOf("mp4", "3gp", "m4a")) {
            val mp4Ms = parseMp4MvhdTimestamp(headerBuffer, maxValidMs)
                ?: parseMp4MvhdTimestamp(tailBuffer, maxValidMs)
            if (mp4Ms != null) {
                bestDate = mp4Ms
                source = "MP4 mvhd Atom"
            }
        }

        // 4. Filename embedded historical date (e.g., IMG_20210815_142011.jpg, VID-20220312-WA0005.mp4)
        if (bestDate == null) {
            val nameMs = parseFilenameDate(fileName, maxValidMs)
            if (nameMs != null) {
                bestDate = nameMs
                source = "Filename Timestamp"
            }
        }

        // 5. Fallback to filesystem mtime (prefer older valid date if both exist)
        val validFsDate = filesystemLastModified.takeIf { it in MIN_VALID_EPOCH_MS..maxValidMs } ?: nowMillis
        val effectiveDate = when {
            bestDate != null -> bestDate
            else -> validFsDate
        }

        val bucket = classifyAgeBucket(effectiveDate, nowMillis)
        val relative = formatRelativeAge(effectiveDate, nowMillis)
        val formatted = formatHistoricalDate(effectiveDate)

        return HistoricalMetadata(
            effectiveDateMillis = effectiveDate,
            dateSource = source,
            ageBucket = bucket,
            relativeAgeLabel = relative,
            formattedDate = formatted
        )
    }

    private fun parseExifTimestamp(bytes: ByteArray, maxValidMs: Long): Long? {
        if (bytes.size < 32) return null
        val scanLen = minOf(bytes.size, 32_768)
        val latin = String(bytes, 0, scanLen, Charsets.ISO_8859_1)
        val matches = exifDateRegex.findAll(latin).toList()
        if (matches.isEmpty()) return null

        var oldest: Long? = null
        for (m in matches) {
            val ts = buildEpochMillis(
                year = m.groupValues[1].toIntOrNull() ?: continue,
                month = m.groupValues[2].toIntOrNull() ?: continue,
                day = m.groupValues[3].toIntOrNull() ?: continue,
                hour = m.groupValues[4].toIntOrNull() ?: 0,
                minute = m.groupValues[5].toIntOrNull() ?: 0,
                second = m.groupValues[6].toIntOrNull() ?: 0
            ) ?: continue
            if (ts in MIN_VALID_EPOCH_MS..maxValidMs) {
                if (oldest == null || ts < oldest) oldest = ts
            }
        }
        return oldest
    }

    private fun parsePdfTimestamp(bytes: ByteArray, maxValidMs: Long): Long? {
        if (bytes.size < 20) return null
        val latin = String(bytes, 0, minOf(bytes.size, 16_384), Charsets.ISO_8859_1)
        val match = pdfDateRegex.find(latin) ?: return null
        val ts = buildEpochMillis(
            year = match.groupValues[1].toIntOrNull() ?: return null,
            month = match.groupValues[2].toIntOrNull() ?: return null,
            day = match.groupValues[3].toIntOrNull() ?: return null,
            hour = match.groupValues[4].toIntOrNull() ?: 12,
            minute = match.groupValues[5].toIntOrNull() ?: 0,
            second = match.groupValues[6].toIntOrNull() ?: 0
        ) ?: return null
        return ts.takeIf { it in MIN_VALID_EPOCH_MS..maxValidMs }
    }

    private fun parseMp4MvhdTimestamp(bytes: ByteArray, maxValidMs: Long): Long? {
        if (bytes.size < 28) return null
        for (i in 0 until bytes.size - 20) {
            if (bytes[i] == 'm'.code.toByte() &&
                bytes[i + 1] == 'v'.code.toByte() &&
                bytes[i + 2] == 'h'.code.toByte() &&
                bytes[i + 3] == 'd'.code.toByte()
            ) {
                val version = bytes[i + 4].toInt() and 0xFF
                val creationSec: Long = if (version == 0 && i + 12 <= bytes.size) {
                    ((bytes[i + 8].toLong() and 0xFF) shl 24) or
                        ((bytes[i + 9].toLong() and 0xFF) shl 16) or
                        ((bytes[i + 10].toLong() and 0xFF) shl 8) or
                        (bytes[i + 11].toLong() and 0xFF)
                } else if (version == 1 && i + 16 <= bytes.size) {
                    var acc = 0L
                    for (k in 0 until 8) {
                        acc = (acc shl 8) or (bytes[i + 8 + k].toLong() and 0xFF)
                    }
                    acc
                } else {
                    continue
                }

                if (creationSec > MAC_TO_UNIX_EPOCH_SEC) {
                    val unixMs = (creationSec - MAC_TO_UNIX_EPOCH_SEC) * 1000L
                    if (unixMs in MIN_VALID_EPOCH_MS..maxValidMs) return unixMs
                }
            }
        }
        return null
    }

    private fun parseFilenameDate(fileName: String, maxValidMs: Long): Long? {
        val dashed = filenameDashedDateRegex.find(fileName)
        if (dashed != null) {
            val ts = buildEpochMillis(
                year = dashed.groupValues[1].toIntOrNull() ?: return null,
                month = dashed.groupValues[2].toIntOrNull() ?: return null,
                day = dashed.groupValues[3].toIntOrNull() ?: return null,
                hour = 12,
                minute = 0,
                second = 0
            )
            if (ts != null && ts in MIN_VALID_EPOCH_MS..maxValidMs) return ts
        }

        val compact = filenameCompactDateRegex.find(fileName)
        if (compact != null) {
            val ts = buildEpochMillis(
                year = compact.groupValues[1].toIntOrNull() ?: return null,
                month = compact.groupValues[2].toIntOrNull() ?: return null,
                day = compact.groupValues[3].toIntOrNull() ?: return null,
                hour = compact.groupValues[4].toIntOrNull() ?: 12,
                minute = compact.groupValues[5].toIntOrNull() ?: 0,
                second = compact.groupValues[6].toIntOrNull() ?: 0
            )
            if (ts != null && ts in MIN_VALID_EPOCH_MS..maxValidMs) return ts
        }
        return null
    }

    private fun buildEpochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int
    ): Long? {
        if (year !in 2000..2035 || month !in 1..12 || day !in 1..31) return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return try {
            val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
                isLenient = false
                set(year, month - 1, day, hour, minute, second)
                set(Calendar.MILLISECOND, 0)
            }
            cal.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    fun classifyAgeBucket(dateMillis: Long, nowMillis: Long = System.currentTimeMillis()): AgeBucket {
        val ageDays = ((nowMillis - dateMillis).coerceAtLeast(0L)) / 86_400_000L
        return when {
            ageDays <= 7L -> AgeBucket.LAST_7_DAYS
            ageDays <= 30L -> AgeBucket.LAST_30_DAYS
            ageDays < 365L -> AgeBucket.MONTHS_AGO
            ageDays < 730L -> AgeBucket.ONE_TO_TWO_YEARS
            else -> AgeBucket.MULTI_YEAR
        }
    }

    fun formatRelativeAge(dateMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val ageDays = ((nowMillis - dateMillis).coerceAtLeast(0L)) / 86_400_000L
        return when {
            ageDays == 0L -> "Today"
            ageDays == 1L -> "Yesterday"
            ageDays < 30L -> "${ageDays}d ago"
            ageDays < 365L -> {
                val months = (ageDays / 30L).coerceAtLeast(1L)
                "${months}mo ago"
            }
            else -> {
                val years = ageDays / 365L
                val remMonths = (ageDays % 365L) / 30L
                if (remMonths > 0L) "${years}y ${remMonths}m ago" else "${years}y ago"
            }
        }
    }

    fun formatHistoricalDate(epochMillis: Long): String {
        val sdf = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
        return sdf.format(Date(epochMillis))
    }
}
