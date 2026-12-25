package dev.homedroid

import java.util.concurrent.TimeUnit

/**
 * Process methods that Android only grew in 8.0 (API 26): isAlive(), destroyForcibly() and
 * waitFor(timeout, unit). Homedroid also runs on Android 7.1, so these go through java.lang
 * only APIs that every version has.
 */
object Procs {
    private val destroyForcibly = try { Process::class.java.getMethod("destroyForcibly") } catch (_: Throwable) { null }

    /** Whether [p] is still running (Process.isAlive is API 26). */
    fun isAlive(p: Process): Boolean = try {
        p.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    /** Waits up to [timeout] for [p] to exit; true if it did. */
    fun waitFor(p: Process, timeout: Long, unit: TimeUnit): Boolean {
        val deadline = System.nanoTime() + unit.toNanos(timeout)
        while (true) {
            if (!isAlive(p)) return true
            if (System.nanoTime() >= deadline) return false
            try {
                Thread.sleep(25)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return !isAlive(p)
            }
        }
    }

    /** SIGKILL where the platform allows it, SIGTERM otherwise. */
    fun destroyForcibly(p: Process) {
        if (destroyForcibly != null) {
            try {
                destroyForcibly.invoke(p)
                return
            } catch (_: Exception) {
            }
        }
        p.destroy()
    }
}
