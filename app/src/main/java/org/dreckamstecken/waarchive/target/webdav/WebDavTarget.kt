package org.dreckamstecken.waarchive.target.webdav

import org.dreckamstecken.waarchive.target.BackupTarget
import java.io.InputStream
import java.io.OutputStream

/** Connection settings for one WebDAV/Nextcloud endpoint. */
data class WebDavTargetConfig(
    val id: String,
    val name: String,
    /** Full base URL incl. path, e.g. https://cloud.example.com/remote.php/dav/files/user/WA-Archive */
    val baseUrl: String,
    val username: String,
    val password: String,
    /** Optional sub-folder below the base URL path, e.g. "WA-Archive". */
    val remoteFolder: String = "",
    /** SHA-256 fingerprint (hex) of the accepted server certificate, or null. */
    val trustedFingerprint: String? = null,
    /** "any" or "wifi"; wifi-only targets are skipped on mobile data. */
    val network: String = "any",
    /** "hourly", "daily", or "weekly": interval used by the periodic sync job. */
    val interval: String = "daily",
    /** Hour of day (0-23) when the periodic sync fires for this target. */
    val syncHour: Int = 3,
    /** Old (dated) chat-DB backups to keep on this target. 1..10. */
    val retention: Int = 3,
)

/** Nextcloud / generic WebDAV backup target. */
class WebDavTarget(private val config: WebDavTargetConfig) : BackupTarget {

    override val id: String get() = config.id
    override val name: String get() = config.name
    override val remoteFolder: String get() = config.remoteFolder
    override val baseUrl: String get() = config.baseUrl
    override val network: String get() = config.network
    override val interval: String get() = config.interval
    override val syncHour: Int get() = config.syncHour
    override val retention: Int get() = config.retention

    /**
     * One client per target, reused across all calls: OkHttp keeps the
     * connection (and its TLS session) in its pool, so the 5000-file upload
     * doesn't pay DNS + TCP + TLS handshake for every single file.
     */
    private val client: WebDavClient by lazy {
        WebDavClient(config.baseUrl, config.username, config.password, config.trustedFingerprint)
    }

    override suspend fun exists(): Boolean = runCatching { client.exists("") }.getOrDefault(false)

    override suspend fun upload(remotePath: String, bytes: Long, open: () -> InputStream) {
        client.put(remotePath, bytes, open)
    }

    override suspend fun download(remotePath: String, out: OutputStream) {
        client.get(remotePath, out)
    }

    override suspend fun listRemote(remotePath: String): List<String> =
        client.list(remotePath.ifEmpty { "" })

    override suspend fun delete(remotePath: String) {
        client.delete(remotePath)
    }

    override suspend fun remoteListing(): Map<String, Long> =
        runCatching { client.listAll("") }.getOrDefault(emptyMap())

    override suspend fun freeSpaceBytes(): Long {
        // Nextcloud exposes quota via PROPFIND; generic WebDAV usually does not.
        return -1L
    }
}
