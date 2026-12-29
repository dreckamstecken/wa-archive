package org.dreckamstecken.waarchive.target

import android.content.Context
import org.dreckamstecken.waarchive.settings.SecureStore
import org.dreckamstecken.waarchive.target.webdav.WebDavTarget
import org.dreckamstecken.waarchive.target.webdav.WebDavTargetConfig

/**
 * Holds the active backup targets. Configs (including passwords) live in
 * [SecureStore]; [load] rebuilds the live targets from there.
 */
object TargetRegistry {

    private val targets = mutableMapOf<String, BackupTarget>()

    val all: List<BackupTarget> get() = targets.values.toList()

    fun register(target: BackupTarget) {
        targets[target.id] = target
    }

    fun unregister(id: String) {
        targets.remove(id)
    }

    /** Rebuilds the live targets from the encrypted store. */
    fun load(context: Context) {
        targets.clear()
        SecureStore.targets(context).forEach { entry ->
            when (entry.type) {
                "webdav" -> register(
                    WebDavTarget(
                        WebDavTargetConfig(
                            id = entry.id,
                            name = entry.name,
                            baseUrl = entry.url,
                            username = entry.username,
                            password = entry.password,
                            remoteFolder = entry.remoteFolder,
                            trustedFingerprint = SecureStore.trustedFingerprint(
                                context, runCatching { java.net.URI(entry.url).host }.getOrNull() ?: entry.url
                            ),
                            network = entry.network,
                            interval = entry.interval,
                            syncHour = entry.syncHour,
                            retention = entry.retention.coerceIn(1, 10),
                        )
                    )
                )
                // SMB, SFTP, USB, S3 types will be added here later.
            }
        }
    }
}
