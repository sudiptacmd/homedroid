package dev.homedroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random

class BackupCryptoCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pass = "correct horse battery staple"
    private val fastIter = 1_000

    private fun roundTrip(plain: ByteArray, chunkSize: Int = 2048): Pair<ByteArray, ByteArray> {
        val encOut = ByteArrayOutputStream()
        val written = BackupCryptoCore.encrypt(ByteArrayInputStream(plain), encOut, pass, fastIter, chunkSize)
        val enc = encOut.toByteArray()
        assertEquals(enc.size.toLong(), written)
        assertTrue(BackupCryptoCore.isEncrypted(enc))
        val decOut = ByteArrayOutputStream()
        val read = BackupCryptoCore.decrypt(ByteArrayInputStream(enc), decOut, pass)
        val dec = decOut.toByteArray()
        assertEquals(plain.size.toLong(), read)
        return enc to dec
    }

    @Test fun passphraseValidation() {
        assertNull(BackupCryptoCore.validatePassphrase("12345678"))
        assertNull(BackupCryptoCore.validatePassphrase("  spaces OK  "))
        assertNull(BackupCryptoCore.validatePassphrase("a".repeat(512)))
        assertNotNull(BackupCryptoCore.validatePassphrase(""))
        assertNotNull(BackupCryptoCore.validatePassphrase("        "))
        assertNotNull(BackupCryptoCore.validatePassphrase("short"))
        assertNotNull(BackupCryptoCore.validatePassphrase("abc\u0000defgh"))
        assertNotNull(BackupCryptoCore.validatePassphrase("a".repeat(513)))
    }

    @Test fun magicDetection() {
        assertTrue(BackupCryptoCore.isEncrypted("HDENC1\nrest".toByteArray()))
        assertFalse(BackupCryptoCore.isEncrypted("HDMOVE1\nrest".toByteArray()))
        assertFalse(BackupCryptoCore.isEncrypted("HDENC".toByteArray()))
        assertFalse(BackupCryptoCore.isEncrypted(ByteArray(0)))

        val encFile = tmp.newFile("a.hdmove.enc")
        encFile.outputStream().use { BackupCryptoCore.encrypt(ByteArrayInputStream("hello".toByteArray()), it, pass, fastIter, 1024) }
        val plainFile = tmp.newFile("a.hdmove").apply { writeBytes("HDMOVE1\nhello".toByteArray()) }
        assertTrue(BackupCryptoCore.isEncrypted(encFile))
        assertFalse(BackupCryptoCore.isEncrypted(plainFile))
        assertFalse(BackupCryptoCore.isEncrypted(tmp.newFolder("dir")))
    }

    @Test fun emptyStreamRoundTrips() {
        val (enc, dec) = roundTrip(ByteArray(0), chunkSize = 1024)
        assertTrue(enc.size > BackupCryptoCore.HEADER_BYTES)
        assertArrayEquals(ByteArray(0), dec)
    }

    @Test fun smallAndExactChunkMultipleAndMultiChunkRoundTrip() {
        val rng = Random(42)
        for (size in listOf(1, 17, 1023, 1024, 1025, 2048, 2049, 5000, 12_345)) {
            val plain = ByteArray(size).also(rng::nextBytes)
            val (_, dec) = roundTrip(plain, chunkSize = 1024)
            assertArrayEquals("size=$size", plain, dec)
        }
    }

    @Test fun wrongPassphraseRejected() {
        val plain = "secret database contents".toByteArray()
        val encOut = ByteArrayOutputStream()
        BackupCryptoCore.encrypt(ByteArrayInputStream(plain), encOut, pass, fastIter, 1024)
        try {
            BackupCryptoCore.decrypt(ByteArrayInputStream(encOut.toByteArray()), ByteArrayOutputStream(), "wrong passphrase!")
            fail("Expected decryption to fail")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Wrong passphrase"))
        }
    }

    @Test fun bitFlipInHeaderOrCiphertextOrFrameRejected() {
        val plain = ByteArray(3000) { (it % 251).toByte() }
        val encOut = ByteArrayOutputStream()
        BackupCryptoCore.encrypt(ByteArrayInputStream(plain), encOut, pass, fastIter, 1024)
        val enc = encOut.toByteArray()

        // Flip a byte in salt/nonce, frame flag, length, ciphertext, and tag.
        val positions = listOf(16, 40, BackupCryptoCore.HEADER_BYTES, BackupCryptoCore.HEADER_BYTES + 3, BackupCryptoCore.HEADER_BYTES + 20, enc.size - 1)
        for (pos in positions) {
            val tampered = enc.copyOf()
            tampered[pos] = (tampered[pos].toInt() xor 0x01).toByte()
            try {
                BackupCryptoCore.decrypt(ByteArrayInputStream(tampered), ByteArrayOutputStream(), pass)
                fail("Tamper at byte $pos should have failed")
            } catch (_: IOException) {
                // expected
            }
        }
    }

    @Test fun truncatedAndTrailingStreamsRejected() {
        val plain = ByteArray(3500) { (it * 7).toByte() }
        val encOut = ByteArrayOutputStream()
        BackupCryptoCore.encrypt(ByteArrayInputStream(plain), encOut, pass, fastIter, 1024)
        val enc = encOut.toByteArray()

        for (cut in listOf(0, 3, BackupCryptoCore.HEADER_BYTES - 1, BackupCryptoCore.HEADER_BYTES, BackupCryptoCore.HEADER_BYTES + 10, enc.size - 1)) {
            try {
                BackupCryptoCore.decrypt(ByteArrayInputStream(enc.copyOf(cut)), ByteArrayOutputStream(), pass)
                fail("Truncation to $cut bytes should have failed")
            } catch (_: IOException) {
                // expected
            }
        }

        // Remove the final chunk after chunk 0 (keep chunk 0 whose isFinal == 0).
        val afterFirstChunk = BackupCryptoCore.HEADER_BYTES + 1 + 4 + 1024 + BackupCryptoCore.TAG_BYTES
        try {
            BackupCryptoCore.decrypt(ByteArrayInputStream(enc.copyOf(afterFirstChunk)), ByteArrayOutputStream(), pass)
            fail("Missing final chunk should have failed")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("truncated", ignoreCase = true))
        }

        // Append trailing byte after valid final chunk.
        try {
            BackupCryptoCore.decrypt(ByteArrayInputStream(enc + byteArrayOf(0)), ByteArrayOutputStream(), pass)
            fail("Trailing byte should have failed")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("trailing", ignoreCase = true))
        }
    }

    @Test fun reorderedChunksRejected() {
        val plain = ByteArray(2500) { (it % 199).toByte() }
        val encOut = ByteArrayOutputStream()
        BackupCryptoCore.encrypt(ByteArrayInputStream(plain), encOut, pass, fastIter, 1024)
        val enc = encOut.toByteArray()
        val cLen = 1 + 4 + 1024 + BackupCryptoCore.TAG_BYTES
        val h = BackupCryptoCore.HEADER_BYTES
        val chunk0 = enc.copyOfRange(h, h + cLen)
        val chunk1 = enc.copyOfRange(h + cLen, h + 2 * cLen)
        val chunk2 = enc.copyOfRange(h + 2 * cLen, enc.size)
        val swapped = enc.copyOfRange(0, h) + chunk1 + chunk0 + chunk2
        try {
            BackupCryptoCore.decrypt(ByteArrayInputStream(swapped), ByteArrayOutputStream(), pass)
            fail("Reordered chunks should have failed")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test fun encryptFromStreamsAndPropagatesWriterErrors() {
        val plain = "piped archive stream payload".repeat(200).toByteArray()
        val encOut = ByteArrayOutputStream()
        BackupCryptoCore.encryptFrom(pass, encOut, fastIter, 1024) { out -> out.write(plain) }
        val decOut = ByteArrayOutputStream()
        BackupCryptoCore.decrypt(ByteArrayInputStream(encOut.toByteArray()), decOut, pass)
        assertArrayEquals(plain, decOut.toByteArray())

        try {
            BackupCryptoCore.encryptFrom(pass, ByteArrayOutputStream(), fastIter, 1024) {
                throw IOException("disk read error")
            }
            fail("Expected writer exception to propagate")
        } catch (e: IOException) {
            assertEquals("disk read error", e.message)
        }
    }
}
