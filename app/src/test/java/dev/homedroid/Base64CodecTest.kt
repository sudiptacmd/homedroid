package dev.homedroid

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

/**
 * Base64Codec stands in for java.util.Base64 on Android 7, so it is checked against it:
 * encode for short and long inputs, the strict decoder on the same table java rejects or
 * accepts, and the lenient decoder against the MIME decoder.
 */
class Base64CodecTest {
    private fun bytes(n: Int) = ByteArray(n) { (it * 37 + 11).toByte() }

    @Test fun encodeMatchesJavaForInputsOfZeroToFiveBytes() {
        for (n in 0..5) {
            assertEquals("length $n", Base64.getEncoder().encodeToString(bytes(n)), Base64Codec.encode(bytes(n)))
            assertEquals("length $n unpadded", Base64.getEncoder().withoutPadding().encodeToString(bytes(n)), Base64Codec.encode(bytes(n), padding = false))
            assertEquals("length $n url", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(n)), Base64Codec.encodeUrl(bytes(n)))
        }
    }

    @Test fun urlSafeEncodingUsesItsOwnAlphabet() {
        // Bytes that produce '+' and '/' in the standard alphabet produce '-' and '_' here.
        val data = byteArrayOf(0xfb.toByte(), 0xff.toByte(), 0xbf.toByte(), 0xef.toByte(), 0xbe.toByte())
        assertTrue(Base64.getEncoder().encodeToString(data).any { it == '+' || it == '/' })
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(data), Base64Codec.encodeUrl(data))
    }

    @Test fun encodeMatchesJavaAroundBlockBoundaries() {
        for (n in listOf(6, 7, 8, 62, 63, 64, 65, 255, 256)) {
            assertEquals("length $n", Base64.getEncoder().encodeToString(bytes(n)), Base64Codec.encode(bytes(n)))
        }
        // All-zero and all-ones bytes: no accidental sign extension.
        assertEquals(Base64.getEncoder().encodeToString(ByteArray(9)), Base64Codec.encode(ByteArray(9)))
        assertEquals(Base64.getEncoder().encodeToString(ByteArray(9) { -1 }), Base64Codec.encode(ByteArray(9) { -1 }))
    }

    @Test fun roundTripsEveryLengthFromZeroToThreeHundred() {
        for (n in 0..300) {
            val data = bytes(n)
            assertArrayEquals("length $n", data, Base64Codec.decode(Base64Codec.encode(data)))
            assertArrayEquals("length $n unpadded", data, Base64Codec.decodeStrict(Base64Codec.encode(data, padding = false)))
        }
    }

    @Test fun strictDecodeAcceptsAndRejectsExactlyWhatJavaDoes() {
        val inputs = listOf(
            "", "T", "TQ", "TQ=", "TQ==", "TWE", "TWE=", "TWE==", "TWFu", "TWFuTWFu",
            "T W Fu", "TWFu!!!", "TQ== ", "TQ==\n", "AAA=", "A", "=", "==", "====", "AA=A",
            "QUJD", "QQ", "QQ==", "-_==", "AB=C", "A===",
        )
        for (s in inputs) {
            val java = try { Base64.getDecoder().decode(s) } catch (_: IllegalArgumentException) { null }
            val ours = try { Base64Codec.decodeStrict(s) } catch (_: IllegalArgumentException) { null }
            if (java == null) assertNull("\"$s\" should be rejected", ours)
            else assertArrayEquals("\"$s\"", java, ours)
        }
    }

    @Test fun lenientDecodeIgnoresWhitespaceAndJunkLikeTheMimeDecoder() {
        for (s in listOf("T W Fu", "TW\nFu", "TWFu!!!", "  TWFu  ", "TWFu\r\nTWFu")) {
            assertArrayEquals(s, Base64.getMimeDecoder().decode(s), Base64Codec.decode(s))
        }
    }

    @Test fun lenientDecodeNeverThrowsOnGarbage() {
        // The one deliberate difference from java.util.Base64: a broken mail header decodes to
        // what it can instead of throwing and failing the whole parse.
        for (s in listOf("", "!", "!!!!", "T", "TQ=", "TQ==", "====", "AA=A", "AAA", "=", "\u0000")) {
            assertNotNull(s, Base64Codec.decode(s))
        }
        assertArrayEquals("a 2-character group with padding", byteArrayOf(0x4d), Base64Codec.decode("TQ="))
        assertArrayEquals("padding only", ByteArray(0), Base64Codec.decode("===="))
    }

    @Test fun aFinalGroupOfOneCharacterContributesNothing() {
        // Java rejects a trailing single character; the lenient decoder drops the 6 spare bits
        // instead, so a truncated header still yields the bytes that did arrive.
        assertArrayEquals(byteArrayOf(0x4d, 0x61, 0x6e), Base64Codec.decode("TWFuA"))
        assertEquals(3, Base64Codec.decode("TWFuA").size)
    }

    @Test fun sshStyleUnpaddedFingerprintsMatchJava() {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes(32))
        assertEquals(
            Base64.getEncoder().withoutPadding().encodeToString(digest),
            Base64Codec.encode(digest, padding = false),
        )
    }
}
