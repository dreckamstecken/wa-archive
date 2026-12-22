package org.dreckamstecken.waarchive.sync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.dreckamstecken.waarchive.R
import org.dreckamstecken.waarchive.data.AppDatabase
import org.dreckamstecken.waarchive.data.ArchivedFile
import org.dreckamstecken.waarchive.target.BackupTarget
import org.dreckamstecken.waarchive.target.TargetRegistry
import org.dreckamstecken.waarchive.util.Logger

/**
 * Core sync logic: find WhatsApp media, upload everything not yet archived
 * to every registered target. Each target keeps its own record of remote
 * paths so re-syncs stay cheap.
 */
object SyncManager {

    suspend fun sync(
        context: Context,
        targetIds: Set<String>? = null,
        onStatus: (String) -> Unit = {},
        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
        onError: (String) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        TargetRegistry.load(context)
        val db = AppDatabase.get(context).archivedFileDao()
        // Per-target network constraint: "wifi" targets are skipped while
        // the phone is on mobile data, so re-syncs stay cheap.
        val wifiAvailable = isWifiConnected(context)
        val targets = TargetRegistry.all
            .filter { targetIds == null || it.id in targetIds }
            .filter { target -> target.network != "wifi" || wifiAvailable }
        if (targets.isEmpty()) {
            onStatus(context.getString(R.string.status_no_targets))
            return@withContext 0
        }

        onStatus(context.getString(R.string.status_scanning))
        val items = MediaScanner.scanWhatsApp(context)
        Logger.log("sync", "Scan found ${items.size} media items")

        var uploaded = 0
        var failed = 0
        var lastError = ""
        for ((index, item) in items.withIndex()) {
            // MediaStore URIs are not stable across reboots/rescans, so fall
            // back to matching name+size to avoid re-uploading known files.
            val known = db.find(item.uri) ?: db.findBySignature(item.displayName, item.sizeBytes)
            val registeredIds = targets.map { it.id }.toSet()
            if (known != null && known.sizeBytes == item.sizeBytes &&
                known.remotePaths.keys.containsAll(registeredIds)
            ) continue

            currentCoroutineContext().ensureActive()
            onProgress(index + 1, items.size)
            onStatus(
                context.getString(
                    R.string.status_uploading,
                    index + 1,
                    items.size,
                    item.displayName,
                )
            )
            val remotePaths = mutableMapOf<String, String>()
            var itemError = ""
            for (target in targets) {
                val remotePath = remotePathFor(target, item)
                retryUpload {
                    context.contentResolver.openInputStream(uriOf(item.uri))?.use { input ->
                        target.upload(remotePath, item.sizeBytes) { input }
                    }
                }.onSuccess { remotePaths[target.id] = remotePath }
                    .onFailure {
                        Logger.log("sync", "Upload failed (${target.name} → $remotePath): ${it.javaClass.simpleName}: ${it.message}")
                        itemError = "${target.name}: ${it.message ?: it.javaClass.simpleName}"
                    }
            }

            if (remotePaths.isNotEmpty()) {
                db.upsert(
                    ArchivedFile(
                        contentUri = item.uri,
                        displayName = item.displayName,
                        mediaType = item.mediaType,
                        sizeBytes = item.sizeBytes,
                        lastModified = item.lastModified,
                        remotePaths = remotePaths,
                    )
                )
                uploaded++
            }
            if (remotePaths.size < targets.size) {
                failed++
                lastError = itemError.ifEmpty { lastError }
                // Surface the error right away instead of only in the final
                // summary, so failures are visible while the sync continues.
                onError(itemError.ifEmpty { context.getString(R.string.status_syncing) })
            }
        }
        val summary = if (failed > 0) {
            context.getString(R.string.status_done_with_errors, items.size, uploaded, failed, lastError)
        } else {
            context.getString(R.string.status_done, items.size, uploaded)
        }
        onStatus(summary)
        uploaded
    }

    /** Remote layout: <remoteFolder>/<type>/<sanitised name>; folder defaults to the target name. */
    private fun remotePathFor(target: BackupTarget, item: MediaItem): String {
        val fallback = target.name.ifEmpty { target.id }
        val folder = target.remoteFolder.trim().trim('/').ifEmpty { fallback }
        val safeName = item.displayName
            .replace(Regex("""[^\w.\- ]"""), "_")
            .trim()
            .ifEmpty { "unnamed" }
        return "$folder/${item.mediaType}/$safeName"
    }

    private fun uriOf(uri: String) = android.net.Uri.parse(uri)

    private fun isWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * Upload with retry and exponential backoff. Large videos and locked
     * files (HTTP 423) fail transiently; a second attempt usually gets
     * through, and the failure is only reported after all attempts.
     */
    private suspend fun retryUpload(attempts: Int = 3, block: suspend () -> Unit): Result<Unit> {
        var last: Throwable? = null
        for (attempt in 0 until attempts) {
            runCatching { block() }
                .onSuccess { return Result.success(Unit) }
                .onFailure { last = it }
            if (attempt < attempts - 1) {
                currentCoroutineContext().ensureActive()
                delay(2000L * (1L shl attempt))
            }
        }
        return Result.failure(last ?: IllegalStateException("upload failed"))
    }
}