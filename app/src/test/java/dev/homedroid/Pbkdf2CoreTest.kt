package dev.homedroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Pbkdf2CoreTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun matchesPublishedVectors() {
        // First block of the RFC 7914 section 11 vector.
        assertEquals("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc",
            hex(Pbkdf2Core.fromHmac("passwd", "salt".toByteArray(), 1)))
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            hex(Pbkdf2Core.fromHmac("password", "salt".toByteArray(), 4096)))
    }

    @Test fun fallbackMatchesThePlatform() {
        // Longer than the 64-byte HMAC block, and outside ASCII, are where the two could differ.
        for (password in listOf("2580", "correct horse battery", "x".repeat(64), "x".repeat(65), "x".repeat(128), "señal-пароль-密碼", "a\uD83D\uDD12b")) {
            for (salt in listOf(ByteArray(1), ByteArray(16) { (it * 17).toByte() }, ByteArray(100) { it.toByte() })) {
                assertArrayEquals(password, Pbkdf2Core.derive(password, salt, 50), Pbkdf2Core.fromHmac(password, salt, 50))
            }
        }
        assertArrayEquals(Pbkdf2Core.derive("", ByteArray(16), 3), Pbkdf2Core.fromHmac("", ByteArray(16), 3))
    }

    @Test fun rejectsAnEmptySaltAndNoIterations() {
        assertThrows(IllegalArgumentException::class.java) { Pbkdf2Core.fromHmac("1234", ByteArray(0), 1) }
        assertThrows(IllegalArgumentException::class.java) { Pbkdf2Core.fromHmac("1234", ByteArray(16), 0) }
    }
}
