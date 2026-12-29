package org.dreckamstecken.waarchive.sync

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class MediaItem(
    val uri: String,
    val displayName: String,
    val mediaType: String, // image | video | audio | document
    val sizeBytes: Long,
    val lastModified: Long,
)

/**
 * Finds WhatsApp media and chat databases via MediaStore plus a direct File
 * scan of the WhatsApp Databases folders. No root and no Google services
 * needed.
 *
 * WhatsApp folders differ between WhatsApp and WhatsApp Business, and newer
 * versions use "Android/media/…". The MediaStore query matches any path
 * containing "WhatsApp" plus the standard MediaStore collections:
 * - `…/WhatsApp/Media/…` — photos, videos, voice notes, documents
 *
 * The `.crypt14`/`.crypt15` chat-DB backups are NOT indexed by MediaStore,
 * so [scanDatabases] reads the known Databases folders directly (needs
 * MANAGE_EXTERNAL_STORAGE on API 30+).
 */
object MediaScanner {

    /** Databases folders scanned directly, relative to external storage. */
    private val DATABASES_DIRS = listOf(
        "Android/media/com.whatsapp/WhatsApp/Databases",
        "Android/media/com.whatsapp.waBusiness/WhatsApp Business/Databases",
        "WhatsApp/Databases", // legacy pre-scoped-storage layout
    )

    suspend fun scanWhatsApp(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        val results = mutableListOf<MediaItem>()
        val collections = listOf(
            MediaStore.Files.getContentUri("external"),
        )
        for (collection in collections) {
            val selection =
                "${MediaStore.Files.FileColumns.DATA} LIKE ? OR " +
                "${MediaStore.Files.FileColumns.DATA} LIKE ?"
            val args = arrayOf("%WhatsApp/Media%", "%WhatsApp/Databases%")
            context.contentResolver.query(
                collection,
                arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.MIME_TYPE,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATE_MODIFIED,
                    MediaStore.Files.FileColumns.DATA,
                ),
                selection,
                args,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val iId = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iName = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val iMime = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val iSize = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val iDate = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                while (cursor.moveToNext()) {
                    val uri = "${collection}/${cursor.getLong(iId)}"
                    results += MediaItem(
                        uri = uri,
                        displayName = cursor.getString(iName) ?: "unknown",
                        mediaType = mimeToType(cursor.getString(iMime)),
                        sizeBytes = cursor.getLong(iSize),
                        lastModified = cursor.getLong(iDate),
                    )
                }
            }
        }
        scanDatabases(context, results)
        results
    }

    /**
     * File-based scan of the WhatsApp Databases folders. The `.crypt14`/
     * `.crypt15` chat-DB backups are invisible to MediaStore, so they are
     * picked up here as `document` items with a plain file URI. No-op when
     * the all-files permission is missing or a folder does not exist.
     */
    private fun scanDatabases(context: Context, results: MutableList<MediaItem>) {
        val root = Environment.getExternalStorageDirectory()
        DATABASES_DIRS.forEach { rel ->
            val dir = File(root, rel)
            if (!dir.isDirectory) return@forEach
            val files = dir.listFiles { f ->
                f.isFile && f.name.startsWith("msgstore") && f.name.contains(".crypt")
            } ?: return@forEach
            files.forEach { file ->
                // Skip files MediaStore already delivered under the same name.
                if (results.any { it.displayName == file.name }) return@forEach
                results += MediaItem(
                    uri = Uri.fromFile(file).toString(),
                    displayName = file.name,
                    mediaType = "document",
                    sizeBytes = file.length(),
                    lastModified = file.lastModified() / 1000L,
                )
            }
            Log.d("wa-archive", "scanDatabases: ${dir.path} -> ${files.size} files")
        }
    }

    private fun mimeToType(mime: String?): String = when {
        mime == null -> "document"
        mime.startsWith("image/") -> "image"
        mime.startsWith("video/") -> "video"
        mime.startsWith("audio/") -> "audio"
        else -> "document"
    }
}