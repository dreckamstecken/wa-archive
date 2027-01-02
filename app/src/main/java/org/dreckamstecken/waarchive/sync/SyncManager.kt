package org.dreckamstecken.waarchive.sync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

    /**
     * How many files upload at the same time. Per-file round trips (TLS
     * session reuse, MKCOL, PUT headers) dominate wall time on LAN Wi-Fi,
     * so a handful of parallel uploads uses the connection far better
     * than strictly sequential ones.
     */
    private const val UPLOAD_CONCURRENCY = 4

    /** Outcome of one sync run; the UI/notification build their text from it. */
    data class SyncResult(
        val found: Int,
        val uploaded: Int,
        val failed: Int,
        val lastError: String,
        /** Pre-baked status text overriding the summary (no targets / nothing new). */
        val note: String? = null,
    )

    suspend fun sync(
        context: Context,
        targetIds: Set<String>? = null,
        onStatus: (String) -> Unit = {},
        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
        onError: (String) -> Unit = {},
    ): SyncResult = withContext(Dispatchers.IO) {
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
            return@withContext SyncResult(0, 0, 0, "", context.getString(R.string.status_no_targets))
        }

        // Phase 1: local scan.
        onStatus(context.getString(R.string.status_scanning))
        val items = MediaScanner.scanWhatsApp(context)
        Logger.log("sync", "Scan found ${items.size} media items")

        // Phase 2: one PROPFIND per target so files already on the server are
        // skipped before any upload starts (fixes double transfers after
        // reinstalls or DB loss).
        val remoteListings = targets.associate { it.id to it.remoteListing() }
        Logger.log("sync", "Server listings: " + remoteListings.mapValues { it.value.size })

        // Phase 3: diff local vs server vs local DB — what actually needs uploading?
        val pending = mutableListOf<Pair<MediaItem, List<BackupTarget>>>()
        for (item in items) {
            val toUpload = targets.filter { target ->
                val remotePath = remotePathFor(target, item)
                val serverSize = remoteListings[target.id]?.get(remotePath)
                if (serverSize != null && serverSize > 0L && serverSize == item.sizeBytes) {
                    false // confirmed on the server with a matching size
                } else {
                    // Not (visibly) on the server — trust the local DB when
                    // it records this file as already uploaded. Keeps a
                    // cancelled run resumable even when the PROPFIND listing
                    // came back empty or failed.
                    val known = db.find(item.file.absolutePath)
                        ?: db.findBySignature(item.displayName, item.sizeBytes)
                    known == null ||
                        known.sizeBytes != item.sizeBytes ||
                        known.remotePaths[target.id] != remotePath
                }
            }
            if (toUpload.isEmpty()) {
                // Already on the server — record it locally so the next sync's
                // dedupe is a cheap DB lookup.
                val known = db.find(item.file.absolutePath)
                    ?: db.findBySignature(item.displayName, item.sizeBytes)
                if (known == null) {
                    db.upsert(
                        ArchivedFile(
                            contentUri = item.file.absolutePath,
                            displayName = item.displayName,
                            mediaType = item.mediaType,
                            sizeBytes = item.sizeBytes,
                            lastModified = item.lastModified,
                            remotePaths = targets.associate { it.id to remotePathFor(it, item) },
                        )
                    )
                }
                continue
            }
            pending += item to toUpload
        }
        Logger.log("sync", "Pending uploads: ${pending.size} of ${items.size}")

        // Retention: keep only the newest N *dated* chat-DB backups on each
        // target and delete older ones server-side. Runs on every sync (also
        // when nothing new is pending, e.g. after the user lowered retention).
        // The current `msgstore.db.crypt*` (no date) is never pruned.
        for (target in targets) {
            val keep = target.retention.coerceAtLeast(1)
            val dated = remoteListings[target.id].orEmpty().keys
                .mapNotNull { path ->
                    DATED_BACKUP_REGEX.find(path.substringAfterLast('/'))
                        ?.let { path to it.groupValues[1] }
                }
                .sortedByDescending { it.second }
            val stale = dated.drop(keep)
            if (stale.isNotEmpty()) {
                Logger.log("sync", "Retention (${target.name}): pruning ${stale.size} old chat backup(s)")
                stale.forEach { (path, _) -> runCatching { target.delete(path) } }
            }
        }

        if (pending.isEmpty()) {
            val nothingNew = context.getString(R.string.status_nothing_new)
            onStatus(nothingNew)
            return@withContext SyncResult(items.size, 0, 0, "", nothingNew)
        }

        // Phase 4: upload only what the diff marked as new/changed. Progress
        // counts run over the pending items, not the full scan. Items upload
        // with bounded concurrency (see [UPLOAD_CONCURRENCY]); counters are
        // therefore atomic, not plain vars.
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val uploaded = java.util.concurrent.atomic.AtomicInteger(0)
        val failed = java.util.concurrent.atomic.AtomicInteger(0)
        val lastError = java.util.concurrent.atomic.AtomicReference("")
        val uploadSlots = Semaphore(UPLOAD_CONCURRENCY)
        coroutineScope {
            pending.map { entry ->
                async {
                    val (item, toUpload) = entry
                    currentCoroutineContext().ensureActive()
                    uploadSlots.withPermit {
                        val index = done.incrementAndGet()
                        onProgress(index, pending.size)
                        onStatus(
                            context.getString(
                                R.string.status_uploading,
                                index,
                                pending.size,
                                item.displayName,
                            )
                        )
                        val remotePaths = mutableMapOf<String, String>()
                        var itemError = ""
                        for (target in toUpload) {
                            val remotePath = remotePathFor(target, item)
                            retryUpload {
                                item.file.inputStream().use { input ->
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
                                    contentUri = item.file.absolutePath,
                                    displayName = item.displayName,
                                    mediaType = item.mediaType,
                                    sizeBytes = item.sizeBytes,
                                    lastModified = item.lastModified,
                                    remotePaths = remotePaths,
                                )
                            )
                            uploaded.incrementAndGet()
                        }
                        if (remotePaths.size < toUpload.size) {
                            failed.incrementAndGet()
                            lastError.set(itemError.ifEmpty { lastError.get() })
                            // Surface the error right away instead of only in the final
                            // summary, so failures are visible while the sync continues.
                            onError(itemError.ifEmpty { context.getString(R.string.status_syncing) })
                        }
                    }
                }
            }.awaitAll()
        }

        SyncResult(items.size, uploaded.get(), failed.get(), lastError.get())
    }

    /** Matches dated chat-DB backup names like `msgstore-2026-05-04.1.db.crypt14`. */
    private val DATED_BACKUP_REGEX = Regex("""msgstore-(\d{4}-\d{2}-\d{2})\.\d+\.db\.crypt\d+""")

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