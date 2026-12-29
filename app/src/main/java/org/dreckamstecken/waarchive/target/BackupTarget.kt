package org.dreckamstecken.waarchive.target

/**
 * Extension point for backup destinations.
 *
 * Implementations must be safe to call from a coroutine on [kotlinx.coroutines.Dispatchers.IO].
 * Several targets can be registered at once; each one gets its own upload queue.
 */
interface BackupTarget {

    /** Stable unique id, also used as settings key. */
    val id: String

    /** Human readable name shown in the UI, e.g. "Nextcloud (home)". */
    val name: String

    /** Optional sub-folder on the server where files are stored. Empty = target id. */
    val remoteFolder: String get() = ""

    /** Base URL of the server endpoint (for trust checks). Empty when not applicable. */
    val baseUrl: String get() = ""

    /** "any" or "wifi". When "wifi", the target is skipped while on mobile data. */
    val network: String get() = "any"

    /** "hourly", "daily", or "weekly": interval used by the periodic sync job. */
    val interval: String get() = "daily"

    /** Hour of day (0-23) when the periodic sync fires for this target. */
    val syncHour: Int get() = 3

    /**
     * How many *old* (dated) chat-DB backups to keep on this target after a
     * sync. The current `msgstore.db.crypt*` backup is always kept. 1..10.
     */
    val retention: Int get() = 3

    /** True when the target is reachable/configured and can be queued. */
    suspend fun exists(): Boolean

    /** Upload [bytes] to remote path [remotePath]. Creates parent folders if needed. */
    suspend fun upload(remotePath: String, bytes: Long, open: () -> java.io.InputStream)

    /** Download remote file to [out]. Throws if the file does not exist. */
    suspend fun download(remotePath: String, out: java.io.OutputStream)

    /** List remote entries under [remotePath]; names are relative to [remotePath]. */
    suspend fun listRemote(remotePath: String): List<String>

    /** Delete a remote file (no-op when missing). Used by chat-backup retention. */
    suspend fun delete(remotePath: String)

    /**
     * Every file on this target, recursively: relative path → size in bytes
     * (-1 when unknown). Used to diff against local files before uploading.
     */
    suspend fun remoteListing(): Map<String, Long>

    /** Available space in bytes, or -1 when unknown. */
    suspend fun freeSpaceBytes(): Long
}
