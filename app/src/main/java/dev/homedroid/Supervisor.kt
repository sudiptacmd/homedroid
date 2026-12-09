package dev.homedroid

import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.SIGKILL
import android.system.OsConstants.SIGTERM
import java.io.File
import java.io.FileWriter

/**
 * Runs each [Spec] on its own thread and restarts it with exponential backoff when it exits.
 *
 * Every daemon starts in its own session (setsid), and stops are sent to that whole process
 * group. Signalling only the direct child isn't enough: proot ignores SIGTERM, and killing it
 * orphans the program it was tracing.
 */
class Supervisor(private val paths: Paths, specs: List<Spec>) {
    enum class State { STARTING, RUNNING, BACKOFF, STOPPED }

    @Volatile var daemons: List<Daemon> = specs.map { Daemon(it) }; private set
    private var stopped = false

    fun start() = daemons.forEach { it.start() }

    /** Sends SIGTERM to everything, then SIGKILLs whatever is still alive after a grace period. */
    @Synchronized fun stop() {
        stopped = true
        halt(daemons)
    }

    /** Stops and drops the daemons named [names]; every other daemon keeps running. */
    @Synchronized fun remove(names: Collection<String>) {
        val gone = daemons.filter { it.spec.name in names }
        if (gone.isEmpty()) return
        daemons = daemons - gone.toSet()
        halt(gone)
    }

    /** Starts a daemon for each of [specs], replacing any running under the same name. */
    @Synchronized fun add(specs: List<Spec>) {
        if (stopped || specs.isEmpty()) return
        remove(specs.map { it.name })
        val fresh = specs.map { Daemon(it) }
        daemons = daemons + fresh
        fresh.forEach { it.start() }
    }

    /**
     * Brings the running daemon set in line with [desired]:
     * - Stops and removes daemons dropped from [desired], whose [Spec] changed, or in [forceRestart].
     * - Starts fresh daemons for added, changed, or forced entries (only after old ones exit).
     * - Leaves every unchanged daemon running untouched, preserving [desired] order.
     */
    @Synchronized fun reconcile(
        desired: List<Spec>,
        forceRestart: Set<String> = emptySet(),
    ): SupervisorCore.ReconcilePlan {
        if (stopped) return SupervisorCore.ReconcilePlan(emptyList(), emptyList(), emptyList())
        val plan = SupervisorCore.plan(daemons.map { it.spec }, desired, forceRestart)
        if (plan.isEmpty) return plan
        val stopSet = plan.toStop.toSet()
        val gone = daemons.filter { it.spec.name in stopSet }
        val kept = daemons.filterNot { it.spec.name in stopSet }
        if (gone.isNotEmpty()) {
            daemons = kept
            halt(gone)
        }
        if (stopped) return plan
        val fresh = plan.toStart.map { Daemon(it) }
        if (fresh.isNotEmpty()) {
            val byName = (kept + fresh).associateBy { it.spec.name }
            val desiredOrder = desired.map { it.name }.distinct()
            daemons = desiredOrder.mapNotNull { byName[it] }
            fresh.forEach { it.start() }
        }
        return plan
    }

    private fun halt(list: List<Daemon>) {
        if (list.isEmpty()) return
        list.forEach { it.signalStop() }
        val graceDeadline = SystemClock.elapsedRealtime() + GRACE_MS
        list.forEach { it.awaitThread(graceDeadline) }
        val stubborn = list.filter { it.isAlive() }
        if (stubborn.isEmpty()) return
        stubborn.forEach { it.forceKill() }
        val killDeadline = SystemClock.elapsedRealtime() + KILL_WAIT_MS
        stubborn.forEach { it.awaitThread(killDeadline) }
    }

