package org.dreckamstecken.waarchive.target

import org.dreckamstecken.waarchive.target.webdav.WebDavTarget
import org.dreckamstecken.waarchive.target.webdav.WebDavTargetConfig

/**
 * Holds the active backup targets. Prototype: targets are registered here;
 * a future settings screen will persist and edit them.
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

    /** Default prototype target: Nextcloud at /remote.php/dav/files/<user>/WA-Archive. */
    fun registerDefaults() {
        if (targets.isEmpty()) {
            register(
                WebDavTarget(
                    config = WebDavTargetConfig(
                        id = "nextcloud-default",
                        name = "Nextcloud",
                        baseUrl = "https://nextcloud.example.com/remote.php/dav/files/nextcloud/WA-Archive",
                        username = "nextcloud",
                        password = "change-me",
                    )
                )
            )
        }
    }
}
