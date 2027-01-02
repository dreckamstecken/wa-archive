package org.dreckamstecken.waarchive.target.webdav

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Minimal WebDAV client built on OkHttp — no reflection hacks, arbitrary
 * methods (PROPFIND/MKCOL) supported natively. Apache 2.0, F-Droid friendly.
 *
 * Supports the subset needed for backups: PROPFIND (exists/list), MKCOL, PUT, GET, DELETE.
 */
class WebDavClient(
    private val baseUrl: String,
    private val username: String,
    private val password: String,
    /** SHA-256 fingerprint (hex, no colons) the user accepted for this host, or null. */
    private val trustedFingerprint: String? = null,
) {

    private val trustManager: X509TrustManager = buildTrustManager()

    /**
     * Memoised DNS results. The phone's resolver fails for the target host,
     * so without caching every new connection would pay the same failed
     * lookup again; with it, repeat lookups are free.
     */
    private val dnsCache = java.util.concurrent.ConcurrentHashMap<String, List<InetAddress>>()

    /** Directories already created/confirmed, so PUTs skip redundant MKCOLs. */
    private val knownDirs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(java.time.Duration.ofSeconds(30))
        .readTimeout(java.time.Duration.ofSeconds(60))
        .writeTimeout(java.time.Duration.ofMinutes(2))
        // The phone's DNS resolver failed to resolve the target host on-device
        // (UnknownHostException), so fall back to the server's LAN IP. Safe
        // because the TOFU fingerprint pins the server identity anyway.
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                dnsCache.getOrPut(hostname) { resolveWithFallback(hostname) }
        })
        .sslSocketFactory(
            SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(trustManager), null)
            }.socketFactory,
            trustManager,
        )
        .hostnameVerifier { host, session -> acceptableHost(host, session) }
        .build()

    /**
     * Hostname check for the target URL. IP literals are accepted outright
     * (the TOFU fingerprint pins the server identity anyway); DNS names must
     * match a SAN or CN entry of the server certificate.
     */
    private fun acceptableHost(host: String, session: javax.net.ssl.SSLSession): Boolean {
        if (host.contains(':') || host.all { c -> c.isDigit() || c == '.' }) return true
        val leaf = session.peerCertificates.firstOrNull() as? X509Certificate ?: return false
        val names = leaf.subjectAlternativeNames
            ?.filter { it[0] == 2 }
            ?.mapNotNull { it.getOrNull(1) as? String }
            .orEmpty()
            .ifEmpty { listOfNotNull(cnOf(leaf)) }
        return names.any { matches(it, host) }
    }

    /** Wildcard-aware hostname match (`*.example.com` matches `a.example.com`). */
    private fun matches(pattern: String, host: String): Boolean {
        if (pattern.equals(host, ignoreCase = true)) return true
        if (!pattern.startsWith("*.")) return false
        val suffix = pattern.substring(2).lowercase()
        val h = host.lowercase()
        val dot = h.indexOf('.')
        return dot in 1 until h.length && h.substring(dot + 1) == suffix
    }

    private fun cnOf(cert: X509Certificate): String? =
        cert.subjectX500Principal.name
            .split(',')
            .map { it.trim() }
            .firstOrNull { it.startsWith("CN=") }
            ?.removePrefix("CN=")
            ?.takeIf { it.isNotEmpty() }

    /**
     * Trust manager that accepts the server cert only when its SHA-256
     * fingerprint matches the one stored for this host (TOFU trust).
     */
    private fun buildTrustManager(): X509TrustManager {
        val default = defaultTrustManager()
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                default.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val fp = fingerprint(chain[0].encoded)
                if (trustedFingerprint != null && fp.equals(trustedFingerprint, ignoreCase = true)) return
                val cause = if (trustedFingerprint == null)
                    "certificate not trusted yet"
                else
                    "fingerprint changed (expected $trustedFingerprint, got $fp)"
                throw javax.net.ssl.SSLHandshakeException(
                    "$cause — server cert fingerprint: $fp"
                )
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                default.acceptedIssuers
        }
    }

    private fun defaultTrustManager(): X509TrustManager {
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
        )
        tmf.init(null as java.security.KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    companion object {
        /** LAN IP of the Nextcloud server, used when DNS resolution fails. */
        private const val FALLBACK_IP = "192.168.1.23"

        /** DNS lookup with fallback to [FALLBACK_IP] when resolution fails. */
        fun resolveWithFallback(hostname: String): List<InetAddress> =
            try {
                InetAddress.getAllByName(hostname).toList()
            } catch (_: UnknownHostException) {
                listOf(InetAddress.getByName(FALLBACK_IP))
            }

        /** SHA-256 fingerprint (hex) of the server certificate at [baseUrl]'s host. */
        fun fetchFingerprint(baseUrl: String): Result<String> = runCatching {
            val url = java.net.URI(baseUrl)
            val host = url.host
            val port = if (url.port > 0) url.port else 443
            val address = resolveWithFallback(host).first()
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(address, port), 30_000)
                // Trust everything here: we only need the cert to show the user.
                val trustAll = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                }
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf(trustAll), null)
                val ssl = ctx.socketFactory.createSocket(socket, host, port, true) as javax.net.ssl.SSLSocket
                ssl.startHandshake()
                val chain = ssl.session.peerCertificateChain
                    ?: throw java.io.IOException("no certificate presented")
                // chain[0] is javax.security.cert.X509Certificate on some API
                // levels — go through the raw encoded bytes instead of the type.
                fingerprint(chain[0].encoded)
            }
        }

        private fun fingerprint(encoded: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(encoded)
                .joinToString("") { "%02X".format(it) }
    }

    private fun urlFor(path: String): String {
        val encoded = path.split('/').joinToString("/") { segment ->
            java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        return baseUrl.trimEnd('/') + "/" + encoded.trimStart('/')
    }

    private fun request(path: String, method: String, depth: String? = null): Request =
        Request.Builder()
            .url(urlFor(path))
            .method(method, if (method == "MKCOL") ByteArray(0).toRequestBody(null) else null)
            .header("Authorization", basicAuth())
            .header("User-Agent", "wa-archive/0.1")
            .apply { if (depth != null) header("Depth", depth) }
            .build()

    private fun basicAuth(): String {
        val raw = "$username:$password"
        return android.util.Base64.encodeToString(
            raw.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
        ).let { "Basic $it" }
    }

    /** " — <body>" suffix for error messages, truncated to 200 chars. */
    private fun errorSuffix(resp: okhttp3.Response): String {
        val text = resp.body?.string()?.trim()?.take(200).orEmpty()
        return if (text.isNotEmpty()) " — $text" else ""
    }

    /** True when the remote path exists (file or collection). */
    suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        client.newCall(request(path, "PROPFIND", depth = "0")).execute().use {
            it.code in 200..299
        }
    }

    /** List children of [path] (one level, Depth: 1). Empty list when path does not exist. */
    suspend fun list(path: String): List<String> = withContext(Dispatchers.IO) {
        client.newCall(request(path, "PROPFIND", depth = "1")).execute().use { resp ->
            if (resp.code !in 200..299) return@withContext emptyList()
            val xml = resp.body?.string().orEmpty()
            parseHrefs(xml, path)
        }
    }

    /**
     * List every file recursively (Depth: infinity) as relative path → size in
     * bytes (-1 when the server reports no size). Used to compare against the
     * local MediaStore before uploading, so existing server files are skipped.
     */
    suspend fun listAll(path: String): Map<String, Long> = withContext(Dispatchers.IO) {
        client.newCall(request(path, "PROPFIND", depth = "infinity")).execute().use { resp ->
            if (resp.code !in 200..299) return@withContext emptyMap()
            parseFiles(resp.body?.string().orEmpty(), path)
        }
    }

    /** Very small multistatus parser: files only (collections skipped), with sizes. */
    private fun parseFiles(xml: String, requestedPath: String): Map<String, Long> {
        val base = baseUrl.trimEnd('/') + "/"
        val basePath = java.net.URI(baseUrl).path.trim('/')
        val self = requestedPath.trim('/')
        return Regex("<d:response>(.*?)</d:response>", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(xml)
            .mapNotNull { match ->
                val block = match.groupValues[1]
                if (block.contains("<d:collection")) return@mapNotNull null
                val href = Regex("<d:href>(.*?)</d:href>", setOf(RegexOption.DOT_MATCHES_ALL))
                    .find(block)?.groupValues?.get(1) ?: return@mapNotNull null
                val size = Regex("<d:getcontentlength>(\\d+)</d:getcontentlength>")
                    .find(block)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                val decoded = java.net.URLDecoder.decode(href, "UTF-8")
                val relative = relativeFromHref(decoded, base, basePath) ?: return@mapNotNull null
                if (relative.isEmpty() || relative == self) return@mapNotNull null
                relative to size
            }
            .toMap()
    }

    /** Very small href parser for PROPFIND multistatus responses. */
    private fun parseHrefs(xml: String, requestedPath: String): List<String> {
        val base = baseUrl.trimEnd('/') + "/"
        val basePath = java.net.URI(baseUrl).path.trim('/')
        val self = requestedPath.trim('/')
        return Regex("<d:href>(.*?)</d:href>", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(xml)
            .map { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }
            .mapNotNull { relativeFromHref(it, base, basePath) }
            .filter { it.isNotEmpty() && it != self }
            .distinct()
            .toList()
    }

    /**
     * Turns a decoded href into a path relative to the base URL, or null
     * when it lies outside the base (sibling folder, server root). Accepts
     * both full-URL hrefs (some servers echo the absolute URL) and
     * path-only hrefs (`/remote.php/dav/...`) — Nextcloud, Apache and
     * Apple return the latter, and matching them against the absolute
     * base URL used to make every listing come back empty.
     */
    private fun relativeFromHref(decoded: String, base: String, basePath: String): String? {
        val stripped = when {
            decoded.startsWith(base) -> decoded.removePrefix(base)
            basePath.isNotEmpty() && decoded.startsWith("/$basePath/") ->
                decoded.removePrefix("/$basePath/")
            else -> return null
        }
        return stripped.trim('/')
    }

    /** Create directory (and parents) for [path]. No-op when it already exists. */
    suspend fun mkdirs(path: String) = withContext(Dispatchers.IO) {
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        var current = ""
        for (segment in segments) {
            current += "/$segment"
            // Skip segments we already created (or found) in an earlier call —
            // otherwise every file pays 2-3 extra MKCOL round trips.
            if (!knownDirs.add(current)) continue
            client.newCall(request(current, "MKCOL")).execute().use {
                // 201 created, 405 already exists — both fine
            }
        }
    }

    /** Upload [open]()'s content to [path]. Parent folders are created automatically. */
    suspend fun put(path: String, contentLength: Long, open: () -> InputStream) =
        withContext(Dispatchers.IO) {
            mkdirs(path.substringBeforeLast('/', ""))
            val body = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = contentLength
                override fun writeTo(sink: okio.BufferedSink) {
                    open().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            sink.write(buffer, 0, read)
                        }
                    }
                }
            }
            val req = Request.Builder()
                .url(urlFor(path))
                .put(body)
                .header("Authorization", basicAuth())
                .header("User-Agent", "wa-archive/0.1")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code !in 200..299) throw RuntimeException(
                    "WebDAV PUT $path failed: HTTP ${resp.code}${errorSuffix(resp)}"
                )
            }
        }

    /** Download remote file into [out]. */
    suspend fun get(path: String, out: OutputStream) = withContext(Dispatchers.IO) {
        client.newCall(request(path, "GET")).execute().use { resp ->
            if (resp.code !in 200..299) throw RuntimeException(
                "WebDAV GET $path failed: HTTP ${resp.code}${errorSuffix(resp)}"
            )
            resp.body?.byteStream()?.use { stream -> stream.copyTo(out, 64 * 1024) }
        }
    }

    /** Delete remote file. No-op when missing. */
    suspend fun delete(path: String) = withContext(Dispatchers.IO) {
        client.newCall(request(path, "DELETE")).execute().use { }
    }
}