package com.example.engine

data class SourceAttribution(
    val sourceApp: String,
    val cameraDevice: String?,
    val recoveryMethod: String
)

/**
 * Forensic Source Attribution & Origin Fingerprinter.
 * Traces where a recovered file originally came from using directory ancestry,
 * app-specific filename conventions (WhatsApp WA-IDs, Telegram, Instagram, Camera,
 * Screenshots, Voice Recorders, LOST.DIR), and embedded EXIF camera Make/Model strings.
 */
object SourceAttributionEngine {

    private val waFilenameRegex = Regex("^(?:IMG|VID|AUD|PTT|DOC|STK)-\\d{8}-WA\\d+", RegexOption.IGNORE_CASE)
    private val cameraFilenameRegex = Regex("^(?:IMG|PXL|VID|DSC|MVIMG|PANO|BURST)[_-]?\\d{6,8}", RegexOption.IGNORE_CASE)

    private val knownCameraTokens = listOf(
        "Pixel 9", "Pixel 8", "Pixel 7", "Pixel 6", "Pixel 5", "Pixel 4", "Pixel",
        "SM-S9", "SM-S8", "SM-G9", "SM-A5", "SM-N9", "Galaxy", "SAMSUNG",
        "iPhone 16", "iPhone 15", "iPhone 14", "iPhone 13", "iPhone",
        "Xiaomi", "Redmi", "POCO", "OnePlus", "OPPO", "vivo", "Nothing Phone",
        "SONY", "Canon", "NIKON", "FUJIFILM", "GoPro", "DJI", "Recovo Lab"
    )

    fun attribute(
        fileName: String,
        path: String,
        originTag: String,
        signatureId: String?,
        headerBuffer: ByteArray,
        isCarvedStream: Boolean,
        isSystemTrash: Boolean,
        extensionRepaired: Boolean,
        trailerValid: Boolean,
        headerOffsetShifted: Boolean = false
    ): SourceAttribution {
        val pathLower = path.lowercase()
        val nameLower = fileName.lowercase()
        val originLower = originTag.lowercase()

        val cameraDevice = extractExifCameraModel(headerBuffer)

        val sourceApp = when {
            pathLower.contains("com.whatsapp.w4b") || pathLower.contains("whatsapp business") -> "WhatsApp Business"
            pathLower.contains("whatsapp") || waFilenameRegex.containsMatchIn(fileName) -> "WhatsApp"
            pathLower.contains("telegram") || nameLower.startsWith("tg_") -> "Telegram"
            pathLower.contains("instagram") || nameLower.startsWith("insta") -> "Instagram"
            pathLower.contains("snapchat") -> "Snapchat"
            pathLower.contains("messenger") || nameLower.startsWith("fb_img_") -> "Messenger / FB"
            pathLower.contains("screenshot") || nameLower.startsWith("screenshot") -> "Screenshots"
            pathLower.contains("screenrecord") || nameLower.startsWith("screen_") -> "Screen Recorder"
            pathLower.contains("recordings") || pathLower.contains("callrecord") || nameLower.contains("voice_memo") -> "Voice Recorder"
            pathLower.contains("lost.dir") || originLower.contains("lost.dir") -> "LOST.DIR Orphan"
            isSystemTrash || originLower.contains("system trash") -> "Android Trash"
            originLower.contains("shadow") -> "Shadow Bin"
            pathLower.contains("thumbdata") || pathLower.contains(".thumbnails") || isCarvedStream -> "Gallery Cache"
            pathLower.contains("download") -> "Downloads"
            pathLower.contains("dcim/camera") || cameraDevice != null || cameraFilenameRegex.containsMatchIn(fileName) -> "Camera"
            pathLower.contains("documents") || signatureId == "pdf" -> "Documents"
            originLower.contains("saf") -> "Mounted Folder"
            else -> "Device Storage"
        }

        val recoveryMethod = when {
            isSystemTrash -> "MediaStore Un-Trash"
            originLower.contains("shadow") -> "Shadow Snapshot"
            isCarvedStream && signatureId in setOf("mp4", "3gp", "m4a") -> "MP4 Atom Carver"
            isCarvedStream && signatureId == "mp3" -> "MP3 Frame Carver"
            isCarvedStream && (pathLower.contains(".db") || pathLower.contains(".sqlite")) -> "SQLite BLOB Carve"
            isCarvedStream -> "Chunked Stream Carve"
            headerOffsetShifted -> "Header Offset Sync"
            pathLower.contains("lost.dir") -> "Orphan Sector Magic"
            !trailerValid -> "Clipped Stream Repairable"
            extensionRepaired -> "Extension & Magic Fix"
            else -> "Direct Signature Match"
        }

        return SourceAttribution(
            sourceApp = sourceApp,
            cameraDevice = cameraDevice,
            recoveryMethod = recoveryMethod
        )
    }

    /**
     * Scans the first 24 KB of image/video headers for ASCII camera Make/Model/Software tags.
     */
    private fun extractExifCameraModel(bytes: ByteArray): String? {
        if (bytes.size < 32) return null
        val scanLen = minOf(bytes.size, 24_576)
        val ascii = String(bytes, 0, scanLen, Charsets.ISO_8859_1)
        for (token in knownCameraTokens) {
            val idx = ascii.indexOf(token, ignoreCase = true)
            if (idx >= 0) {
                val end = (idx + 28).coerceAtMost(ascii.length)
                val rawSlice = ascii.substring(idx, end)
                    .takeWhile { it.code in 32..126 }
                    .trim()
                if (rawSlice.length >= 3) {
                    return rawSlice.take(26)
                }
            }
        }
        return null
    }
}