    inner class Daemon(val spec: Spec) {
        @Volatile var state = State.STARTING; private set
        @Volatile var restarts = 0; private set
        /** Starts with the end of the output file, so a restart (or an app update) keeps what came before. */
        val log = LogRing(200).apply { seed(File(paths.logs, "${spec.name}.log")) }

        @Volatile private var process: Process? = null
        @Volatile private var pgid = 0
        @Volatile private var stopping = false
        @Volatile private var restartRequested = false
        private var thread: Thread? = null

        fun start() {
            thread = Thread(::loop, "sv-${spec.name}").apply { isDaemon = true; start() }
        }

        fun signalStop() {
            stopping = true
            if (!killGroup(SIGTERM)) process?.destroy()
            thread?.interrupt()
        }

        /** Stops the daemon's processes; the loop starts it again straight away. */
        fun restart() {
            restartRequested = true
            log.add("! restart requested")
            if (!killGroup(SIGTERM)) process?.destroy()
        }

        fun isAlive(): Boolean = thread?.isAlive == true || process?.isAlive == true

        fun awaitThread(deadlineMs: Long) {
            val remaining = deadlineMs - SystemClock.elapsedRealtime()
            // Guard strictly > 0: Thread.join(0) waits forever in Java.
            if (remaining > 0) thread?.join(remaining)
        }

        fun forceKill() {
            killGroup(SIGKILL)
            process?.takeIf { it.isAlive }?.destroyForcibly()
        }

        /** Signals the daemon's process group; false if there's no group to signal. */
        private fun killGroup(signal: Int): Boolean {
            val id = pgid.takeIf { it > 0 } ?: return false
            return try {
                Os.kill(-id, signal)
                true
            } catch (_: ErrnoException) {
                false
            }
        }

        private fun loop() {
            var backoff = MIN_BACKOFF_MS
            while (!stopping) {
                val t0 = SystemClock.elapsedRealtime()
                val rc = try {
                    runOnce()
                } catch (e: Exception) {
                    log.add("! ${e.message}")
                    -1
                }
                if (stopping) break
                if (restartRequested) {
                    restartRequested = false
                    backoff = MIN_BACKOFF_MS
                    continue
                }
                if (SystemClock.elapsedRealtime() - t0 > STABLE_MS) backoff = MIN_BACKOFF_MS
                restarts++
                state = State.BACKOFF
                log.add("! exited with $rc, restarting in ${backoff / 1000}s")
                try {
                    Thread.sleep(backoff)
                } catch (_: InterruptedException) {
                    break
                }
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
            state = State.STOPPED
        }

        private fun runOnce(): Int {
            val pb = ProcessBuilder(Setsid.prefix + spec.command).directory(spec.workdir ?: paths.home).redirectErrorStream(true)
            pb.environment().putAll(paths.env())
            pb.environment().putAll(spec.env)
            val p = pb.start()
            process = p
            // setsid either execs in place or (Android 11/12 toybox) forks; see Setsid.
            pgid = Setsid.groupOf(pidOf(p))
            if (stopping) signalStop()
            state = State.RUNNING
            p.outputStream.close()

            val file = File(paths.logs, "${spec.name}.log")
            var out = FileWriter(file, true)
            var written = file.length()
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    log.add(line)
                    if (written > MAX_LOG_BYTES) {
                        out.close()
                        file.renameTo(File(file.path + ".1"))
                        out = FileWriter(file)
                        written = 0
                    }
                    out.write(line)
                    out.write("\n")
                    out.flush()
                    written += line.length + 1
                }
            } finally {
                out.close()
            }
            val rc = p.waitFor()
            // Don't leave anything the daemon spawned running into the next attempt.
            killGroup(SIGKILL)
            pgid = 0
            return rc
        }
    }

    companion object {
        // Android has no Process.pid(); its Process.toString() is "Process[pid=123, ...]".
        private val PID = Regex("""pid=(\d+)""")

        private fun pidOf(p: Process) = PID.find(p.toString())?.groupValues?.get(1)?.toInt() ?: 0

        private const val MIN_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private const val STABLE_MS = 60_000L
        private const val GRACE_MS = 3_000L
        private const val KILL_WAIT_MS = 500L
        private const val MAX_LOG_BYTES = 512 * 1024L
    }
}
