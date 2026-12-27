package dev.homedroid

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A download that survives dropped connections: when a read fails or the data ends before [size],
 * it waits a little and continues from the same byte with a new connection.
 *
 * [open] returns the data from the given offset on. It is first called on the first read. A
 * [Refused] from it is final; any other [IOException] counts as a dropped connection. It gives up after
 * [maxDrops] drops in a row, where only [PROGRESS_BYTES] of new data ends a row, so a server that
 * sends a few bytes per connection can't keep it going forever. The caller must check the whole
 * content's digest: a file that changed between two connections isn't noticed here.
 */
internal class ResumingInputStream(
    /** The full size, or 0 when unknown: then an early end can't be told from the real one. */
    private val size: Long,
    private val maxDrops: Int = 5,
    /** Replaces the wait between tries in tests; by default [close] ends it early. */
    private val pause: ((Long) -> Unit)? = null,
    private val onDrop: (offset: Long) -> Unit = {},
    private val open: (offset: Long) -> InputStream,
) : InputStream() {
    /** The server answered and said no, so asking again is pointless. */
    class Refused(message: String) : IOException(message)

    @Volatile private var current: InputStream? = null
    @Volatile private var closed = false
    private val closing = CountDownLatch(1)
    private var offset = 0L
    private var drops = 0
    private var progress = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (true) {
            if (closed) throw IOException("stream closed")
            try {
                val input = current ?: open(offset).also {
                    current = it
                    // Closed by another thread while connecting: close() didn't see this one.
                    if (closed) it.close()
                }
                val n = input.read(b, off, len)
                if (n >= 0) {
                    offset += n
                    progress += n
                    if (progress >= PROGRESS_BYTES) drops = 0
                    return n
                }
                if (offset >= size) return -1
                throw IOException("connection lost after $offset of $size bytes")
            } catch (e: Refused) {
                throw e
            } catch (e: IOException) {
                if (closed || ++drops > maxDrops) throw e
                progress = 0
                runCatching { current?.close() }
                current = null
                onDrop(offset)
                val wait = 1000L shl (drops - 1)
                pause?.invoke(wait) ?: closing.await(wait, TimeUnit.MILLISECONDS)
            }
        }
    }

    // GZIPInputStream asks this to find out whether another gzip member follows.
    override fun available(): Int = current?.available() ?: 0

    override fun close() {
        closed = true
        closing.countDown()
        current?.close()
    }

    companion object {
        const val PROGRESS_BYTES = 1L shl 20

        /** Whether [contentRange] (like "bytes 100-199/200") starts at [offset]. */
        fun startsAt(contentRange: String?, offset: Long): Boolean =
            contentRange?.trim()?.startsWith("bytes $offset-", ignoreCase = true) == true

        /** Reads past the first [count] bytes, for a server that ignored the range and sent everything. */
        fun discard(input: InputStream, count: Long) {
            val buf = ByteArray(1 shl 16)
            var left = count
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) throw IOException("connection lost while skipping to byte $count")
                left -= n
            }
        }
    }
}
