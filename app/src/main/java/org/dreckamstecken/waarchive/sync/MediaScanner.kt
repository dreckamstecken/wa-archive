package org.dreckamstecken.waarchive.sync

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class MediaItem(
    val file: File,
    val mediaType: String, // image | video | audio | document
) {
    val displayName: String get() = file.name
    val sizeBytes: Long get() = file.length()

    /** Unix time in seconds — same unit MediaStore's DATE_MODIFIED uses. */
    val lastModified: Long get() = file.lastModified() / 1000L
}

/**
 * Finds WhatsApp media by walking the WhatsApp folders directly instead of
 * relying on MediaStore. MediaStore misses whole categories (e.g. the
 * `.crypt*` chat-DB backups and anything WhatsApp keeps out of its index),
 * while a plain File walk sees everything on disk.
 *
 * WhatsApp roots differ between WhatsApp and WhatsApp Business, and newer
 * versions use the scoped-storage layout:
 * - `/sdcard/Android/media/com.whatsapp/WhatsApp/`
 * - `/sdcard/Android/media/com.whatsapp.waBusiness/WhatsApp Business/`
 * - `/sdcard/WhatsApp/` (legacy pre-scoped-storage)
 *
 * Reading the folders needs MANAGE_EXTERNAL_STORAGE on API 30+; without it
 * [scanWhatsApp] falls back to a MediaStore query so the app still works.
 */
object MediaScanner {

    /** WhatsApp roots walked directly, relative to external storage. */
    private val WHATSAPP_ROOTS = listOf(
        "Android/media/com.whatsapp/WhatsApp",
        "Android/media/com.whatsapp.waBusiness/WhatsApp Business",
        "WhatsApp", // legacy pre-scoped-storage layout
    )

    suspend fun scanWhatsApp(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        val walk = scanFileWalk()
        if (walk.isNotEmpty() || hasAllFilesAccess()) {
            walk
        } else {
            // No all-files permission: MediaStore is the only way in.
            scanViaMediaStore(context)
        }
    }

    private fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /**
     * Walks every WhatsApp root and classifies files by extension. This
     * covers images, videos, voice notes, documents and the `.crypt*`
     * chat-DB backups in one pass — nothing depends on an index being
     * up to date.
     */
    private fun scanFileWalk(): List<MediaItem> {
        val root = Environment.getExternalStorageDirectory()
        val results = mutableListOf<MediaItem>()
        val seen = mutableSetOf<String>()
        for (rel in WHATSAPP_ROOTS) {
            val dir = File(root, rel)
            if (!dir.isDirectory) continue
            dir.walkTopDown()
                // Skip marker files and the deleted-media folder.
                .onEnter { it.name != ".nomedia" && it.name != ".Trash" }
                .forEach { file ->
                    if (file.isFile && seen.add(file.absolutePath)) {
                        results += MediaItem(file, typeFor(file.name))
                    }
                }
        }
        return results
    }

    /** Extension → archive folder. Unknown extensions count as documents. */
    private fun typeFor(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "avif",
            "tif", "tiff", "dng" -> "image"
            "mp4", "3gp", "3gpp", "mov", "mkv", "avi", "webm", "wmv", "mpg", "mpeg" -> "video"
            "opus", "ogg", "oga", "mp3", "m4a", "m4r", "aac", "amr", "awb", "wav",
            "flac", "mid", "xmf", "mxmf", "rtttl", "rtx", "ota", "imy", "ttza",
            "wma", "mka" -> "audio"
            else -> "document"
        }

    /**
     * Fallback scan without all-files access: asks MediaStore for everything
     * under a WhatsApp folder. Less complete than the file walk (misses
     * un-indexed files) but needs no special permission.
     */
    private fun scanViaMediaStore(context: Context): List<MediaItem> {
        val results = mutableListOf<MediaItem>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.MIME_TYPE,
            ),
            "${MediaStore.Files.FileColumns.DATA} LIKE ?",
            arrayOf("%WhatsApp/%"),
            null,
        )?.use { cursor ->
            val iData = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
            val iMime = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            while (cursor.moveToNext()) {
                val path = cursor.getString(iData) ?: continue
                val file = File(path)
                if (file.isFile) results += MediaItem(file, mimeToType(cursor.getString(iMime)))
            }
        }
        return results
    }

    private fun mimeToType(mime: String?): String = when {
        mime == null -> "document"
        mime.startsWith("image/") -> "image"
        mime.startsWith("video/") -> "video"
        mime.startsWith("audio/") -> "audio"
        else -> "document"
    }
}