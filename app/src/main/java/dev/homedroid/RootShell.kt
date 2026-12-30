package dev.homedroid

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * One long-lived `su` session. Commands run one at a time, each in a subshell whose output ends
 * with a marker line carrying its exit status ([RootCore.wrap]). Keeping one session means the
 * root manager is asked once, not on every command.
 *
 * No Android imports: the session is tested against `/bin/sh` standing in for `su`.
 */
class RootShell(private val argv: List<String>) {
    class Result(val code: Int, val output: String) {
        val ok get() = code == 0
        val outcome get() = RootCore.Outcome.of(code, output)
    }

    private var retired = false
    private var process: Process? = null
    private var writer: OutputStreamWriter? = null
    /** Lines read by the reader thread; null marks the end of the stream. */
    private var lines: LinkedBlockingQueue<Any>? = null
    private val random = java.security.SecureRandom()

    private object Eof

    /** Whether the session is running. */
    @get:Synchronized val alive: Boolean get() = process?.isAlive == true

    @Synchronized private fun open(): Boolean {
        if (process?.isAlive == true) return true
        close()
        return try {
            val p = ProcessBuilder(argv).redirectErrorStream(true).start()
            val queue = LinkedBlockingQueue<Any>()
            Thread({
                try {
                    BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                        while (true) queue.put(r.readLine() ?: break)
                    }
                } catch (_: Exception) {
                } finally { queue.put(Eof) }
            }, "root-shell-reader").apply { isDaemon = true }.start()
            process = p; writer = OutputStreamWriter(p.outputStream, Charsets.UTF_8); lines = queue
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Runs [script] as root and waits up to [timeoutMs]. A command that times out closes the session
     * (its state is unknown); the next call opens a new one.
     */
    @Synchronized fun run(script: String, timeoutMs: Long = RootCore.COMMAND_TIMEOUT_MS): Result {
        if (retired || !open()) return Result(RootCore.NO_SHELL_CODE, "")
        val marker = RootCore.marker(random.nextLong())
        val queue = lines!!
        try {
            writer!!.apply { write(RootCore.wrap(script, marker)); flush() }
        } catch (_: Exception) {
            close(); return Result(RootCore.NO_SHELL_CODE, "")
        }
        val out = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val left = deadline - System.nanoTime()
            val item = if (left <= 0) null else queue.poll(left, TimeUnit.NANOSECONDS)
            if (item == null) { close(); return Result(RootCore.TIMEOUT_CODE, out.toString()) }
            if (item === Eof) { close(); return Result(RootCore.NO_SHELL_CODE, out.toString()) }
            val line = item as String
            val end = RootCore.endStatus(line, marker)
            if (end != null) {
                if (end.first.isNotEmpty()) out.append(end.first)
                return Result(end.second, out.toString().trimEnd('\n'))
            }
            if (out.length < MAX_OUTPUT) out.append(line).append('\n')
        }
    }

    @Synchronized fun close() {
        try { writer?.close() } catch (_: Exception) {}
        process?.destroy()
        process = null; writer = null; lines = null
    }

    /** [close], for good: a caller that still holds this session gets no shell instead of opening `su` again. */
    @Synchronized fun retire() { retired = true; close() }

    companion object {
        /** Output beyond this is dropped: commands are status checks and small reads. */
        const val MAX_OUTPUT = 256 * 1024
    }
}
