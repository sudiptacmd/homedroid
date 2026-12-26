package dev.homedroid

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class WebDavClientTest {
    private lateinit var server: ServerSocket
    private lateinit var thread: Thread
    private val running = AtomicBoolean(true)
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val dirs = ConcurrentHashMap.newKeySet<String>()
    private val methods = CopyOnWriteArrayList<String>()
    private var requiredAuth: String? = "Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray())
    private var redirectTarget: String? = null
    private var chunkedPropfind = false

    @Before fun setUp() {
        dirs += "/dav/"
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread = Thread({
            while (running.get()) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                Thread { handle(sock) }.apply { isDaemon = true; start() }
            }
        }, "mock-webdav")
        thread.isDaemon = true
        thread.start()
    }

    @After fun tearDown() {
        running.set(false)
        runCatching { server.close() }
        thread.join(2000)
    }

    private fun baseUrl() = "http://127.0.0.1:${server.localPort}/dav"

    private fun handle(sock: Socket) {
        sock.use {
            val input = BufferedInputStream(it.getInputStream())
            val out = it.getOutputStream()
            val reqLine = readLine(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1]
            methods += "$method $path"

            val headers = linkedMapOf<String, String>()
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                val c = h.indexOf(':')
                if (c > 0) headers[h.substring(0, c).trim().lowercase()] = h.substring(c + 1).trim()
            }
            val body = readBody(input, headers)

            val needAuth = requiredAuth
            if (needAuth != null && headers["authorization"] != needAuth) {
                writeRes(out, 401, "Unauthorized", emptyMap(), ByteArray(0))
                return
            }

            redirectTarget?.let { loc ->
                redirectTarget = null
                writeRes(out, 302, "Found", mapOf("Location" to loc), ByteArray(0))
                return
            }

            val decoded = java.net.URLDecoder.decode(path, "UTF-8")
            when (method) {
                "PROPFIND" -> {
                    val depth = headers["depth"] ?: "0"
                    val dirKey = if (decoded.endsWith("/")) decoded else "$decoded/"
                    if (!dirs.contains(dirKey) && !files.containsKey(decoded)) {
                        writeRes(out, 404, "Not Found", emptyMap(), ByteArray(0))
                        return
                    }
                    val xml = buildString {
                        append("<?xml version=\"1.0\" encoding=\"utf-8\"?><d:multistatus xmlns:d=\"DAV:\">")
                        append("<d:response><d:href>").append(RemoteBackupCore.encodePathSegments(dirKey).let { "/$it/" })
                            .append("</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>")
                        if (depth == "1") {
                            for ((fp, data) in files) {
                                if (fp.startsWith(dirKey) && '/' !in fp.removePrefix(dirKey)) {
                                    val href = "/" + RemoteBackupCore.encodePathSegments(fp)
                                    append("<d:response><d:href>").append(href)
                                        .append("</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>")
                                        .append(data.size).append("</d:getcontentlength></d:prop></d:propstat></d:response>")
                                }
                            }
                        }
                        append("</d:multistatus>")
                    }.toByteArray(Charsets.UTF_8)
                    if (chunkedPropfind) {
                        val half = xml.size / 2
                        val head = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                        out.write(head.toByteArray(Charsets.ISO_8859_1))
                        for (chunk in listOf(xml.copyOfRange(0, half), xml.copyOfRange(half, xml.size))) {
                            out.write("${Integer.toHexString(chunk.size)}\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.write(chunk)
                            out.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                        }
                        out.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                        out.flush()
                    } else {
                        writeRes(out, 207, "Multi-Status", mapOf("Content-Type" to "application/xml"), xml)
                    }
                }
                "MKCOL" -> {
                    val dirKey = if (decoded.endsWith("/")) decoded else "$decoded/"
                    if (dirs.contains(dirKey)) writeRes(out, 405, "Method Not Allowed", emptyMap(), ByteArray(0))
                    else { dirs += dirKey; writeRes(out, 201, "Created", emptyMap(), ByteArray(0)) }
                }
                "PUT" -> {
                    val parent = decoded.substringBeforeLast('/') + "/"
                    if (!dirs.contains(parent)) { writeRes(out, 409, "Conflict", emptyMap(), ByteArray(0)); return }
                    files[decoded] = body
                    writeRes(out, 201, "Created", emptyMap(), ByteArray(0))
                }
                "GET" -> {
                    val data = files[decoded]
                    if (data == null) writeRes(out, 404, "Not Found", emptyMap(), ByteArray(0))
                    else writeRes(out, 200, "OK", mapOf("Content-Type" to "application/octet-stream"), data)
                }
                "DELETE" -> {
                    if (files.remove(decoded) != null) writeRes(out, 204, "No Content", emptyMap(), ByteArray(0))
                    else writeRes(out, 404, "Not Found", emptyMap(), ByteArray(0))
                }
                else -> writeRes(out, 405, "Method Not Allowed", emptyMap(), ByteArray(0))
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else String(out.toByteArray(), Charsets.ISO_8859_1)
            if (b == '\n'.code) {
                val arr = out.toByteArray()
                return String(arr, 0, if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size, Charsets.ISO_8859_1)
            }
            out.write(b); prev = b
        }
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val te = headers["transfer-encoding"].orEmpty().lowercase()
        if ("chunked" in te) {
            val out = ByteArrayOutputStream()
            while (true) {
                val line = readLine(input) ?: break
                val len = line.substringBefore(';').trim().toInt(16)
                if (len == 0) { readLine(input); break }
                val buf = ByteArray(len)
                var off = 0
                while (off < len) { val n = input.read(buf, off, len - off); if (n < 0) break; off += n }
                out.write(buf, 0, off)
                readLine(input)
            }
            return out.toByteArray()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: return ByteArray(0)
        val buf = ByteArray(len)
        var off = 0
        while (off < len) { val n = input.read(buf, off, len - off); if (n < 0) break; off += n }
        return buf.copyOf(off)
    }

    private fun writeRes(out: java.io.OutputStream, status: Int, reason: String, headers: Map<String, String>, body: ByteArray) {
        val sb = StringBuilder("HTTP/1.1 $status $reason\r\nContent-Length: ${body.size}\r\nConnection: close\r\n")
        for ((k, v) in headers) sb.append("$k: $v\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    @Test fun fullLifecyclePutListGetDeleteWithSpaces() {
        val client = WebDavClient(baseUrl(), "alice", "secret")
        assertTrue(client.test("").contains("Connected"))
        assertTrue(client.test("new-sub").contains("first backup"))

        val payload = ByteArray(90_000) { (it % 253).toByte() }
        val remoteFile = RemoteBackupCore.remoteFilePath("sub", "jellyfin", "jellyfin-20261216T033000Z.hdmove.enc")
        var reported = 0L
        client.put(remoteFile, ByteArrayInputStream(payload), payload.size.toLong()) { reported = it }
        assertEquals(payload.size.toLong(), reported)
        assertTrue(methods.any { it == "MKCOL /dav/sub/Homedroid%20backups/jellyfin/" })

        // Also test chunked PUT (unknown Content-Length).
        val chunkedPayload = "chunked-stream-test-data".repeat(1000).toByteArray()
        val chunkedFile = RemoteBackupCore.remoteFilePath("sub", "jellyfin", "jellyfin-20261217T033000Z.hdmove.enc")
        client.put(chunkedFile, ByteArrayInputStream(chunkedPayload), contentLength = -1L)

        // Chunked PROPFIND response.
        chunkedPropfind = true
        val listed = client.list(RemoteBackupCore.remoteModuleDir("sub", "jellyfin"))
        assertEquals(setOf("jellyfin-20261216T033000Z.hdmove.enc", "jellyfin-20261217T033000Z.hdmove.enc"), listed.map { it.name }.toSet())

        val dl = ByteArrayOutputStream()
        val got = client.get(remoteFile, dl)
        assertEquals(payload.size.toLong(), got)
        assertArrayEquals(payload, dl.toByteArray())

        val dl2 = ByteArrayOutputStream()
        client.get(chunkedFile, dl2)
        assertArrayEquals(chunkedPayload, dl2.toByteArray())

        client.delete(remoteFile)
        client.delete(remoteFile) // 404 is ignored
        assertEquals(1, client.list(RemoteBackupCore.remoteModuleDir("sub", "jellyfin")).size)
    }

    @Test fun authFailureAndCrossOriginRedirectRefused() {
        val bad = WebDavClient(baseUrl(), "alice", "wrong")
        try {
            bad.test("")
            fail("Expected 401 auth failure")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("401"))
        }

        val good = WebDavClient(baseUrl(), "alice", "secret")
        redirectTarget = "http://evil.example.com/dav/"
        try {
            good.test("")
            fail("Expected cross-origin redirect refusal")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("cross-origin", ignoreCase = true))
        }
    }

    @Test fun listMissingDirReturnsEmpty() {
        val client = WebDavClient(baseUrl(), "alice", "secret")
        assertTrue(client.list("does/not/exist").isEmpty())
    }
}
