package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.os.FileObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

data class ShadowBinStatus(
    val isActive: Boolean = false,
    val watchedFolderCount: Int = 0,
    val shadowItemCount: Int = 0,
    val shadowTotalBytes: Long = 0L,
    val deletedOriginalsProtected: Int = 0
)

data class ShadowBackupEntry(
    val shadowFile: File,
    val originalName: String,
    val originalPath: String,
    val originalDeleted: Boolean
)

/**
 * Trick B — Preventative Background Recycle Bin (FileObserver + Shadow Copy Shield).
 *
 * Monitors high-value folders (DCIM/Camera, Download, Pictures, Pictures/WhatsApp Images,
 * Documents) whenever accessible. When new photos or documents appear, quietly saves a
 * lightweight compressed shadow backup inside context.filesDir/recovo_shadow_bin/ so if the
 * user accidentally deletes the original later, Recovo restores it instantly offline.
 */
class ShadowRecycleBinManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observers = mutableListOf<FileObserver>()

    val shadowDir: File
        get() = File(context.filesDir, "recovo_shadow_bin").apply { mkdirs() }

    private val _status = MutableStateFlow(ShadowBinStatus())
    val status: StateFlow<ShadowBinStatus> = _status.asStateFlow()

    private val supportedExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "pdf", "txt", "md", "mp3", "wav", "m4a", "docx", "zip"
    )

    private val maxShadowEntries = 120
    private val maxRawCopyBytes = 8L * 1024 * 1024 // 8 MB cap for non-image shadow backups

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            false
        }
    }

    fun getTargetWatchDirectories(): List<File> {
        val dirs = mutableListOf<File>()
        if (hasAllFilesAccess()) {
            val root = Environment.getExternalStorageDirectory()
            listOf(
                File(root, "DCIM/Camera"),
                File(root, "Download"),
                File(root, "Pictures"),
                File(root, "Pictures/Screenshots"),
                File(root, "Pictures/WhatsApp Images"),
                File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                File(root, "Documents")
            ).filter { it.exists() && it.isDirectory && it.canRead() }
                .forEach { dirs.add(it) }
        }
        // Always also watch Recovo's own local lab & recycle shield directories
        val appExt = context.getExternalFilesDir(null) ?: context.filesDir
        listOf(
            File(appExt, "Recovo_RecycleShield").apply { mkdirs() }
        ).forEach { dirs.add(it) }

        return dirs.distinctBy { it.absolutePath }
    }

    @Synchronized
    fun startMonitoring() {
        stopMonitoring()
        val dirs = getTargetWatchDirectories()
        val mask = FileObserver.CLOSE_WRITE or
            FileObserver.MOVED_TO or
            FileObserver.DELETE or
            FileObserver.MOVED_FROM

        for (dir in dirs) {
            try {
                val observer = createObserver(dir, mask) { event, relName ->
                    if (relName.isNullOrBlank() || relName.startsWith(".")) return@createObserver
                    val target = File(dir, relName)
                    val cleanEvent = event and FileObserver.ALL_EVENTS
                    if (cleanEvent == FileObserver.CLOSE_WRITE || cleanEvent == FileObserver.MOVED_TO) {
                        scope.launch {
                            captureShadowCopy(target)
                            refreshStatus()
                        }
                    } else if (cleanEvent == FileObserver.DELETE || cleanEvent == FileObserver.MOVED_FROM) {
                        scope.launch { refreshStatus() }
                    }
                }
                observer.startWatching()
                observers.add(observer)
            } catch (_: Exception) {
                // Skip unwritable/inaccessible directory safely
            }
        }
        scope.launch { refreshStatus() }
    }

    @Synchronized
    fun stopMonitoring() {
        observers.forEach { runCatching { it.stopWatching() } }
        observers.clear()
        scope.launch { refreshStatus() }
    }

    /**
     * Immediately snapshots recent files from high-value watched directories into
     * the private Shadow Recycle Bin so accidentally deleted copies can be recovered.
     */
    fun snapshotRecentFilesNow(): Int {
        var captured = 0
        val dirs = getTargetWatchDirectories()
        for (dir in dirs) {
            val recentFiles = dir.listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") && it.length() in 1024L..(25L * 1024 * 1024) }
                ?.sortedByDescending { it.lastModified() }
                ?.take(20)
                ?: continue

            for (file in recentFiles) {
                if (captureShadowCopy(file)) {
                    captured++
                }
            }
        }
        pruneOldShadows()
        refreshStatus()
        return captured
    }

    fun listShadowEntries(): List<ShadowBackupEntry> {
        val entries = mutableListOf<ShadowBackupEntry>()
        val files = shadowDir.listFiles() ?: return entries
        for (file in files) {
            if (!file.isFile || file.name.endsWith(".meta")) continue
            val metaFile = File(shadowDir, "${file.name}.meta")
            val originalPath = if (metaFile.exists()) {
                runCatching { metaFile.readText().trim() }.getOrDefault(file.name)
            } else {
                file.name
            }
            val originalName = File(originalPath).name.ifBlank { file.name }
            val originalDeleted = originalPath.startsWith("/") && !File(originalPath).exists()
            entries.add(
                ShadowBackupEntry(
                    shadowFile = file,
                    originalName = originalName,
                    originalPath = originalPath,
                    originalDeleted = originalDeleted
                )
            )
        }
        return entries.sortedByDescending { it.shadowFile.lastModified() }
    }

    fun refreshStatus() {
        val entries = listShadowEntries()
        val totalBytes = entries.sumOf { it.shadowFile.length() }
        val deletedCount = entries.count { it.originalDeleted }
        _status.value = ShadowBinStatus(
            isActive = observers.isNotEmpty(),
            watchedFolderCount = observers.size,
            shadowItemCount = entries.size,
            shadowTotalBytes = totalBytes,
            deletedOriginalsProtected = deletedCount
        )
    }

    private fun captureShadowCopy(source: File): Boolean {
        if (!source.exists() || !source.isFile || !source.canRead()) return false
        val ext = source.extension.lowercase()
        if (ext !in supportedExtensions) return false
        if (source.length() < 1024L) return false

        val stableKey = "${source.absolutePath.hashCode().toUInt().toString(16)}_${source.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
        val destFile = File(shadowDir, stableKey)
        val metaFile = File(shadowDir, "$stableKey.meta")

        // Skip if already backed up and unmodified
        if (destFile.exists() && destFile.lastModified() >= source.lastModified()) {
            return false
        }

        return try {
            if (ext in setOf("jpg", "jpeg", "png", "webp") && source.length() > 600_000L) {
                // Save a crisp compressed shadow copy (max 1600px) to keep private storage light
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(source.absolutePath, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    var sample = 1
                    while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) {
                        sample *= 2
                    }
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = BitmapFactory.decodeFile(source.absolutePath, decodeOpts)
                    if (bmp != null) {
                        FileOutputStream(destFile).use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        }
                        bmp.recycle()
                        metaFile.writeText(source.absolutePath)
                        return true
                    }
                }
            }

            if (source.length() <= maxRawCopyBytes) {
                source.copyTo(destFile, overwrite = true)
                metaFile.writeText(source.absolutePath)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun pruneOldShadows() {
        val dataFiles = shadowDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".meta") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (dataFiles.size > maxShadowEntries) {
            dataFiles.drop(maxShadowEntries).forEach { old ->
                old.delete()
                File(shadowDir, "${old.name}.meta").delete()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createObserver(
        dir: File,
        mask: Int,
        onEventCallback: (Int, String?) -> Unit
    ): FileObserver {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) = onEventCallback(event, path)
            }
        } else {
            object : FileObserver(dir.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) = onEventCallback(event, path)
            }
        }
    }
}
