package dev.homedroid

import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.SIGKILL
import android.system.OsConstants.SIGTERM
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs each [Spec] on its own thread and restarts it with exponential backoff when it exits.
 *
 * Every daemon starts in its own session (setsid), and stops are sent to that whole process
 * group. Signalling only the direct child isn't enough: proot ignores SIGTERM, and killing it
 * orphans the program it was tracing.
 */
class Supervisor internal constructor(
    private val logsDir: File,
    private val defaultWorkdir: File,
    private val baseEnv: () -> Map<String, String>,
    specs: List<Spec>,
    private val commandPrefix: () -> List<String> = { Setsid.prefix },
    private val groupOf: (Int) -> Int = { Setsid.groupOf(it) },
    private val signalGroup: (pgid: Int, force: Boolean) -> Boolean = { pgid, force ->
        try {
            Os.kill(-pgid, if (force) SIGKILL else SIGTERM)
            true
        } catch (_: ErrnoException) {
            false
        }
    },
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val graceMs: Long = GRACE_MS,
    private val killWaitMs: Long = KILL_WAIT_MS,
    /** False while logs are kept in memory only ([LogStore.memoryOnly]): no seeding from, or writing to, log files. */
    private val persistLogs: () -> Boolean = LogStore.persisting,
    /** Opens a daemon's output file; lines are buffered and flushed on an interval and when the output ends. */
    private val openLog: (File) -> BufferedLogFile = { LogStore.open(it, MAX_LOG_BYTES) },
    /**
     * Signals a daemon that runs as root (the experimental chroot feature): the app can't signal root processes, so
     * this asks root to. Returns false for every other daemon, which keeps the plain process-group kill below.
     */
    private val rootSignal: (spec: Spec, force: Boolean) -> Boolean = { _, _ -> false },
    /** Told how long a daemon ran and how it exited, when it stopped on its own (not for stops and restarts we asked for). */
    private val onExit: (spec: Spec, code: Int, ranMs: Long) -> Unit = { _, _, _ -> },
    /**
     * Called by [reconcile] once the daemons in stopped have ended and before any in starting begins, while the
     * stopped ones are still listed in [daemons]. What the new ones need from the old (file ownership) is settled here.
     */
    private val beforeStart: (stopped: List<Spec>, starting: List<Spec>) -> Unit = { _, _ -> },
    /** Asked before every start; while it says no (the daemon's files are still in use, or not ready) the start is retried with backoff. */
    private val mayStart: (Spec) -> Boolean = { true },
    /** What each daemon waits for before its first start (see [StartOrderCore]); replaced by every [reconcile]. */
    startWaits: Map<String, List<StartOrderCore.Wait>> = emptyMap(),
    private val portOpen: (Int) -> Boolean = ::loopbackOpen,
    private val waitTimeoutMs: Long = StartOrderCore.TIMEOUT_MS,
    private val waitPollMs: Long = StartOrderCore.POLL_MS,
    /** Where each daemon's session leader is noted, so a later app process can stop one left behind ([LeftoversCore]). */
    private val records: LeftoversCore.RecordStore? = null,
) {
    constructor(
        paths: Paths,
        specs: List<Spec>,
        rootSignal: (Spec, Boolean) -> Boolean = { _, _ -> false },
        onExit: (Spec, Int, Long) -> Unit = { _, _, _ -> },
        beforeStart: (List<Spec>, List<Spec>) -> Unit = { _, _ -> },
        mayStart: (Spec) -> Boolean = { true },
        startWaits: Map<String, List<StartOrderCore.Wait>> = emptyMap(),
    ) : this(
        logsDir = paths.logs,
        defaultWorkdir = paths.home,
        baseEnv = paths::env,
        specs = specs,
        rootSignal = rootSignal,
        onExit = onExit,
        beforeStart = beforeStart,
        mayStart = mayStart,
        startWaits = startWaits,
        records = Leftovers.records(paths),
    )
    enum class State { STARTING, RUNNING, BACKOFF, STOPPED }

    @Volatile var daemons: List<Daemon> = specs.map { Daemon(it) }; private set
    private var stopped = false
    @Volatile private var waits: Map<String, List<StartOrderCore.Wait>> = startWaits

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
        halt(gone)
        daemons = daemons - gone.toSet()
    }

    /**
     * Brings the running daemon set in line with [desired]:
     * - Stops and removes daemons dropped from [desired], whose [Spec] changed, or in [forceRestart].
     * - Starts fresh daemons for added, changed, or forced entries (only after old ones exit).
     * - Leaves every unchanged daemon running untouched; applies [desired] ordering when new
     *   daemons start (order-only diffs are a no-op).
     */
    @Synchronized fun reconcile(
        desired: List<Spec>,
        forceRestart: Set<String> = emptySet(),
        startWaits: Map<String, List<StartOrderCore.Wait>> = waits,
    ): SupervisorCore.ReconcilePlan {
        if (stopped) return SupervisorCore.ReconcilePlan(emptyList(), emptyList(), emptyList())
        // Read when a daemon first starts, never part of its Spec: a change here restarts nothing.
        waits = startWaits
        val plan = SupervisorCore.plan(daemons.map { it.spec }, desired, forceRestart)
        if (plan.isEmpty) return plan
        val stopSet = plan.toStop.toSet()
        val gone = daemons.filter { it.spec.name in stopSet }
        val kept = daemons.filterNot { it.spec.name in stopSet }
        if (gone.isNotEmpty()) {
            // Keep stopping daemons visible in [daemons] until processes actually exit.
            halt(gone)
            try { beforeStart(gone.map { it.spec }, plan.toStart) } catch (_: Exception) {}
            daemons = kept
        }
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
        val graceDeadline = clockMs() + graceMs
        list.forEach { it.awaitExit(graceDeadline) }
        // Always sweep every halted daemon's process group (descendants can survive if the
        // leader exited or runOnce unwound early before its own group cleanup).
        list.forEach { it.forceKill() }
        val stubborn = list.filter { it.isAlive() }
        if (stubborn.isEmpty()) return
        val killDeadline = clockMs() + killWaitMs
        stubborn.forEach { it.awaitExit(killDeadline) }
    }

    inner class Daemon(val spec: Spec) {
        @Volatile var state = State.STARTING; private set
        @Volatile var restarts = 0; private set
        /** Starts with the end of the output file, so a restart (or an app update) keeps what came before. */
        val log = LogRing(200).apply { if (persistLogs()) seed(File(logsDir, "${spec.name}.log")) }

        @Volatile private var process: Process? = null
        @Volatile private var pgid = 0
        @Volatile private var record: LeftoversCore.Record? = null
        @Volatile private var stopping = false
        @Volatile private var restartRequested = false
        private var thread: Thread? = null

        fun start() {
            thread = Thread(::loop, "sv-${spec.name}").apply { isDaemon = true; start() }
        }

        fun signalStop() {
            stopping = true
            if (!killGroup(force = false)) process?.destroy()
            thread?.interrupt()
        }

        /** Stops the daemon's processes; the loop starts it again straight away. */
        fun restart() {
            restartRequested = true
            log.add("! restart requested")
            if (!killGroup(force = false)) process?.destroy()
        }

        fun isAlive(): Boolean = thread?.isAlive == true || process?.isAlive == true

        fun awaitExit(deadlineMs: Long) {
            val threadRemaining = deadlineMs - clockMs()
            // Guard strictly > 0: Thread.join(0) waits forever in Java.
            if (threadRemaining > 0) thread?.join(threadRemaining)
            val proc = process
            if (proc != null && proc.isAlive) {
                val procRemaining = deadlineMs - clockMs()
                if (procRemaining > 0) {
                    try {
                        proc.waitFor(procRemaining, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }

        fun forceKill() {
            killGroup(force = true)
            process?.takeIf { it.isAlive }?.destroyForcibly()
            pgid = 0
            forget()
        }

        private fun forget() {
            try { record?.let { records?.clear(it) } } catch (_: Exception) {}
        }

        /** Signals the daemon's process group; false if there's no group to signal. */
        private fun killGroup(force: Boolean): Boolean {
            // A root daemon (chroot) first; for every other daemon this is a no-op returning false.
            val viaRoot = try { rootSignal(spec, force) } catch (_: Exception) { false }
            val id = pgid.takeIf { it > 0 } ?: return viaRoot
            return signalGroup(id, force) || viaRoot
        }

        private fun loop() {
            var backoff = MIN_BACKOFF_MS
            if (!stopping) waitForDependencies()
            while (!stopping) {
                val allowed = try { mayStart(spec) } catch (_: Exception) { false }
                if (stopping) break
                if (!allowed) {
                    state = State.BACKOFF
                    log.add("! not starting yet: an earlier root process of this module is still running, or its files are not ready (if this stays, check root access or restart the phone)")
                    try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
                    backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                    continue
                }
                val t0 = clockMs()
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
                try { onExit(spec, rc, clockMs() - t0) } catch (_: Exception) {}
                if (clockMs() - t0 > STABLE_MS) backoff = MIN_BACKOFF_MS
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

        /** Before the first start only: waits for the modules this one starts after, then starts anyway. */
        private fun waitForDependencies() {
            val deps = waits[spec.name].orEmpty()
            if (deps.isEmpty() || deps.all { portOpen(it.port) }) return
            log.add("! waiting for ${deps.joinToString { "${it.id} (port ${it.port})" }}")
            val out = StartOrderCore.await(
                deps, waitTimeoutMs, waitPollMs, portOpen, clockMs,
                sleep = { ms -> try { Thread.sleep(ms) } catch (_: InterruptedException) { } },
                cancelled = { stopping },
            )
            if (out.cancelled) return
            log.add(
                if (out.timedOut.isEmpty()) "! ${deps.joinToString { it.id }} ready after ${out.waitedMs / 1000}s, starting"
                else "! ${out.timedOut.joinToString { it.id }} not ready after ${out.waitedMs / 1000}s, starting anyway"
            )
        }

        private fun runOnce(): Int {
            val pb = ProcessBuilder(commandPrefix() + spec.command).directory(spec.workdir ?: defaultWorkdir).redirectErrorStream(true)
            pb.environment().putAll(baseEnv())
            pb.environment().putAll(spec.env)
            val p = pb.start()
            process = p
            // setsid either execs in place or (Android 11/12 toybox) forks; see Setsid.
            pgid = groupOf(pidOf(p))
            // Best effort: without a record the daemon still runs, it just can't be found by one later.
            record = try { records?.add(spec.name, pgid) } catch (_: Exception) { null }
            if (stopping) signalStop()
            state = State.RUNNING
            p.outputStream.close()

            // Buffered: lines reach storage every few seconds, and the rest when the output ends.
            val out = openLog(File(logsDir, "${spec.name}.log"))
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    log.add(line)
                    out.append(line)
                }
            } finally {
                out.close()
            }
            val rc = waitForUninterruptibly(p)
            // Don't leave anything the daemon spawned running into the next attempt.
            killGroup(force = true)
            pgid = 0
            forget()
            return rc
        }

        private fun waitForUninterruptibly(p: Process): Int {
            var interrupted = false
            try {
                while (true) {
                    try {
                        return p.waitFor()
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }

    companion object {
        // Android has no Process.pid(); its Process.toString() is "Process[pid=123, ...]".
        private val PID = Regex("""pid=(\d+)""")

        /** True when something accepts a TCP connection on 127.0.0.1:[port]. */
        fun loopbackOpen(port: Int): Boolean = try {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 300); true }
        } catch (_: java.io.IOException) {
            false
        }

        private fun pidOf(p: Process) = PID.find(p.toString())?.groupValues?.get(1)?.toInt() ?: 0

        private const val MIN_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private const val STABLE_MS = 60_000L
        private const val GRACE_MS = 3_000L
        private const val KILL_WAIT_MS = 500L
        private const val MAX_LOG_BYTES = 512 * 1024L
    }
}
