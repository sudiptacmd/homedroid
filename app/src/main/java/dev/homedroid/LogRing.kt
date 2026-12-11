package dev.homedroid

import java.io.File
import java.io.RandomAccessFile

/**
 * Fixed-size tail of a log, for the UI. It can start from the end of a file ([seed]) and keep
 * a copy of every line in one ([persistTo]), so the logs shown survive a server restart, the
 * app being killed, and app updates. Lines reach the file in batches ([BufferedLogFile]); call
 * [flush] at a point that must not lose them. With [LogStore.memoryOnly] on, nothing is read
 * from or written to the file. File errors are ignored: the log stays in memory.
 */
class LogRing(private val capacity: Int) {
    private val lines = ArrayDeque<String>(capacity)
    @Volatile private var sink: BufferedLogFile? = null

    fun add(line: String) {
        synchronized(this) { push(line) }
        // Outside the ring's lock: the sink takes its own, and the flusher thread holds that one.
        sink?.append(line)
    }

    @Synchronized
    fun tail(n: Int): List<String> = lines.takeLast(n)

    /** Adds the last lines of [f], if it exists, ahead of anything logged since. */
    @Synchronized
    fun seed(f: File) {
        val newer = lines.toList()
        lines.clear()
        (lastLines(f, capacity) + newer).takeLast(capacity).forEach(::push)
    }

    /**
     * Seeds from [f] (unless logs are memory only) and appends every later line to it, rewriting
     * it as just the tail once it passes [max] bytes.
     */
    @Synchronized
    fun persistTo(f: File, max: Long = 256 * 1024L) {
        if (sink?.file?.path == f.path) return
        if (!LogStore.memoryOnly) seed(f)
        sink?.close()
        sink = LogStore.open(f, max, BufferedLogFile.Rollover.KeepTail(capacity))
    }

    /** Writes lines still waiting for the file. */
    fun flush() {
        sink?.flush()
    }

    /** Writes what is waiting and stops copying lines to the file (tests reset shared rings with it). */
    @Synchronized
    internal fun stopPersisting() {
        sink?.close()
        sink = null
    }

    private fun push(line: String) {
        if (lines.size == capacity) lines.removeFirst()
        lines.addLast(line)
    }

    companion object {
        /** The last [n] lines of [f], reading at most its final 64 KB; empty when it can't be read. */
        fun lastLines(f: File, n: Int): List<String> = try {
            if (!f.isFile || n <= 0) emptyList() else RandomAccessFile(f, "r").use { raf ->
                val len = raf.length()
                val start = maxOf(0L, len - 64 * 1024)
                val buf = ByteArray((len - start).toInt())
                raf.seek(start)
                raf.readFully(buf)
                var text = String(buf, Charsets.UTF_8)
                // Started mid-file: the first line is probably cut.
                if (start > 0) text = text.substringAfter('\n', "")
                text.split('\n').filter { it.isNotEmpty() }.takeLast(n)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
