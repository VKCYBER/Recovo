package com.example.engine

import android.content.Context
import android.os.Environment
import java.io.File

enum class SourceGroup(val label: String) {
    CAMERA_GALLERY("Camera & Caches"),
    MESSAGING("WhatsApp & Social"),
    ORPHAN_TRASH("LOST.DIR & Trash"),
    REMOVABLE_STORAGE("SD Card / Volumes"),
    LOCAL_VAULT("Shadow & Local")
}

data class DiscoveredSource(
    val id: String,
    val name: String,
    val group: SourceGroup,
    val pathDisplay: String,
    val directory: File? = null,
    val isSystemTrash: Boolean = false,
    val isReadable: Boolean = false,
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val hasThumbdataBlobs: Boolean = false,
    val badge: String = "SOURCE"
)

/**
 * Live On-Device Storage Source Discovery Engine.
 * Probes internal storage, removable SD/OTG volumes, messaging app archives,
 * hidden .thumbnails/.thumbdata caches, LOST.DIR orphan pools, Android 11+ MediaStore
 * System Trash, and Recovo's preventative Shadow Recycle Bin so users can see
 * exactly where recoverable media resides and launch targeted deep scans.
 */
object StorageSourceScanner {

    private val mediaAndCacheExts = setOf(
        "jpg", "jpeg", "png", "webp", "heic", "gif", "bmp",
        "mp4", "mov", "3gp", "mkv", "avi",
        "mp3", "wav", "m4a", "ogg", "opus", "flac",
        "pdf", "zip", "rar", "7z", "doc", "docx",
        "tmp", "bak", "chk", "bin", "cache", "dat", "db", "exo", "vcache"
    )

