package dev.homedroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

class ResumingInputStreamTest {
    private val data = Random(1).nextBytes(5_000_000)
    private val offsets = mutableListOf<Long>()
    private val pauses = mutableListOf<Long>()

    /** Serves [bytes] from an offset, but each connection ends (or fails) after [perConnection] bytes. */
    private fun flaky(bytes: ByteArray, perConnection: Int, failing: Boolean): (Long) -> InputStream = { from ->
        offsets += from
        val end = minOf(bytes.size.toLong(), from + perConnection).toInt()
        val part = ByteArrayInputStream(bytes, from.toInt(), end - from.toInt())
        object : InputStream() {
            override fun read() = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = part.read(b, off, len)
                if (n < 0 && failing && end < bytes.size) throw IOException("connection reset")
                return n
            }
            override fun available() = part.available()
        }
    }

    private fun stream(size: Long, open: (Long) -> InputStream) = ResumingInputStream(size, pause = { pauses += it }, open = open)

    @Test fun continuesFromTheSameByteAfterErrorsAndEarlyEnds() {
        for (failing in listOf(true, false)) {
            offsets.clear()
            val got = stream(data.size.toLong(), flaky(data, 2_000_000, failing)).use { it.readBytes() }
            assertArrayEquals(data, got)
            assertEquals(listOf(0L, 2_000_000L, 4_000_000L), offsets)
        }
    }

    @Test fun anUninterruptedDownloadUsesOneConnection() {
        assertArrayEquals(data, stream(data.size.toLong(), flaky(data, data.size, true)).use { it.readBytes() })
        assertEquals(listOf(0L), offsets)
        assertTrue(pauses.isEmpty())
    }

    @Test fun givesUpAfterDropsInARowAndWaitsLongerEachTime() {
        // A few bytes per connection are not progress, or a hostile server could keep this going forever.
        assertThrows(IOException::class.java) { stream(data.size.toLong(), flaky(data, 10, true)).readBytes() }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L), pauses)
        assertEquals(6, offsets.size)
    }

    @Test fun earlierProgressDoesNotKeepResettingTheLimit() {
        // One good stretch of 2 MB, then a few bytes per connection: still only five more tries.
        assertThrows(IOException::class.java) {
            stream(data.size.toLong()) { from -> flaky(data, if (from == 0L) 2_000_000 else 10, true)(from) }.readBytes()
        }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L), pauses)
        assertEquals(listOf(0L, 2_000_000L, 2_000_010L, 2_000_020L, 2_000_030L, 2_000_040L), offsets)
    }

    @Test fun enoughNewDataEndsARowOfDrops() {
        assertArrayEquals(data, stream(data.size.toLong(), flaky(data, 1 shl 19, true).let { slow ->
            { from -> if (from < (1 shl 20)) slow(from) else flaky(data, 1 shl 20, true)(from) }
        }).readBytes())
    }

    @Test fun aFailedFirstConnectionIsRetriedButARefusalIsNot() {
        var tries = 0
        val got = stream(data.size.toLong()) { from ->
            if (++tries == 1) throw IOException("timeout")
            ByteArrayInputStream(data, from.toInt(), data.size)
        }.readBytes()
        assertArrayEquals(data, got)

        pauses.clear()
        assertThrows(ResumingInputStream.Refused::class.java) {
            stream(10) { throw ResumingInputStream.Refused("HTTP 404") }.read()
        }
        assertTrue(pauses.isEmpty())
    }

    @Test fun unknownSizeEndsWhereTheServerEnds() {
        assertEquals(100, stream(0, flaky(data, 100, false)).readBytes().size)
        assertEquals(listOf(0L), offsets)
    }

    @Test fun neverReopensAfterClose() {
        val s = stream(data.size.toLong(), flaky(data, 100, true))
        s.read()
        s.close()
        assertThrows(IOException::class.java) { s.read() }
        assertEquals(listOf(0L), offsets)
    }

    @Test fun closingWhileConnectingClosesTheNewConnection() {
        var closes = 0
        lateinit var s: ResumingInputStream
        s = stream(10) { s.close(); object : InputStream() {
            override fun read() = throw IOException("closed")
            override fun close() { closes++ }
        } }
        assertThrows(IOException::class.java) { s.read() }
        assertEquals(1, closes)
        assertTrue(pauses.isEmpty())
    }

    @Test fun closingEndsTheWaitBetweenTries() {
        val dropped = java.util.concurrent.CountDownLatch(1)
        // The first waits add up to seconds; close() must not have to sit them out.
        val s = ResumingInputStream(10, onDrop = { dropped.countDown() }) { throw IOException("offline") }
        val reader = Thread { runCatching { s.read() } }.apply { start() }
        dropped.await()
        val start = System.nanoTime()
        s.close()
        reader.join(5000)
        assertFalse(reader.isAlive)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 900)
    }

    @Test fun aGzipLayerSurvivesDropsAndACorruptOneIsStillRefused() {
        val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(data) } }.toByteArray()
        val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(gz).joinToString("") { "%02x".format(it) }
        val type = "application/vnd.oci.image.layer.v1.tar+gzip"
        var got = ByteArray(0)
        Oci.extractLayer(stream(gz.size.toLong(), flaky(gz, 1_500_000, true)), type, digest, { got = it.readBytes() })
        assertArrayEquals(data, got)
        assertTrue(offsets.size > 1)

        // The file changed between two connections: the digest check catches it.
        val changed = gz.clone().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThrows(IOException::class.java) {
            Oci.extractLayer(stream(gz.size.toLong()) { from -> flaky(if (from == 0L) gz else changed, 1_500_000, true)(from) },
                type, digest, { it.readBytes() })
        }
    }

    @Test fun rangeAnswersMustStartWhereAsked() {
        assertTrue(ResumingInputStream.startsAt("bytes 100-199/200", 100))
        assertTrue(ResumingInputStream.startsAt(" Bytes 100-199/*", 100))
        for (bad in listOf(null, "", "bytes 0-199/200", "bytes 1000-1999/2000", "bytes */200")) {
            assertFalse(ResumingInputStream.startsAt(bad, 100))
        }
    }

    @Test fun discardSkipsExactlyAndFailsOnAShortBody() {
        val input = ByteArrayInputStream(data)
        ResumingInputStream.discard(input, 100_000)
        assertEquals(data[100_000], input.read().toByte())
        assertThrows(IOException::class.java) { ResumingInputStream.discard(ByteArrayInputStream(ByteArray(5)), 6) }
    }
}
