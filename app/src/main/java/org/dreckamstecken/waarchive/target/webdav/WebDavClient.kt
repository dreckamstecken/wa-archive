package org.dreckamstecken.waarchive.target.webdav

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal WebDAV client built on [HttpURLConnection] — no extra dependencies, F-Droid friendly.
 *
 * Supports the subset needed for backups: PROPFIND (exists/list), MKCOL, PUT, GET, DELETE.
 */
class WebDavClient(
    private val baseUrl: String,
    private val username: String,
    private val password: String,
) {

    companion object {
        /**
         * Android's platform HttpURLConnection delegates to an OkHttp-based impl whose
         * static METHODS whitelist rejects anything but OPTIONS/GET/HEAD/POST/PUT/DELETE/
         * TRACE/PATCH — which kills MKCOL/PROPFIND with a ProtocolException. Extend the
         * set once via reflection so WebDAV verbs get through.
         */
        private val okHttpMethods: MutableSet<String>? by lazy {
            listOf(
                "com.android.okhttp.internal.huc.HttpURLConnectionImpl", // Android 9–13
                "com.android.okhttp.HttpURLConnectionImpl",              // older
                "okhttp3.internal.http.HttpURLConnectionImpl",           // okhttp3 lib
            ).firstNotNullOfOrNull { name ->
                runCatching {
                    val value = Class.forName(name)
                        .getDeclaredField("METHODS")
                        .apply { isAccessible = true }
                        .get(null)
                    when (value) {
                        is Set<*> -> {
                            @Suppress("UNCHECKED_CAST")
                            value as Set<String>
                        }
                        // Android's platform impl exposes METHODS as String[]
                        is Array<*> -> value.filterIsInstance<String>().toMutableSet()
                        else -> null
                    }?.toMutableSet()
                }.getOrNull()
            }
        }

        private fun allowWebdavMethods(conn: HttpURLConnection, method: String) {
            val methods = okHttpMethods
            if (methods != null) methods.add(method)
            else conn.requestMethod = method
        }
    }

    private fun connection(path: String, method: String): HttpURLConnection {
        val encoded = path.split('/').joinToString("/") { segment ->
            java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        val url = URL(baseUrl.trimEnd('/') + "/" + encoded.trimStart('/'))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("Authorization", basicAuth())
            setRequestProperty("User-Agent", "wa-archive/0.1")
            allowWebdavMethods(this, method)
        }
        return conn
    }

    /** Read error body for better failure messages. */
    private fun errorBody(conn: HttpURLConnection): String = runCatching {
        conn.errorStream?.bufferedReader()?.use { it.readText() }?.trim()?.take(200)
    }.getOrNull().orEmpty()

    private fun fail(conn: HttpURLConnection, verb: String, path: String, code: Int): Throwable =
        RuntimeException(
            "WebDAV $verb $path failed: HTTP $code" +
                errorBody(conn).let { if (it.isNotEmpty()) " — $it" else "" }
        )

    private fun basicAuth(): String {
        val raw = "$username:$password"
        return "Basic " + android.util.Base64.encodeToString(
            raw.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
        )
    }

    /** True when the remote path exists (file or collection). */
    suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        val conn = connection(path, "PROPFIND").apply { setRequestProperty("Depth", "0") }
        conn.connectTimeout = 15_000
        try {
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }

    /** List children of [path] (one level, Depth: 1). Empty list when path does not exist. */
    suspend fun list(path: String): List<String> = withContext(Dispatchers.IO) {
        val conn = connection(path, "PROPFIND").apply { setRequestProperty("Depth", "1") }
        try {
            val code = conn.responseCode
            if (code !in 200..299) return@withContext emptyList()
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            parseHrefs(xml, path)
        } finally {
            conn.disconnect()
        }
    }

    /** Very small href parser for PROPFIND multistatus responses. */
    private fun parseHrefs(xml: String, requestedPath: String): List<String> {
        val hrefs = Regex("<d:href>(.*?)</d:href>", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(xml).map { it.groupValues[1] }.toList()
        val base = baseUrl.trimEnd('/') + "/"
        val self = requestedPath.trim('/')
        return hrefs
            .map { java.net.URLDecoder.decode(it, "UTF-8") }
            .filter { it.startsWith(base) }
            .map { it.removePrefix(base).trim('/') }
            .filter { it.isNotEmpty() && it != self }
            .distinct()
    }

    /** Create directory (and parents) for [path]. No-op when it already exists. */
    suspend fun mkdirs(path: String) = withContext(Dispatchers.IO) {
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        var current = ""
        for (segment in segments) {
            current += "/$segment"
            val conn = connection(current, "MKCOL")
            try {
                conn.responseCode // 201 created, 405 already exists — both fine
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Upload [open]()'s content to [path]. Parent folders are created automatically. */
    suspend fun put(path: String, contentLength: Long, open: () -> InputStream) =
        withContext(Dispatchers.IO) {
            mkdirs(path.substringBeforeLast('/', ""))
            val conn = connection(path, "PUT").apply {
                setRequestProperty("Content-Length", contentLength.toString())
                setRequestProperty("Content-Type", "application/octet-stream")
                setFixedLengthStreamingMode(contentLength)
                doOutput = true
            }
            try {
                conn.outputStream.use { out -> open().use { input -> copyInChunks(input, out) } }
                val code = conn.responseCode
                if (code !in 200..299) throw fail(conn, "PUT", path, code)
            } finally {
                conn.disconnect()
            }
        }

    /**
     * Chunked copy that honours coroutine cancellation between chunks, so an
     * in-flight upload can be cancelled mid-file instead of at the next file.
     */
    private suspend fun copyInChunks(input: InputStream, out: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
    }

    /** Download remote file into [out]. */
    suspend fun get(path: String, out: OutputStream) = withContext(Dispatchers.IO) {
        val conn = connection(path, "GET")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw fail(conn, "GET", path, code)
            conn.inputStream.use { it.copyTo(out, 64 * 1024) }
        } finally {
            conn.disconnect()
        }
    }

    /** Delete remote file. No-op when missing. */
    suspend fun delete(path: String) = withContext(Dispatchers.IO) {
        val conn = connection(path, "DELETE")
        try {
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }
}