    fun discoverSources(
        context: Context,
        shadowRecycleBin: ShadowRecycleBinManager,
        hasAllFilesAccess: Boolean
    ): List<DiscoveredSource> {
        val sources = mutableListOf<DiscoveredSource>()

        // 1. Android 11+ Native MediaStore System Trash
        if (MediaStoreTrashScanner.isSupported()) {
            val trashItems = MediaStoreTrashScanner.queryTrashedMedia(context)
            sources.add(
                DiscoveredSource(
                    id = "system_trash",
                    name = "Android System Trash",
                    group = SourceGroup.ORPHAN_TRASH,
                    pathDisplay = "MediaStore · IS_TRASHED = 1",
                    directory = null,
                    isSystemTrash = true,
                    isReadable = true,
                    fileCount = trashItems.size,
                    totalBytes = trashItems.sumOf { it.sizeBytes },
                    hasThumbdataBlobs = false,
                    badge = "API 30+"
                )
            )
        }

        // 2. Preventative Shadow Recycle Bin
        val shadowEntries = shadowRecycleBin.listShadowEntries()
        sources.add(
            DiscoveredSource(
                id = "shadow_bin",
                name = "Shadow Recycle Bin",
                group = SourceGroup.LOCAL_VAULT,
                pathDisplay = "Private FileObserver Backups",
                directory = File(context.filesDir, "recovo_shadow_bin"),
                isReadable = true,
                fileCount = shadowEntries.size,
                totalBytes = shadowEntries.sumOf { it.shadowFile.length() },
                hasThumbdataBlobs = false,
                badge = "LIVE BIN"
            )
        )

        // 3. Local Recovery Lab & Recycle Shield
        val extAppBase = context.getExternalFilesDir(null) ?: context.filesDir
        val labDir = File(extAppBase, "Recovo_RecoveryLab")
        val shieldDir = File(extAppBase, "Recovo_RecycleShield")
        val labProbe = probeDirectory(labDir, maxDepth = 4, maxCount = 250)
        val shieldProbe = probeDirectory(shieldDir, maxDepth = 4, maxCount = 250)
        sources.add(
            DiscoveredSource(
                id = "local_lab_shield",
                name = "Recovery Lab & Recycle Shield",
                group = SourceGroup.LOCAL_VAULT,
                pathDisplay = "App Partition · Local Artifacts",
                directory = extAppBase,
                isReadable = true,
                fileCount = labProbe.count + shieldProbe.count,
                totalBytes = labProbe.bytes + shieldProbe.bytes,
                hasThumbdataBlobs = labProbe.hasThumbdata || shieldProbe.hasThumbdata,
                badge = if (labProbe.hasThumbdata) "THUMBDATA" else "LOCAL"
            )
        )

        // 4. External Storage & Multi-Volume Sources (when All Files Access is granted)
        val primaryRoot = Environment.getExternalStorageDirectory()
        val knownTemplates = listOf(
            SourceTemplate(
                id = "dcim_thumbnails",
                name = "Gallery .thumbnails & .thumbdata",
                group = SourceGroup.CAMERA_GALLERY,
                relPath = "DCIM/.thumbnails",
                badge = "THUMBDATA"
            ),
            SourceTemplate(
                id = "dcim_camera",
                name = "Camera & Global Trash",
                group = SourceGroup.CAMERA_GALLERY,
                relPath = "DCIM",
                badge = "CAMERA"
            ),
            SourceTemplate(
                id = "pictures_cache",
                name = "Pictures & Hidden Caches",
                group = SourceGroup.CAMERA_GALLERY,
                relPath = "Pictures",
                badge = "GALLERY"
            ),
            SourceTemplate(
                id = "whatsapp_modern",
                name = "WhatsApp Media Archive",
                group = SourceGroup.MESSAGING,
                relPath = "Android/media/com.whatsapp/WhatsApp/Media",
                badge = "WHATSAPP"
            ),
            SourceTemplate(
                id = "whatsapp_legacy",
                name = "WhatsApp Legacy & .Shared",
                group = SourceGroup.MESSAGING,
                relPath = "WhatsApp/Media",
                badge = "LEGACY"
            ),
            SourceTemplate(
                id = "whatsapp_business",
                name = "WhatsApp Business Media",
                group = SourceGroup.MESSAGING,
                relPath = "Android/media/com.whatsapp.w4b/WhatsApp Business/Media",
                badge = "WA BIZ"
            ),
            SourceTemplate(
                id = "telegram_media",
                name = "Telegram Media & Cache",
                group = SourceGroup.MESSAGING,
                relPath = "Telegram",
                badge = "TELEGRAM"
            ),
            SourceTemplate(
                id = "telegram_android_media",
                name = "Telegram Android/media",
                group = SourceGroup.MESSAGING,
                relPath = "Android/media/org.telegram.messenger",
                badge = "TELEGRAM"
            ),
            SourceTemplate(
                id = "lost_dir",
                name = "LOST.DIR Orphan Sectors",
                group = SourceGroup.ORPHAN_TRASH,
                relPath = "LOST.DIR",
                badge = "ORPHAN"
            ),
            SourceTemplate(
                id = "hidden_trash",
                name = "Hidden .Trash / .RecycleBin",
                group = SourceGroup.ORPHAN_TRASH,
                relPath = ".Trash",
                badge = "TRASH"
            ),
            SourceTemplate(
                id = "hidden_trash_uid",
                name = "Hidden .Trash-1000",
                group = SourceGroup.ORPHAN_TRASH,
                relPath = ".Trash-1000",
                badge = "TRASH"
            ),
            SourceTemplate(
                id = "windows_recycle_bin",
                name = "Windows Recycle Bin",
                group = SourceGroup.ORPHAN_TRASH,
                relPath = "\$RECYCLE.BIN",
                badge = "TRASH"
            ),
            SourceTemplate(
                id = "recycler",
                name = "Recycle Bin",
                group = SourceGroup.ORPHAN_TRASH,
                relPath = "Recycler",
                badge = "TRASH"
            ),
            SourceTemplate(
                id = "downloads_pool",
                name = "Downloads & Browser Temps",
                group = SourceGroup.ORPHAN_TRASH,
                relPath = "Download",
                badge = "DOWNLOAD"
            ),
            SourceTemplate(
                id = "movies_audio",
                name = "Movies & Recordings",
                group = SourceGroup.CAMERA_GALLERY,
                relPath = "Movies",
                badge = "VIDEO"
            )
        )

        if (hasAllFilesAccess && primaryRoot.exists() && primaryRoot.canRead()) {
            for (tpl in knownTemplates) {
                val dir = File(primaryRoot, tpl.relPath)
                if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
                val probe = probeDirectory(dir, maxDepth = 4, maxCount = 400)
                if (probe.count > 0 || tpl.id in setOf("dcim_thumbnails", "lost_dir", "whatsapp_modern", "dcim_camera")) {
                    sources.add(
                        DiscoveredSource(
                            id = tpl.id,
                            name = tpl.name,
                            group = tpl.group,
                            pathDisplay = "/${tpl.relPath}",
                            directory = dir,
                            isReadable = true,
                            fileCount = probe.count,
                            totalBytes = probe.bytes,
                            hasThumbdataBlobs = probe.hasThumbdata,
                            badge = if (probe.hasThumbdata) "THUMBDATA" else tpl.badge
                        )
                    )
                }
            }

            // 5. Auto-discover Removable SD Card / Secondary Storage Volumes
            val removableRoots = detectRemovableStorageRoots(context, primaryRoot)
            for ((idx, volRoot) in removableRoots.withIndex()) {
                val probe = probeDirectory(volRoot, maxDepth = 4, maxCount = 400)
                sources.add(
                    DiscoveredSource(
                        id = "removable_vol_$idx",
                        name = "Removable Storage (${volRoot.name})",
                        group = SourceGroup.REMOVABLE_STORAGE,
                        pathDisplay = volRoot.absolutePath,
                        directory = volRoot,
                        isReadable = volRoot.canRead(),
                        fileCount = probe.count,
                        totalBytes = probe.bytes,
                        hasThumbdataBlobs = probe.hasThumbdata,
                        badge = "SD / OTG"
                    )
                )
            }
        }

        return sources
    }

