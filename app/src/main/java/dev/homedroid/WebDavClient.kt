package dev.homedroid

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal pure-JVM HTTP/1.1 WebDAV client built directly on [Socket] and [SSLSocket], because
 * Android's `HttpURLConnection` rejects non-standard verbs such as `MKCOL` and `PROPFIND`.
 *
 * Uses standard platform TLS verification with explicit HTTPS hostname verification, Basic auth
 * (never forwarded across origins or downgraded from HTTPS to HTTP), bounded redirects, timeouts,
 * and streaming uploads/downloads so large backups are never buffered in RAM.
 */
class WebDavClient(
    baseUrl: String,
    private val username: String = "",
    private val password: String = "",
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) {
    private val normalizedBase: String = RemoteBackupCore.validateWebdavUrl(baseUrl, required = true).getOrThrow()

    private class RawResponse(
        val status: Int,
        val reason: String,
        val headers: Map<String, String>,
        val body: InputStream,
        val socket: Socket,
    ) : AutoCloseable {
        override fun close() {
            runCatching { body.close() }
            runCatching { socket.close() }
        }
    }

    /** Verifies reachability, authentication, and access to [remotePath]. Returns a short status note. */
    fun test(remotePath: String = ""): String {
        val target = urlFor(remotePath, trailingSlash = true)
        execute("PROPFIND", target, mapOf("Depth" to "0", "Content-Type" to "application/xml; charset=utf-8"), PROPFIND_BODY).use { res ->
            return when (res.status) {
                200, 207 -> "Connected to WebDAV server"
                401, 403 -> throw IOException("WebDAV authentication failed (HTTP ${res.status})")
                404 -> {
                    if (remotePath.isNotBlank()) {
                        // Check the base URL itself: the subfolder can be created on the first backup.
                        execute("PROPFIND", urlFor("", trailingSlash = true), mapOf("Depth" to "0", "Content-Type" to "application/xml; charset=utf-8"), PROPFIND_BODY).use { rootRes ->
                            when (rootRes.status) {
                                200, 207 -> "Connected (remote folder will be created on first backup)"
                                401, 403 -> throw IOException("WebDAV authentication failed (HTTP ${rootRes.status})")
                                else -> throw IOException("WebDAV folder not found (HTTP 404)")
                            }
                        }
                    } else {
                        throw IOException("WebDAV folder not found (HTTP 404)")
                    }
                }
                else -> throw IOException("WebDAV returned HTTP ${res.status} ${res.reason}".trim())
            }
        }
    }

    /** Ensures [dirPath] exists on the server, creating missing parent segments with `MKCOL`. */
    fun ensureDir(dirPath: String) {
        val segments = dirPath.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        val fullUrl = urlFor(dirPath, trailingSlash = true)
        execute("PROPFIND", fullUrl, mapOf("Depth" to "0", "Content-Type" to "application/xml; charset=utf-8"), PROPFIND_BODY).use { res ->
            when (res.status) {
                200, 207 -> return
                401, 403 -> throw IOException("WebDAV authentication failed (HTTP ${res.status})")
            }
        }
        val current = StringBuilder()
        for (seg in segments) {
            if (current.isNotEmpty()) current.append('/')
            current.append(seg)
            val segUrl = urlFor(current.toString(), trailingSlash = true)
            mkcol(segUrl)
        }
    }

    /** Creates a single directory collection at [path]. Succeeds if it already exists (`405`). */
    fun mkcol(path: String) {
        val target = if (path.startsWith("http://", true) || path.startsWith("https://", true)) path else urlFor(path, trailingSlash = true)
        execute("MKCOL", target, emptyMap(), null).use { res ->
            when (res.status) {
                200, 201, 204, 405 -> return
                401, 403 -> throw IOException("WebDAV rejected MKCOL (HTTP ${res.status})")
                else -> throw IOException("WebDAV MKCOL failed (HTTP ${res.status} ${res.reason})".trim())
            }
        }
    }

    /** Streams [input] to [remotePath] (creating parent directories first). Uses Content-Length when >= 0, else chunked. */
    fun put(
        remotePath: String,
        input: InputStream,
        contentLength: Long = -1L,
        onProgress: ((Long) -> Unit)? = null,
    ) {
        val parent = remotePath.trim('/').substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        val target = urlFor(remotePath, trailingSlash = false)
        val headers = mapOf("Content-Type" to "application/octet-stream")
        executeStream("PUT", target, headers, input, contentLength, onProgress).use { res ->
            when (res.status) {
                200, 201, 204 -> return
                401, 403 -> throw IOException("WebDAV upload denied (HTTP ${res.status})")
                507 -> throw IOException("WebDAV server is out of storage (HTTP 507)")
                else -> throw IOException("WebDAV upload failed (HTTP ${res.status} ${res.reason})".trim())
            }
        }
    }

    /** Streams [remotePath] into [output] and returns the number of bytes written. */
    fun get(remotePath: String, output: OutputStream, onProgress: ((Long) -> Unit)? = null): Long {
        val target = urlFor(remotePath, trailingSlash = false)
        execute("GET", target, emptyMap(), null).use { res ->
            when (res.status) {
                200 -> return copyBody(res, output, onProgress)
                401, 403 -> throw IOException("WebDAV download denied (HTTP ${res.status})")
                404 -> throw IOException("Remote backup file not found (HTTP 404)")
                else -> throw IOException("WebDAV download failed (HTTP ${res.status} ${res.reason})".trim())
            }
        }
    }

    /** Lists direct children of [remotePath] via `PROPFIND` `Depth: 1`. Returns empty on `404`. */
    fun list(remotePath: String): List<RemoteBackupCore.RemoteFile> {
        val target = urlFor(remotePath, trailingSlash = true)
        execute("PROPFIND", target, mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"), PROPFIND_BODY).use { res ->
            when (res.status) {
                200, 207 -> {
                    val xml = String(readBodyBytes(res, MAX_PROPFIND_BYTES), Charsets.UTF_8)
                    val reqPath = URI(target).rawPath ?: ""
                    return RemoteBackupCore.parsePropfind(xml, reqPath)
                }
                404 -> return emptyList()
                401, 403 -> throw IOException("WebDAV listing denied (HTTP ${res.status})")
                else -> throw IOException("WebDAV listing failed (HTTP ${res.status} ${res.reason})".trim())
            }
        }
    }

    /** Deletes [remotePath]. Ignores `404` (already gone). */
    fun delete(remotePath: String) {
        val target = urlFor(remotePath, trailingSlash = false)
        execute("DELETE", target, emptyMap(), null).use { res ->
            when (res.status) {
                200, 204, 404 -> return
                401, 403 -> throw IOException("WebDAV delete denied (HTTP ${res.status})")
                else -> throw IOException("WebDAV delete failed (HTTP ${res.status} ${res.reason})".trim())
            }
        }
    }

    private fun urlFor(remotePath: String, trailingSlash: Boolean): String {
        val baseUri = URI(normalizedBase)
        val combined = RemoteBackupCore.joinPath(baseUri.rawPath.orEmpty().let { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }, remotePath)
        val encoded = RemoteBackupCore.encodePathSegments(combined)
        return buildString {
            append(baseUri.scheme.lowercase()).append("://")
            val host = baseUri.host
            append(if (':' in host && !host.startsWith("[")) "[$host]" else host)
            if (baseUri.port != -1) append(':').append(baseUri.port)
            append('/').append(encoded)
            if (trailingSlash && encoded.isNotEmpty() && !endsWith('/')) append('/')
        }
    }

    private fun execute(method: String, startUrl: String, headers: Map<String, String>, body: ByteArray?): RawResponse {
        var currentUrl = startUrl
        val startOrigin = RemoteBackupCore.webdavOrigin(startUrl)
        val startSecure = startUrl.startsWith("https://", ignoreCase = true)
        var redirects = 0
        while (true) {
            val sendAuth = RemoteBackupCore.webdavOrigin(currentUrl) == startOrigin
            val res = sendOnce(method, currentUrl, headers, body, null, body?.size?.toLong() ?: 0L, null, sendAuth)
            if (res.status in REDIRECT_CODES && method != "PUT") {
                val loc = res.headers["location"]
                res.close()
                if (loc.isNullOrBlank()) throw IOException("WebDAV redirect missing Location header")
                if (++redirects > maxRedirects) throw IOException("Too many WebDAV redirects")
                val nextUrl = URI(currentUrl).resolve(loc).toString()
                if (startSecure && nextUrl.startsWith("http://", ignoreCase = true)) {
                    throw IOException("Refused insecure redirect from HTTPS to HTTP")
                }
                if (RemoteBackupCore.webdavOrigin(nextUrl) != startOrigin) {
                    throw IOException("Refused cross-origin WebDAV redirect")
                }
                currentUrl = nextUrl
                continue
            }
            return res
        }
    }

    private fun executeStream(
        method: String,
        url: String,
        headers: Map<String, String>,
        stream: InputStream,
        contentLength: Long,
        onProgress: ((Long) -> Unit)?,
    ): RawResponse = sendOnce(method, url, headers, null, stream, contentLength, onProgress, sendAuth = true)

    private fun sendOnce(
        method: String,
        url: String,
        extraHeaders: Map<String, String>,
        bodyBytes: ByteArray?,
        bodyStream: InputStream?,
        contentLength: Long,
        onProgress: ((Long) -> Unit)?,
        sendAuth: Boolean,
    ): RawResponse {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase() ?: throw IOException("Invalid WebDAV URL")
        val isHttps = scheme == "https"
        if (!isHttps && scheme != "http") throw IOException("Unsupported WebDAV scheme: $scheme")
        val host = uri.host?.removePrefix("[")?.removeSuffix("]") ?: throw IOException("WebDAV URL missing host")
        val port = if (uri.port != -1) uri.port else if (isHttps) 443 else 80
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val hostHeader = buildString {
            append(if (':' in host) "[$host]" else host)
            if ((isHttps && port != 443) || (!isHttps && port != 80)) append(':').append(port)
        }
        val socket = openSocket(host, port, isHttps)
        try {
            val out = socket.getOutputStream().buffered(1 shl 16)
            val head = StringBuilder()
            head.append(method).append(' ').append(sanitizeHeader(path)).append(" HTTP/1.1\r\n")
            head.append("Host: ").append(sanitizeHeader(hostHeader)).append("\r\n")
            head.append("Connection: close\r\n")
            head.append("User-Agent: Homedroid/2.1\r\n")
            if (sendAuth && (username.isNotEmpty() || password.isNotEmpty())) {
                val raw = "$username:$password"
                if ('\r' in raw || '\n' in raw) throw IOException("WebDAV credentials contain invalid characters")
                val token = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
                head.append("Authorization: Basic ").append(token).append("\r\n")
            }
            for ((k, v) in extraHeaders) {
                head.append(sanitizeHeader(k)).append(": ").append(sanitizeHeader(v)).append("\r\n")
            }
            val hasStream = bodyStream != null
            val useChunked = hasStream && contentLength < 0
            when {
                bodyBytes != null -> head.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                useChunked -> head.append("Transfer-Encoding: chunked\r\n")
                hasStream -> head.append("Content-Length: ").append(contentLength).append("\r\n")
                method == "PUT" -> head.append("Content-Length: 0\r\n")
            }
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.ISO_8859_1))

            when {
                bodyBytes != null -> out.write(bodyBytes)
                bodyStream != null && useChunked -> writeChunked(bodyStream, out, onProgress)
                bodyStream != null -> writeFixed(bodyStream, out, contentLength, onProgress)
            }
            out.flush()

            val input = BufferedInputStream(socket.getInputStream(), 1 shl 16)
            return readResponse(input, socket)
        } catch (e: Throwable) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun openSocket(host: String, port: Int, isHttps: Boolean): Socket {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
        raw.soTimeout = readTimeoutMs
        if (!isHttps) return raw
        val ssl = sslSocketFactory.createSocket(raw, host, port, true) as SSLSocket
        try {
            val params = SSLParameters().apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.sslParameters = params
            ssl.soTimeout = readTimeoutMs
            ssl.startHandshake()
            return ssl
        } catch (e: Throwable) {
            runCatching { ssl.close() }
            throw e
        }
    }

    private fun readResponse(input: BufferedInputStream, socket: Socket): RawResponse {
        while (true) {
            val statusLine = readAsciiLine(input) ?: throw IOException("WebDAV server closed connection unexpectedly")
            val match = STATUS_LINE_RE.matchEntire(statusLine) ?: throw IOException("Invalid HTTP response from WebDAV server")
            val status = match.groupValues[1].toInt()
            val reason = match.groupValues[2]
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: throw IOException("Truncated HTTP headers from WebDAV server")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }
            if (status in 100..199 && status != 101) continue
            return RawResponse(status, reason, headers, input, socket)
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(64)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (baos.size() == 0) null else String(baos.toByteArray(), Charsets.ISO_8859_1)
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.ISO_8859_1)
            }
            if (baos.size() >= MAX_HEADER_LINE_BYTES) throw IOException("HTTP header line too long")
            baos.write(b)
            prev = b
        }
    }

    private fun readBodyBytes(res: RawResponse, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        copyBody(res, out) { total ->
            if (total > maxBytes) throw IOException("WebDAV response exceeded size limit")
        }
        return out.toByteArray()
    }

    private fun copyBody(res: RawResponse, out: OutputStream, onProgress: ((Long) -> Unit)?): Long {
        if (res.status == 204 || res.status == 304) return 0L
        val te = res.headers["transfer-encoding"].orEmpty().lowercase()
        return if ("chunked" in te) {
            copyChunked(res.body, out, onProgress)
        } else {
            val len = res.headers["content-length"]?.toLongOrNull()
            if (len != null) copyFixed(res.body, out, len, onProgress)
            else copyUntilEof(res.body, out, onProgress)
        }
    }

    private fun writeFixed(input: InputStream, out: OutputStream, expected: Long, onProgress: ((Long) -> Unit)?) {
        val buf = ByteArray(1 shl 16)
        var sent = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            sent += n
            onProgress?.invoke(sent)
        }
        if (sent != expected) throw IOException("Upload stream length changed (expected $expected bytes, read $sent)")
    }

    private fun writeChunked(input: InputStream, out: OutputStream, onProgress: ((Long) -> Unit)?) {
        val buf = ByteArray(1 shl 16)
        var sent = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            out.write(Integer.toHexString(n).toByteArray(Charsets.ISO_8859_1))
            out.write(CRLF)
            out.write(buf, 0, n)
            out.write(CRLF)
            sent += n
            onProgress?.invoke(sent)
        }
        out.write(LAST_CHUNK)
    }

    private fun copyFixed(input: InputStream, out: OutputStream, len: Long, onProgress: ((Long) -> Unit)?): Long {
        val buf = ByteArray(1 shl 16)
        var left = len
        var total = 0L
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("WebDAV response truncated")
            out.write(buf, 0, n)
            left -= n
            total += n
            onProgress?.invoke(total)
        }
        out.flush()
        return total
    }

    private fun copyChunked(input: InputStream, out: OutputStream, onProgress: ((Long) -> Unit)?): Long {
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val sizeLine = readAsciiLine(input) ?: throw IOException("Truncated chunked WebDAV response")
            val sizeHex = sizeLine.substringBefore(';').trim()
            val chunkLen = sizeHex.toIntOrNull(16) ?: throw IOException("Malformed chunk size in WebDAV response")
            if (chunkLen < 0) throw IOException("Malformed chunk size in WebDAV response")
            if (chunkLen == 0) {
                // Consume optional trailer headers until blank line.
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            var left = chunkLen
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size, left))
                if (n < 0) throw IOException("Truncated chunk body in WebDAV response")
                out.write(buf, 0, n)
                left -= n
                total += n
                onProgress?.invoke(total)
            }
            val end = readAsciiLine(input) ?: throw IOException("Missing CRLF after chunk in WebDAV response")
            if (end.isNotEmpty()) throw IOException("Malformed chunk terminator in WebDAV response")
        }
        out.flush()
        return total
    }

    private fun copyUntilEof(input: InputStream, out: OutputStream, onProgress: ((Long) -> Unit)?): Long {
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            onProgress?.invoke(total)
        }
        out.flush()
        return total
    }

    private fun sanitizeHeader(s: String): String {
        if ('\r' in s || '\n' in s || '\u0000' in s) throw IOException("Invalid header characters")
        return s
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 120_000
        const val DEFAULT_MAX_REDIRECTS = 5
        private const val MAX_HEADER_LINE_BYTES = 16 * 1024
        private const val MAX_PROPFIND_BYTES = 16 shl 20
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val STATUS_LINE_RE = Regex("^HTTP/1\\.[01] (\\d{3})(?: (.*))?$")
        private val CRLF = "\r\n".toByteArray(Charsets.ISO_8859_1)
        private val LAST_CHUNK = "0\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
        private val PROPFIND_BODY = (
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
                "<d:resourcetype/><d:getcontentlength/><d:getlastmodified/>" +
                "</d:prop></d:propfind>"
            ).toByteArray(Charsets.UTF_8)
    }
}
