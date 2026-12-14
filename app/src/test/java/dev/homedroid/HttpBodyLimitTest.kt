package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class HttpBodyLimitTest {
    private fun request(body: ByteArray, declared: Long = body.size.toLong(), input: InputStream = ByteArrayInputStream(body)) =
        Request("POST", "/api/login", emptyMap(), mapOf("host" to "x"), input, declared, "203.0.113.5")

    @Test fun smallBodiesAreReadWhole() {
        val json = request("""{"password":"pw"}""".toByteArray()).json(PRE_AUTH_BODY)
        assertEquals("pw", json.getString("password"))
        assertEquals("{}", request(ByteArray(0)).json(PRE_AUTH_BODY).toString())
    }

    @Test fun preAuthBodiesAreCappedBeforeAnythingIsRead() {
        val big = request(ByteArray(0), declared = PRE_AUTH_BODY + 1L, input = object : InputStream() {
            override fun read(): Int = throw AssertionError("must not read a body that is over the limit")
        })
        assertThrows(PayloadTooLarge::class.java) { big.json(PRE_AUTH_BODY) }
        // The general in-memory ceiling still applies to everything else.
        assertThrows(PayloadTooLarge::class.java) { request(ByteArray(0), declared = (1 shl 20) + 1L).body }
        assertTrue(PayloadTooLarge() is IOException)
    }

    @Test fun truncatedBodiesFail() {
        assertThrows(IOException::class.java) { request("abc".toByteArray(), declared = 10).body }
    }

    @Test(timeout = 30_000) fun aTricklingBodyIsDroppedAtItsDeadline() {
        // One byte per read, slowly: 1000 bytes would take 50 s, the deadline is about 10 s.
        val slow = object : InputStream() {
            override fun read(): Int { Thread.sleep(50); return 'a'.code }
            override fun read(b: ByteArray, off: Int, len: Int): Int { Thread.sleep(50); b[off] = 'a'.code.toByte(); return 1 }
        }
        val e = assertThrows(IOException::class.java) { request(ByteArray(0), declared = 1000, input = slow).body }
        assertEquals("body timed out", e.message)
    }
}
