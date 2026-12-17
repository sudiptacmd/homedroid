package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket

/** The response head must agree with the body framing (issue #263: curl error 56 on /mcp). */
class HttpFramingTest {
    private fun raw(response: Response): String {
        val port = ServerSocket(0).use { it.localPort }
        val http = Http(port) { response }
        http.start()
        try {
            Socket("127.0.0.1", port).use { c ->
                c.soTimeout = 4000
                c.getOutputStream().write("POST /mcp HTTP/1.1\r\nHost: phone\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return c.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            }
        } finally { http.stop() }
    }

    private fun split(r: String) = r.substringBefore("\r\n\r\n") to r.substringAfter("\r\n\r\n")

    @Test fun jsonResponseUsesContentLengthAndNoTransferEncoding() {
        val body = JSONObject().put("jsonrpc", "2.0").put("id", 1).toString()
        val (head, payload) = split(raw(Response.json(JSONObject(body))))
        assertFalse(head.contains("transfer-encoding", ignoreCase = true))
        assertTrue(head.contains("Content-Length: ${body.length}"))
        assertEquals(body, payload)
    }

    @Test fun unauthorizedResponseIsFramedByContentLength() {
        val (head, payload) = split(raw(Response.json(JSONObject().put("error", "x"), 401,
            mapOf("WWW-Authenticate" to "Bearer realm=\"homedroid-mcp\""))))
        assertTrue(head.startsWith("HTTP/1.1 401"))
        assertFalse(head.contains("transfer-encoding", ignoreCase = true))
        assertTrue(head.contains("Content-Length: ${payload.length}"))
    }

    @Test fun chunkedResponseCarriesChunkFraming() {
        val (head, payload) = split(raw(Response(200, "hello".toByteArray(), chunked = true)))
        assertTrue(head.contains("Transfer-Encoding: chunked"))
        assertFalse(head.contains("Content-Length"))
        assertEquals("5\r\nhello\r\n0\r\n\r\n", payload)
    }
}
