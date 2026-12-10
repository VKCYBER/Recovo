package com.example.engine

import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore

data class TrashedMediaItem(
    val contentUri: Uri,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateModifiedMillis: Long,
    val dateExpiresMillis: Long?
)

/**
 * Trick C — Android 11+ (API 30+) System MediaStore Trash Integration.
 *
 * Queries MediaStore with MediaStore.QUERY_ARG_MATCH_TRASHED = MATCH_ONLY to find
 * photos, videos, and audio sitting in Android's native system trash bin, and builds
 * a one-tap native restore PendingIntent via MediaStore.createTrashRequest(..., false).
 */
object MediaStoreTrashScanner {

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun queryTrashedMedia(context: Context): List<TrashedMediaItem> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()

        val results = mutableListOf<TrashedMediaItem>()
        val collections = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        )

        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_EXPIRES
        )

        val queryArgs = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.MediaColumns.DATE_MODIFIED)
            )
            putInt(
                android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION,
                android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            )
        }

        for (collectionUri in collections) {
            try {
                context.contentResolver.query(collectionUri, projection, queryArgs, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val pathCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val modCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    val expCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_EXPIRES)

                    while (cursor.moveToNext() && results.size < 250) {
                        if (idCol < 0) continue
                        val id = cursor.getLong(idCol)
                        val itemUri = ContentUris.withAppendedId(collectionUri, id)
                        val name = if (nameCol >= 0) cursor.getString(nameCol) ?: "trashed_$id" else "trashed_$id"
                        val relPath = if (pathCol >= 0) cursor.getString(pathCol) ?: "System Trash/" else "System Trash/"
                        val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "application/octet-stream" else "application/octet-stream"
                        val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                        val modSec = if (modCol >= 0 && !cursor.isNull(modCol)) cursor.getLong(modCol) else 0L
                        val expSec = if (expCol >= 0 && !cursor.isNull(expCol)) cursor.getLong(expCol) else 0L

                        results.add(
                            TrashedMediaItem(
                                contentUri = itemUri,
                                displayName = name,
                                relativePath = relPath.trimEnd('/') + "/" + name,
                                mimeType = mime,
                                sizeBytes = size,
                                dateModifiedMillis = if (modSec > 0L) modSec * 1000L else System.currentTimeMillis(),
                                dateExpiresMillis = if (expSec > 0L) expSec * 1000L else null
                            )
                        )
                    }
                }
            } catch (_: SecurityException) {
                // Skip if storage permission is not granted yet
            } catch (_: Exception) {
                // Skip collection safely
            }
        }
        return results
    }

    /**
     * Creates Android's native system un-trash confirmation PendingIntent (API 30+).
     */
    fun buildRestoreTrashIntent(context: Context, uris: List<Uri>): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return null
        return try {
            MediaStore.createTrashRequest(context.contentResolver, uris, false)
        } catch (_: Exception) {
            null
        }
    }
}