    /**
     * Finds mounted removable SD card or USB OTG root directories by inspecting
     * Android's secondary external storage roots from Context.getExternalFilesDirs(null).
     */
    fun detectRemovableStorageRoots(context: Context, primaryRoot: File): List<File> {
        val roots = linkedSetOf<File>()
        val primaryCanonical = runCatching { primaryRoot.canonicalPath }.getOrDefault(primaryRoot.absolutePath)
        val appExternalDirs = context.getExternalFilesDirs(null)
        for (appDir in appExternalDirs) {
            if (appDir == null) continue
            val path = appDir.absolutePath
            val marker = "/Android/data/"
            val idx = path.indexOf(marker)
            if (idx > 0) {
                val volRoot = File(path.substring(0, idx))
                val canonical = runCatching { volRoot.canonicalPath }.getOrDefault(volRoot.absolutePath)
                if (canonical != primaryCanonical && volRoot.exists() && volRoot.isDirectory && volRoot.canRead()) {
                    roots.add(volRoot)
                }
            }
        }
        return roots.toList()
    }

    private data class SourceTemplate(
        val id: String,
        val name: String,
        val group: SourceGroup,
        val relPath: String,
        val badge: String
    )

    private data class DirProbe(
        val count: Int,
        val bytes: Long,
        val hasThumbdata: Boolean
    )

    private fun probeDirectory(dir: File, maxDepth: Int, maxCount: Int): DirProbe {
        if (!dir.exists() || !dir.isDirectory || !dir.canRead()) {
            return DirProbe(0, 0L, false)
        }
        var count = 0
        var bytes = 0L
        var hasThumbdata = false
        try {
            dir.walkTopDown()
                .maxDepth(maxDepth)
                .onEnter { sub ->
                    sub.name != "Recovo_Restored" && sub.name != "recovo_carved"
                }
                .forEach { file ->
                    if (count >= maxCount) return@forEach
                    if (!file.isFile || !file.canRead() || file.length() < 1_024L) return@forEach
                    val nameLower = file.name.lowercase()
                    val ext = file.extension.lowercase()
                    if (nameLower.contains("thumbdata")) {
                        hasThumbdata = true
                        count++
                        bytes += file.length()
                    } else if (ext in mediaAndCacheExts || !file.name.contains('.') || nameLower.startsWith(".trashed-")) {
                        count++
                        bytes += file.length()
                    }
                }
        } catch (_: Exception) {
            // Skip restricted subfolders cleanly
        }
        return DirProbe(count, bytes, hasThumbdata)
    }
}
