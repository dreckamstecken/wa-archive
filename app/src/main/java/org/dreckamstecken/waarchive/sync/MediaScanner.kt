package org.dreckamstecken.waarchive.sync

import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class MediaItem(
    val uri: String,
    val displayName: String,
    val mediaType: String, // image | video | audio | document
    val sizeBytes: Long,
    val lastModified: Long,
)

/**
 * Finds WhatsApp media and chat databases via MediaStore. No root and no
 * Google services needed.
 *
 * WhatsApp folders differ between WhatsApp and WhatsApp Business, and newer
 * versions use "Android/media/…". The query below matches any path containing
 * "WhatsApp" plus the standard MediaStore collections:
 * - `…/WhatsApp/Media/…` — photos, videos, voice notes, documents
 * - `…/WhatsApp/Databases/…` — encrypted msgstore chat history backups
 */
object MediaScanner {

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
        results
    }

    private fun mimeToType(mime: String?): String = when {
        mime == null -> "document"
        mime.startsWith("image/") -> "image"
        mime.startsWith("video/") -> "video"
        mime.startsWith("audio/") -> "audio"
        else -> "document"
    }
}