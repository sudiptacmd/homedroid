package dev.homedroid

import java.io.File
import java.io.FileOutputStream

/**
 * Pure rules for how Homedroid's own logs reach storage (issue #146): how often buffered lines
 * are flushed, and what changes when the user keeps logs in memory only. No Android imports.
 */
object LogStoreCore {
    /** Buffered lines are written at most this often while a log is busy (and on close). */
    const val FLUSH_INTERVAL_MS = 5_000L

    /** A burst this large is written straight away rather than waiting for the interval. */
    const val FLUSH_CHARS = 32 * 1024

    /** If storage keeps failing, at most this much (the newest lines) waits in memory. */
    const val MAX_PENDING_CHARS = 256 * 1024

    /** Whether lines waiting for [sinceFlushMs] that add up to [pendingChars] should be written now. */
    fun shouldFlush(pendingChars: Int, sinceFlushMs: Long, intervalMs: Long = FLUSH_INTERVAL_MS, flushChars: Int = FLUSH_CHARS): Boolean =
        pendingChars > 0 && (pendingChars >= flushChars || sinceFlushMs >= intervalMs)

    /** The settings API value: a JSON boolean, or null when it is anything else. */
    fun parseSetting(value: Any?): Boolean? = value as? Boolean

    /** sshd's session-history arguments: none when logs stay in memory, so sshd records nothing. */
    fun sshdSessionLogArgs(path: String, memoryOnly: Boolean): List<String> =
        if (memoryOnly) emptyList() else listOf("-session-log", path)

    /**
     * Keeps the newest [max] characters of [pending], cut at a line start, so a log whose
     * file can't be written doesn't grow without limit.
     */
    fun cap(pending: StringBuilder, max: Int = MAX_PENDING_CHARS) {
        if (pending.length <= max) return
        var start = pending.length - max
        val nl = pending.indexOf("\n", start - 1)
        start = if (nl in (start - 1) until pending.length) nl + 1 else start
        pending.delete(0, start)
    }

    private val TIME = Regex(""""time"\s*:\s*(\d+)""")

    /**
     * The newest [limit] JSON lines of [a] and [b] together, oldest first, ordered by their
     * "time" field (lines without one keep their place relative to their neighbours).
     */
    fun mergeByTime(a: List<String>, b: List<String>, limit: Int): List<String> =
        (a + b).withIndex()
            .sortedWith(compareBy({ TIME.find(it.value)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MIN_VALUE }, { it.index }))
            .map { it.value }
            .takeLast(limit.coerceAtLeast(0))
}

/**
 * A log file that is written in batches: lines wait in memory and reach storage when
 * [LogStoreCore.shouldFlush] says so, when [flushIfDue] runs after a quiet interval, or on
 * [flush] / [close]. While [persist] returns false nothing is written and waiting lines are
 * dropped, so a "memory only" log never opens the file.
 *
 * Writes use plain java.io, which still works on an interrupted thread (a daemon's thread is
 * interrupted as it stops, and its last lines are flushed then).
 */
class BufferedLogFile(
    val file: File,
    private val maxBytes: Long,
    private val rollover: Rollover = Rollover.Rename,
    private val persist: () -> Boolean = { true },
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val intervalMs: Long = LogStoreCore.FLUSH_INTERVAL_MS,
    private val flushChars: Int = LogStoreCore.FLUSH_CHARS,
    private val maxPendingChars: Int = LogStoreCore.MAX_PENDING_CHARS,
    private val onClose: (BufferedLogFile) -> Unit = {},
) {
    /** What happens once the file passes its size limit. */
    sealed interface Rollover {
        /** The file becomes `<name>.1` (replacing an older one) and a new file starts. */
        object Rename : Rollover
        /** The file is rewritten as just its newest [lines] lines. */
        data class KeepTail(val lines: Int) : Rollover
    }

    private val pending = StringBuilder()
    private var lastFlush = clockMs()
    @Volatile var closed = false; private set

    @Synchronized
    fun append(line: String) {
        if (!persist()) {
            pending.setLength(0)
            return
        }
        pending.append(line.replace('\n', ' ')).append('\n')
        if (LogStoreCore.shouldFlush(pending.length, clockMs() - lastFlush, intervalMs, flushChars)) write()
        else LogStoreCore.cap(pending, maxPendingChars)
    }

    /** Writes waiting lines if they have waited a full interval; for the periodic flusher. */
    @Synchronized
    fun flushIfDue() {
        if (LogStoreCore.shouldFlush(pending.length, clockMs() - lastFlush, intervalMs, Int.MAX_VALUE)) write()
    }

    @Synchronized
    fun flush() = write()

    /** Writes what is left; later lines are still accepted and flushed by the next [flush]. */
    fun close() {
        flush()
        closed = true
        onClose(this)
    }

    @Synchronized
    fun pendingChars(): Int = pending.length

    private fun write() {
        lastFlush = clockMs()
        if (pending.isEmpty()) return
        if (!persist()) {
            pending.setLength(0)
            return
        }
        try {
            file.parentFile?.mkdirs()
            val bytes = pending.toString().toByteArray(Charsets.UTF_8)
            if (file.length() + bytes.size > maxBytes && file.length() > 0) {
                when (rollover) {
                    Rollover.Rename -> file.renameTo(File(file.path + ".1"))
                    is Rollover.KeepTail -> {
                        val lines = (LogRing.lastLines(file, rollover.lines) + pending.split('\n').filter { it.isNotEmpty() })
                            .takeLast(rollover.lines)
                        FileOutputStream(file, false).use { it.write(lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)) }
                        pending.setLength(0)
                        return
                    }
                }
            }
            FileOutputStream(file, true).use { it.write(bytes) }
            pending.setLength(0)
        } catch (_: Exception) {
            // Storage is unavailable: keep the newest lines for the next try.
            LogStoreCore.cap(pending, maxPendingChars)
        }
    }
}
