package dev.homedroid

import java.io.File
import java.io.FileWriter
import java.io.RandomAccessFile

/**
 * Fixed-size tail of a log, for the UI. It can start from the end of a file ([seed]) and keep
 * a copy of every line in one ([persistTo]), so the logs shown survive a server restart, the
 * app being killed, and app updates. File errors are ignored: the log stays in memory.
 */
class LogRing(private val capacity: Int) {
    private val lines = ArrayDeque<String>(capacity)
    private var file: File? = null
    private var maxBytes = 0L

    @Synchronized
    fun add(line: String) {
        push(line)
        val f = file ?: return
        try {
            if (f.length() > maxBytes) f.writeText(lines.joinToString("\n", postfix = "\n"))
            else FileWriter(f, true).use { it.write(line.replace('\n', ' ') + "\n") }
        } catch (_: Exception) {
        }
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

    /** Seeds from [f] and appends every later line to it, rewriting it as just the tail once it passes [max] bytes. */
    @Synchronized
    fun persistTo(f: File, max: Long = 256 * 1024L) {
        if (file?.path == f.path) return
        seed(f)
        f.parentFile?.mkdirs()
        file = f
        maxBytes = max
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
