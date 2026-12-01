package dev.homedroid

import java.io.File

/**
 * Starts programs in their own session through /system/bin/setsid and finds the process group
 * to signal.
 *
 * On Android 11 and 12 the system setsid (toybox 0.8.3/0.8.4) calls setpgid(0,0) before setsid(),
 * so setsid() always fails, the program is forked into the background and setsid exits 0 straight
 * away. Callers then think the program exited. With `-w` setsid waits for that child instead, so
 * it's used whenever the toybox supports it (Android 10's has no `-w`, and doesn't have the bug).
 *
 * When setsid forked, the program's process group is the child's pid, not setsid's, so
 * [groupOf] looks it up in /proc.
 */
object Setsid {
    private const val BIN = "/system/bin/setsid"

    /** argv prefix to put in front of a command. */
    val prefix: List<String> by lazy { if (supportsWait()) listOf(BIN, "-w") else listOf(BIN) }

    private fun supportsWait(): Boolean = try {
        val p = ProcessBuilder(BIN, "-w", "/system/bin/true").redirectErrorStream(true).start()
        p.outputStream.close()
        p.inputStream.readBytes()
        p.waitFor() == 0
    } catch (_: Exception) {
        false
    }

    /** /proc/<pid>/stat fields this needs. */
    data class Stat(val ppid: Int, val pgrp: Int, val session: Int)

    /** Parses /proc/<pid>/stat; the command name may itself contain spaces and parentheses. */
    fun parseStat(text: String): Stat? {
        val close = text.lastIndexOf(')')
        if (close < 0) return null
        val f = text.substring(close + 1).trim().split(' ')
        // f[0] state, f[1] ppid, f[2] pgrp, f[3] session
        if (f.size < 4) return null
        val ppid = f[1].toIntOrNull() ?: return null
        val pgrp = f[2].toIntOrNull() ?: return null
        val session = f[3].toIntOrNull() ?: return null
        return Stat(ppid, pgrp, session)
    }

    /**
     * The process group started by setsid running as [pid], or null if it can't be told yet:
     * [pid] itself when setsid replaced itself with the program, or the forked child that leads
     * its own session when it didn't.
     */
    fun resolveGroup(pid: Int, stat: (Int) -> Stat?, pids: () -> List<Int>): Int? {
        val own = stat(pid) ?: return null
        if (own.session == pid) return pid
        return pids().firstOrNull { child ->
            child != pid && stat(child)?.let { it.ppid == pid && it.session == child && it.pgrp == child } == true
        }
    }

    /** Waits up to [timeoutMs] for [resolveGroup] to find the group, falling back to [pid]. */
    fun groupOf(pid: Int, timeoutMs: Long = 1_000): Int {
        if (pid <= 0) return pid
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            resolveGroup(pid, ::readStat, ::listPids)?.let { return it }
            if (System.nanoTime() >= deadline) return pid
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return pid
            }
        }
    }

    private fun readStat(pid: Int): Stat? = try {
        parseStat(File("/proc/$pid/stat").readText())
    } catch (_: Exception) {
        null
    }

    private fun listPids(): List<Int> = File("/proc").list()?.mapNotNull { it.toIntOrNull() } ?: emptyList()
}
