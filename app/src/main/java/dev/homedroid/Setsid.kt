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
 *
 * Android 5 (Lollipop) has no setsid at all - toolbox predates toybox, which only arrived
 * with Marshmallow - so there the prefix is empty and programs run as plain children of
 * the app. With no session to signal, stops sweep the daemon's /proc descendants with
 * [killTree] instead (what the process-group kill would have caught).
 */
object Setsid {
    private const val BIN = "/system/bin/setsid"

    /** argv prefix to put in front of a command; empty on Android 5, which has no setsid. */
    val prefix: List<String> by lazy {
        when {
            !File(BIN).canExecute() -> emptyList()
            supportsWait() -> listOf(BIN, "-w")
            else -> listOf(BIN)
        }
    }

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
        if (prefix.isEmpty()) return pid  // no setsid: no session leader to look for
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

    /** Parent of every process in /proc, for [killTree]. */
    private fun parents(): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        File("/proc").list()?.forEach { pid ->
            val p = pid.toIntOrNull() ?: return@forEach
            readStat(p)?.let { out[p] = it.ppid }
        }
        return out
    }

    /**
     * Signals [pid] and every descendant it left behind (deepest first, so grandchildren go
     * before the parent can notice and reparent them) with SIGKILL or SIGTERM. For the
     * process groups setsid creates this is a no-op; on Android 5 it's the only stop there
     * is. Returns true when anything was signalled.
     */
    fun killTree(pid: Int, force: Boolean): Boolean {
        if (pid <= 0) return false
        val tree = parents()
        val kids = tree.entries.filter { it.value == pid }.map { it.key }
        var hit = false
        for (child in kids) hit = killTree(child, force) || hit
        try {
            android.system.Os.kill(pid, if (force) android.system.OsConstants.SIGKILL else android.system.OsConstants.SIGTERM)
            hit = true
        } catch (_: Exception) {
        }
        return hit
    }

    private fun listPids(): List<Int> = File("/proc").list()?.mapNotNull { it.toIntOrNull() } ?: emptyList()
}
