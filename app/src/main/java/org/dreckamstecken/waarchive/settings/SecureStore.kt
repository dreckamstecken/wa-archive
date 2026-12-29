package org.dreckamstecken.waarchive.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import org.json.JSONObject

/** Persisted configuration of one backup target, as stored in [SecureStore]. */
data class TargetEntry(
    val id: String,
    /** Target type discriminator, e.g. "webdav". More types will follow (SMB, SFTP, USB, S3). */
    val type: String,
    val name: String,
    val url: String,
    val username: String,
    val password: String,
    /** Optional sub-folder on the server, e.g. "WA-Archive". Empty = base URL path. */
    val remoteFolder: String,
    /** "any" or "wifi": when "wifi", the target is skipped on mobile data. */
    val network: String,
    /** "hourly" (runs at [syncHour]), "daily" (at [syncHour]), or "weekly" (Mon, at [syncHour]). */
    val interval: String,
    /** Hour of day (0-23) when the periodic sync fires for this target. */
    val syncHour: Int,
    /** How many *old* (dated) chat-DB backups to keep on the target. The
     *  current `msgstore.db.crypt*` backup is always kept. Range 1..10. */
    val retention: Int,
)

/**
 * Stores target configs (including passwords) in encrypted shared preferences.
 * Falls back to plain preferences if the Keystore-backed store is unavailable,
 * so the app stays usable on exotic devices.
 */
object SecureStore {

    private const val PREFS_FILE = "wa_archive_targets"
    private const val FP_PREFIX = "fp_"

    @Volatile
    private var prefs: SharedPreferences? = null

    private fun get(context: Context): SharedPreferences {
        prefs?.let { return it }
        synchronized(this) {
            prefs?.let { return it }
            val created = runCatching {
                // security-crypto 1.0.0 API: create(fileName, masterKeyAlias, context, ...)
                val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                EncryptedSharedPreferences.create(
                    PREFS_FILE,
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            }.recoverCatching { context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE) }
                .getOrThrow()
            prefs = created
            return created
        }
    }

    fun targets(context: Context): List<TargetEntry> = get(context).all
        .mapNotNull { (_, value) ->
            val raw = value as? String ?: return@mapNotNull null
            runCatching { raw.fromJson() }.getOrNull()
        }
        .sortedBy { it.name }

    fun save(context: Context, entry: TargetEntry) {
        get(context).edit().putString(entry.id, entry.toJson()).apply()
    }

    fun delete(context: Context, id: String) {
        get(context).edit().remove(id).apply()
    }

    /** SHA-256 fingerprint of the TLS certificate the user accepted for [host], or null. */
    fun trustedFingerprint(context: Context, host: String): String? =
        get(context).getString(FP_PREFIX + host, null)

    fun trustFingerprint(context: Context, host: String, fingerprint: String) {
        get(context).edit().putString(FP_PREFIX + host, fingerprint).apply()
    }

    private fun TargetEntry.toJson(): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("name", name)
        put("url", url)
        put("username", username)
        put("password", password)
        put("remoteFolder", remoteFolder)
        put("network", network)
        put("interval", interval)
        put("syncHour", syncHour.toLong())
        put("retention", retention.toLong())
    }.toString()

    private fun String.fromJson(): TargetEntry = JSONObject(this).let { o ->
        TargetEntry(
            id = o.getString("id"),
            type = o.optString("type", "webdav"),
            name = o.getString("name"),
            url = o.getString("url"),
            username = o.getString("username"),
            password = o.getString("password"),
            remoteFolder = o.optString("remoteFolder", ""),
            network = o.optString("network", "any"),
            interval = o.optString("interval", "daily"),
            syncHour = o.optInt("syncHour", 3),
            retention = o.optInt("retention", 3).coerceIn(1, 10),
        )
    }
}