package dev.homedroid

import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Process-wide switch and flusher for Homedroid's own log files (issue #146).
 *
 * [memoryOnly] mirrors [Config.memoryOnlyLogs]; set it from the config before anything logs
 * ([ServerService.onCreate], [AppsActivity.onCreate]) and change it only through
 * [setMemoryOnly]. Open [BufferedLogFile]s are flushed every [LogStoreCore.FLUSH_INTERVAL_MS]
 * by one daemon thread, so a quiet log's last lines don't wait for its next line.
 */
object LogStore {
    @Volatile var memoryOnly = false
        private set

    private val open: MutableSet<BufferedLogFile> = Collections.newSetFromMap(ConcurrentHashMap())
    private var timer: ScheduledExecutorService? = null

    /** True while logs may be written to storage. */
    val persisting: () -> Boolean = { !memoryOnly }

    /** Switching to memory only first writes what is already waiting, then nothing more. */
    fun setMemoryOnly(on: Boolean) {
        if (on && !memoryOnly) flushAll()
        memoryOnly = on
    }

    /** A buffered log file that follows [memoryOnly] and is flushed periodically until closed. */
    fun open(file: File, maxBytes: Long, rollover: BufferedLogFile.Rollover = BufferedLogFile.Rollover.Rename): BufferedLogFile =
        BufferedLogFile(file, maxBytes, rollover, persist = persisting, onClose = { open.remove(it) }).also {
            open.add(it)
            ensureTimer()
        }

    /** Writes every open log's waiting lines, e.g. when the server stops. */
    fun flushAll() = open.forEach { it.flush() }

    @Synchronized private fun ensureTimer() {
        if (timer != null) return
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "log-flush").apply { isDaemon = true } }.apply {
            scheduleWithFixedDelay({
                open.forEach { runCatching { it.flushIfDue() } }
            }, LogStoreCore.FLUSH_INTERVAL_MS, LogStoreCore.FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }
    }
}
