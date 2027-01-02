package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object SupervisorTestHelper {
    @JvmStatic
    fun main(args: Array<String>) {
        val mode = args.getOrElse(0) { "normal" }
        val tag = args.getOrElse(1) { "" }
        if (mode == "exit3") {
            println("READY pid=${ProcessHandle.current().pid()} tag=$tag")
            System.out.flush()
            Thread.sleep(150)
            System.exit(3)
        }
        if (mode == "stubborn") {
            Runtime.getRuntime().addShutdownHook(Thread {
                try {
                    Thread.sleep(60_000)
                } catch (_: InterruptedException) {
                }
            })
        } else if (mode == "slow") {
            Runtime.getRuntime().addShutdownHook(Thread {
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                }
            })
        } else if (mode == "close-stdout-on-term") {
            Runtime.getRuntime().addShutdownHook(Thread {
                System.out.close()
                System.err.close()
                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {
                }
            })
        } else if (mode == "tunnel-rotate") {
            if (tag.isEmpty() || File(tag).createNewFile()) {
                println("INF Registered tunnel connection connIndex=0 protocol=quic")
                for (i in 1..250) println("INF unrelated seq=$i")
            }
            // Emit READY after the 250 unrelated lines so it remains inside LogRing.tail(20).
            println("READY pid=${ProcessHandle.current().pid()} tag=$tag")
            System.out.flush()
        } else if (mode == "tunnel-crash") {
            println("READY pid=${ProcessHandle.current().pid()} tag=$tag")
            if (tag.isEmpty() || File(tag).createNewFile()) {
                println("INF Registered tunnel connection connIndex=0 protocol=http2")
                System.out.flush()
                Thread.sleep(150)
                System.exit(1)
            }
            System.out.flush()
        }
        println("READY pid=${ProcessHandle.current().pid()} tag=$tag")
        System.out.flush()
        while (true) {
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                if (mode != "stubborn") break
            }
        }
    }
}

class SupervisorTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    private val created = mutableListOf<Supervisor>()

    @After
    fun tearDown() {
        for (sv in created.asReversed()) sv.stop()
        created.clear()
    }

    private fun helperSpec(name: String, mode: String = "normal", tag: String = mode): Spec {
        val javaBin = File(System.getProperty("java.home"), "bin/java").path
        val cp = System.getProperty("java.class.path")
        return Spec(
            name = name,
            command = listOf(javaBin, "-cp", cp, "dev.homedroid.SupervisorTestHelper", mode, tag),
        )
    }

    private fun newSupervisor(
        specs: List<Spec>,
        graceMs: Long = 2_000L,
        killWaitMs: Long = 1_500L,
        signals: MutableList<Pair<Int, Boolean>> = Collections.synchronizedList(mutableListOf()),
        logs: File = tmp.newFolder("logs-${created.size}"),
        persistLogs: Boolean = true,
        rootSignal: (Spec, Boolean) -> Boolean = { _, _ -> false },
        onExit: (Spec, Int, Long) -> Unit = { _, _, _ -> },
        beforeStart: (List<Spec>, List<Spec>) -> Unit = { _, _ -> },
        startWaits: Map<String, List<StartOrderCore.Wait>> = emptyMap(),
        portOpen: (Int) -> Boolean = { false },
        waitTimeoutMs: Long = 60_000L,
    ): Supervisor {
        val workdir = tmp.newFolder("work-${created.size}")
        return Supervisor(
            logsDir = logs,
            defaultWorkdir = workdir,
            baseEnv = { emptyMap() },
            specs = specs,
            commandPrefix = { emptyList() },
            groupOf = { it },
            signalGroup = { pgid, force ->
                signals += pgid to force
                // Return false so Process.destroy() / destroyForcibly() also executes in JVM tests.
                false
            },
            clockMs = { System.nanoTime() / 1_000_000L },
            graceMs = graceMs,
            killWaitMs = killWaitMs,
            persistLogs = { persistLogs },
            // A long interval: only close() can have written what reaches the file during a test.
            openLog = { BufferedLogFile(it, 1 shl 20, persist = { persistLogs }, intervalMs = 600_000L) },
            rootSignal = rootSignal,
            onExit = onExit,
            beforeStart = beforeStart,
            startWaits = startWaits,
            portOpen = portOpen,
            waitTimeoutMs = waitTimeoutMs,
            waitPollMs = 20L,
        ).also { created += it }
    }

    @Test fun stoppingWritesTheBufferedTailOfTheLog() {
        val logs = tmp.newFolder("tail-logs")
        val sv = newSupervisor(listOf(helperSpec("alpha", tag = "tail")), logs = logs).also { it.start() }
        val pid = awaitReadyPid(daemon(sv, "alpha"))
        val file = File(logs, "alpha.log")
        assertFalse("lines are buffered, not written one by one", file.exists())
        sv.stop()
        awaitDead(pid)
        // The daemon's thread closes its log as the output ends; give it a moment past the exit.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!(file.isFile && file.readText().contains("tag=tail")) && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(file.readText().contains("READY pid=$pid tag=tail"))
        // The next start shows it again.
        val again = newSupervisor(listOf(helperSpec("alpha", tag = "next")), logs = logs)
        assertTrue(daemon(again, "alpha").log.tail(10).any { it.contains("tag=tail") })
    }

    @Test fun memoryOnlyLogsNeverTouchTheLogFile() {
        val logs = tmp.newFolder("memory-logs")
        File(logs, "alpha.log").writeText("from an earlier run\n")
        val sv = newSupervisor(listOf(helperSpec("alpha", tag = "mem")), logs = logs, persistLogs = false).also { it.start() }
        val d = daemon(sv, "alpha")
        val pid = awaitReadyPid(d)
        assertFalse("no seeding from disk", d.log.tail(10).any { it.contains("earlier run") })
        sv.stop()
        awaitDead(pid)
        assertEquals("from an earlier run\n", File(logs, "alpha.log").readText())
        assertTrue(d.log.tail(10).any { it.contains("tag=mem") })
    }

    @Test fun rootDaemonsAreSignalledThroughTheRootHookAndOthersAreNot() {
        val asked = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val signals = Collections.synchronizedList(mutableListOf<Pair<Int, Boolean>>())
        val chroot = helperSpec("chroot-one").let { it.copy(command = it.command + "/files/run/chroot/launcher.sh") }
        val plain = helperSpec("plain-one")
        val sv = newSupervisor(
            listOf(chroot, plain), signals = signals,
            rootSignal = { spec, force -> asked += spec.name to force; RootChrootCore.isChroot(spec.command) },
        ).also { it.start() }
        val pidC = awaitReadyPid(daemon(sv, "chroot-one"))
        val pidP = awaitReadyPid(daemon(sv, "plain-one"))
        sv.stop()
        awaitDead(pidC)
        awaitDead(pidP)
        assertTrue(asked.contains("chroot-one" to false))
        // The hook is asked about every daemon; it answers false for proot ones, which are signalled as before.
        assertTrue(asked.contains("plain-one" to false))
        assertTrue("the su client's group is still signalled", signals.any { it.first == pidC.toInt() })
        assertTrue(signals.any { it.first == pidP.toInt() })
    }

    @Test fun exitHookHearsOfDaemonsThatStopOnTheirOwnOnly() {
        val exits = Collections.synchronizedList(mutableListOf<Triple<String, Int, Long>>())
        val sv = newSupervisor(
            listOf(helperSpec("quitter", mode = "exit3")),
            onExit = { spec, code, ranMs -> exits += Triple(spec.name, code, ranMs) },
        ).also { it.start() }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (exits.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals("quitter", exits.first().first)
        assertEquals(3, exits.first().second)
        assertTrue(exits.first().third in 0..5_000)
        sv.stop()
        val before = exits.size
        val sv2 = newSupervisor(listOf(helperSpec("steady")), onExit = { spec, code, ranMs -> exits += Triple(spec.name, code, ranMs) }).also { it.start() }
        awaitReadyPid(daemon(sv2, "steady"))
        sv2.stop()
        Thread.sleep(200)
        assertTrue("a stop we asked for isn't reported", exits.drop(before).none { it.first == "steady" })
    }

    @Test fun filesAreHandedBackAfterTheOldDaemonEndsAndBeforeTheNewOneStarts() {
        val proot = helperSpec("moved", tag = "proot")
        val chroot = proot.copy(command = proot.command + "/files/run/chroot/launcher.sh")
        val other = helperSpec("other")
        var pid = 0L
        val seen = Collections.synchronizedList(mutableListOf<String>())
        lateinit var sv: Supervisor
        sv = newSupervisor(listOf(chroot, other), beforeStart = { stopped, starting ->
            val alive = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
            seen += "${RootChrootCore.handback(stopped, starting)} alive=$alive listed=${sv.daemons.first { it.spec.name == "moved" }.spec == chroot}"
            throw IllegalStateException("a failed handback must not keep modules down")
        }).also { it.start() }
        pid = awaitReadyPid(daemon(sv, "moved"))
        val otherPid = awaitReadyPid(daemon(sv, "other"))
        sv.reconcile(listOf(proot, other))
        assertEquals(listOf("[moved] alive=false listed=true"), seen.toList())
        awaitReadyPid(daemon(sv, "moved"), excludePid = pid)
        assertEquals("an unchanged daemon keeps running", otherPid, awaitReadyPid(daemon(sv, "other")))
        sv.reconcile(listOf(proot, other))
        assertEquals("nothing to hand back when nothing changes", 1, seen.size)
    }

    private fun daemon(sv: Supervisor, name: String): Supervisor.Daemon =
        sv.daemons.firstOrNull { it.spec.name == name } ?: fail("Missing daemon $name").let { throw AssertionError() }

    private fun awaitReadyPid(
        d: Supervisor.Daemon,
        excludePid: Long? = null,
        expectedTag: String? = null,
        timeoutMs: Long = 10_000L,
    ): Long {
        val pat = Regex("""READY pid=(\d+) tag=(.*)""")
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            // Daemon seeds LogRing from prior log files on restart, so inspect newest lines first.
            for (line in d.log.tail(20).asReversed()) {
                val m = pat.find(line) ?: continue
                val pid = m.groupValues[1].toLong()
                val tag = m.groupValues[2]
                if ((excludePid == null || pid != excludePid) && (expectedTag == null || tag == expectedTag)) {
                    return pid
                }
            }
            Thread.sleep(20)
        }
        fail("Timed out waiting for READY in ${d.spec.name}; log=${d.log.tail(20)}")
        return -1L
    }

    private fun isAlive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    private fun awaitDead(pid: Long, timeoutMs: Long = 5_000L) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (!isAlive(pid)) return
            Thread.sleep(20)
        }
        assertFalse("Process $pid should have exited", isAlive(pid))
    }

    private fun ready(d: Supervisor.Daemon) = d.log.tail(50).any { it.startsWith("READY") }

    @Test fun daemonWaitsForItsDependencyPortThenStarts() {
        val open = java.util.concurrent.atomic.AtomicBoolean(false)
        val sv = newSupervisor(
            listOf(helperSpec("mosquitto"), helperSpec("homeassistant")),
            startWaits = mapOf("homeassistant" to listOf(StartOrderCore.Wait("mosquitto", 18830))),
            portOpen = { it == 18830 && open.get() },
        ).also { it.start() }
        awaitReadyPid(daemon(sv, "mosquitto"))
        Thread.sleep(300)
        assertFalse("starts only once the dependency listens", ready(daemon(sv, "homeassistant")))
        assertTrue(daemon(sv, "homeassistant").log.tail(10).any { "waiting for mosquitto (port 18830)" in it })
        open.set(true)
        awaitReadyPid(daemon(sv, "homeassistant"))
        assertTrue(daemon(sv, "homeassistant").log.tail(20).any { "mosquitto ready after" in it })
    }

    @Test fun daemonStartsAnywayWhenTheDependencyNeverListens() {
        val sv = newSupervisor(
            listOf(helperSpec("homeassistant")),
            startWaits = mapOf("homeassistant" to listOf(StartOrderCore.Wait("mosquitto", 18830))),
            waitTimeoutMs = 300L,
        ).also { it.start() }
        awaitReadyPid(daemon(sv, "homeassistant"))
        assertTrue(daemon(sv, "homeassistant").log.tail(20).any { "mosquitto not ready after" in it && "starting anyway" in it })
    }

    @Test fun stoppingWhileWaitingEndsTheDaemonWithoutStartingIt() {
        val sv = newSupervisor(
            listOf(helperSpec("homeassistant")),
            startWaits = mapOf("homeassistant" to listOf(StartOrderCore.Wait("mosquitto", 18830))),
        ).also { it.start() }
        val d = daemon(sv, "homeassistant")
        Thread.sleep(150)
        val t0 = System.nanoTime()
        sv.stop()
        assertTrue("stop doesn't sit out the 60 s wait", (System.nanoTime() - t0) < 5_000_000_000L)
        assertFalse(ready(d))
        assertEquals(Supervisor.State.STOPPED, d.state)
    }

    @Test fun reconcileChangingWaitsOrRestartingADependencyLeavesDependentsRunning() {
        val dep1 = helperSpec("mosquitto", tag = "v1")
        val user = helperSpec("homeassistant")
        val sv = newSupervisor(
            listOf(dep1, user),
            startWaits = mapOf("homeassistant" to listOf(StartOrderCore.Wait("mosquitto", 18830))),
            portOpen = { true },
        ).also { it.start() }
        val userDaemon = daemon(sv, "homeassistant")
        val userPid = awaitReadyPid(userDaemon)
        val depPid = awaitReadyPid(daemon(sv, "mosquitto"))

        // New or removed dependencies change nothing that runs.
        val none = sv.reconcile(listOf(dep1, user), startWaits = emptyMap())
        assertTrue(none.isEmpty)
        assertSame(userDaemon, daemon(sv, "homeassistant"))

        // The dependency itself restarts; the dependent keeps its process.
        val plan = sv.reconcile(listOf(helperSpec("mosquitto", tag = "v2"), user), startWaits = mapOf("homeassistant" to listOf(StartOrderCore.Wait("mosquitto", 18830))))
        assertEquals(listOf("mosquitto"), plan.toStop)
        assertEquals(listOf("homeassistant"), plan.unchanged)
        awaitReadyPid(daemon(sv, "mosquitto"), excludePid = depPid, expectedTag = "v2")
        assertSame(userDaemon, daemon(sv, "homeassistant"))
        assertTrue(isAlive(userPid))
    }

    @Test fun reconcileKeepsUnchangedSpecRunning() {
        val specA = helperSpec("alpha", tag = "v1")
        val specB = helperSpec("beta", tag = "v1")
        val sv = newSupervisor(listOf(specA)).also { it.start() }

        val origDaemonA = daemon(sv, "alpha")
        val pidA = awaitReadyPid(origDaemonA)

        val plan = sv.reconcile(listOf(specA, specB))
        assertEquals(emptyList<String>(), plan.toStop)
        assertEquals(listOf(specB), plan.toStart)
        assertEquals(listOf("alpha"), plan.unchanged)

        val pidB = awaitReadyPid(daemon(sv, "beta"))
        assertSame(origDaemonA, daemon(sv, "alpha"))
        assertTrue(isAlive(pidA))
        assertTrue(isAlive(pidB))
    }

    @Test fun reconcileRestartsChangedSpec() {
        val specA1 = helperSpec("alpha", tag = "v1")
        val specA2 = helperSpec("alpha", tag = "v2")
        val specB = helperSpec("beta", tag = "v1")
        val sv = newSupervisor(listOf(specA1, specB)).also { it.start() }

        val origDaemonA = daemon(sv, "alpha")
        val pidA1 = awaitReadyPid(origDaemonA, expectedTag = "v1")
        val origB = daemon(sv, "beta")
        val pidB = awaitReadyPid(origB, expectedTag = "v1")

        val plan = sv.reconcile(listOf(specA2, specB))
        assertEquals(listOf("alpha"), plan.toStop)
        assertEquals(listOf(specA2), plan.toStart)
        assertEquals(listOf("beta"), plan.unchanged)

        awaitDead(pidA1)
        val newDaemonA = daemon(sv, "alpha")
        assertNotSame(origDaemonA, newDaemonA)
        val pidA2 = awaitReadyPid(newDaemonA, excludePid = pidA1, expectedTag = "v2")
        assertNotEquals(pidA1, pidA2)
        assertSame(origB, daemon(sv, "beta"))
        assertTrue(isAlive(pidB))
    }

    @Test fun reconcileStopsRemovedSpec() {
        val specA = helperSpec("alpha")
        val specB = helperSpec("beta")
        val sv = newSupervisor(listOf(specA, specB)).also { it.start() }

        val origA = daemon(sv, "alpha")
        val pidA = awaitReadyPid(origA)
        val pidB = awaitReadyPid(daemon(sv, "beta"))

        val plan = sv.reconcile(listOf(specA))
        assertEquals(listOf("beta"), plan.toStop)
        assertEquals(emptyList<Spec>(), plan.toStart)
        assertEquals(listOf("alpha"), plan.unchanged)

        assertEquals(listOf("alpha"), sv.daemons.map { it.spec.name })
        awaitDead(pidB)
        assertSame(origA, daemon(sv, "alpha"))
        assertTrue(isAlive(pidA))
    }

    @Test fun reconcileForceRestartsOnlyListedIds() {
        val specA = helperSpec("alpha")
        val specB = helperSpec("beta")
        val sv = newSupervisor(listOf(specA, specB)).also { it.start() }

        val origDaemonA = daemon(sv, "alpha")
        val pidA1 = awaitReadyPid(origDaemonA)
        val origB = daemon(sv, "beta")
        val pidB = awaitReadyPid(origB)

        val plan = sv.reconcile(listOf(specA, specB), forceRestart = setOf("alpha", "absent"))
        assertEquals(listOf("alpha"), plan.toStop)
        assertEquals(listOf(specA), plan.toStart)
        assertEquals(listOf("beta"), plan.unchanged)

        awaitDead(pidA1)
        val newDaemonA = daemon(sv, "alpha")
        assertNotSame(origDaemonA, newDaemonA)
        val pidA2 = awaitReadyPid(newDaemonA, excludePid = pidA1)
        assertNotEquals(pidA1, pidA2)
        assertSame(origB, daemon(sv, "beta"))
        assertTrue(isAlive(pidB))
    }

    @Test fun reconcileForceKillsDaemonWhenHaltTimesOut() {
        val signals = Collections.synchronizedList(mutableListOf<Pair<Int, Boolean>>())
        val stubborn = helperSpec("stubborn", mode = "stubborn", tag = "hang")
        val sv = newSupervisor(
            specs = listOf(stubborn),
            graceMs = 250L,
            killWaitMs = 2_000L,
            signals = signals,
        ).also { it.start() }

        val pid = awaitReadyPid(daemon(sv, "stubborn"))
        val t0 = System.nanoTime()
        val plan = sv.reconcile(emptyList())
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals(listOf("stubborn"), plan.toStop)
        assertTrue(sv.daemons.isEmpty())
        awaitDead(pid)

        assertTrue("Expected halt to wait out grace period before force kill (elapsed=${elapsedMs}ms)", elapsedMs >= 200L)
        assertTrue("Expected graceful signal (force=false), got $signals", signals.any { !it.second })
        assertTrue("Expected force-kill signal (force=true) after grace timeout, got $signals", signals.any { it.second })
    }

    @Test fun reconcileAlwaysSweepsProcessGroupAfterLeaderExits() {
        val signals = Collections.synchronizedList(mutableListOf<Pair<Int, Boolean>>())
        val normal = helperSpec("normal", mode = "normal")
        val sv = newSupervisor(
            specs = listOf(normal),
            graceMs = 2_000L,
            killWaitMs = 1_500L,
            signals = signals,
        ).also { it.start() }

        val pid = awaitReadyPid(daemon(sv, "normal"))
        val plan = sv.reconcile(emptyList())
        assertEquals(listOf("normal"), plan.toStop)
        assertTrue(sv.daemons.isEmpty())
        awaitDead(pid)

        assertTrue("Expected graceful signal (force=false), got $signals", signals.any { !it.second })
        assertTrue("Expected process-group force-kill sweep (force=true) even after leader exited, got $signals", signals.any { it.second })
    }

    @Test fun removeKeepsDaemonInDaemonsUntilProcessExits() {
        val slow = helperSpec("slow", mode = "slow")
        val sv = newSupervisor(listOf(slow), graceMs = 2_000L, killWaitMs = 1_500L).also { it.start() }
        val pid = awaitReadyPid(daemon(sv, "slow"))

        val done = CountDownLatch(1)
        val t = Thread {
            sv.remove(listOf("slow"))
            done.countDown()
        }.apply { isDaemon = true; start() }

        // While the slow shutdown hook (~250ms) is still running, the daemon stays listed in sv.daemons.
        Thread.sleep(60)
        val listed = sv.daemons.any { it.spec.name == "slow" }
        if (isAlive(pid)) {
            assertTrue("Expected daemon to remain in sv.daemons while still alive", listed)
        }

        assertTrue("remove timed out", done.await(5, TimeUnit.SECONDS))
        t.join(1_000)
        assertTrue(sv.daemons.isEmpty())
        assertFalse("Process $pid should already have exited when remove() returned", isAlive(pid))
    }

    @Test fun removeWaitsForGracefulExitEvenWhenStdoutClosesEarly() {
        val earlyEof = helperSpec("early-eof", mode = "close-stdout-on-term")
        val sv = newSupervisor(listOf(earlyEof), graceMs = 2_000L, killWaitMs = 1_500L).also { it.start() }
        val origDaemon = daemon(sv, "early-eof")
        val pid = awaitReadyPid(origDaemon)

        val done = CountDownLatch(1)
        val elapsedMs = AtomicLong(-1L)
        val t = Thread {
            val t0 = System.nanoTime()
            sv.remove(listOf("early-eof"))
            elapsedMs.set((System.nanoTime() - t0) / 1_000_000L)
            done.countDown()
        }.apply { isDaemon = true; start() }

        Thread.sleep(80)
        val listed = sv.daemons.any { it.spec.name == "early-eof" }
        if (isAlive(pid)) {
            assertTrue("Expected daemon to remain in sv.daemons while still alive", listed)
        }

        assertTrue("remove timed out", done.await(5, TimeUnit.SECONDS))
        t.join(1_000)
        assertTrue(sv.daemons.isEmpty())
        assertFalse("Process $pid should have exited before remove() returned", isAlive(pid))
        assertTrue(
            "Expected graceful shutdown delay to complete after early stdout EOF (elapsed=${elapsedMs.get()}ms)",
            elapsedMs.get() >= 200L,
        )
        assertFalse(
            "Expected no spurious InterruptedException log entry, got ${origDaemon.log.tail(20)}",
            origDaemon.log.tail(20).any { it == "! null" },
        )
    }

    @Test fun cloudflaredTrackerRetainsStateAcrossRotationAndResetsOnLifecycleBoundaries() {
        val logs = tmp.newFolder("tunnel-logs")
        File(logs, "cloudflared.log").writeText("INF Registered tunnel connection connIndex=0 protocol=http2\n")
        val rotateMarker = File(tmp.newFolder("tunnel-rotate-marker"), "first-run")
        val sv = newSupervisor(
            listOf(
                helperSpec("cloudflared", mode = "tunnel-rotate", tag = rotateMarker.path),
                helperSpec("other"),
            ),
            logs = logs,
        )
        val tunnel = daemon(sv, "cloudflared")
        val other = daemon(sv, "other")
        val connecting = TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING)

        assertNull(other.tunnelHealth)
        // Disk-seeded lines stay in log ring but must not taint the fresh daemon's tracker.
        assertTrue(tunnel.log.tail(10).any { it.contains("protocol=http2") })
        assertEquals(connecting, tunnel.tunnelHealth!!.snapshot())

        sv.start()
        val pid1 = awaitReadyPid(tunnel)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!tunnel.log.tail(5).any { it.contains("unrelated seq=250") } && System.nanoTime() < deadline) {
            Thread.sleep(20)
        }
        assertTrue("expected 250 unrelated lines in log", tunnel.log.tail(5).any { it.contains("unrelated seq=250") })
        assertEquals(
            TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTED, issue = null, protocol = "quic"),
            tunnel.tunnelHealth!!.snapshot(),
        )
        assertEquals(connecting, TunnelHealthCore.inspect(tunnel.log.tail(TunnelHealthCore.LOG_TAIL_LINES)))

        tunnel.restart()
        awaitReadyPid(tunnel, excludePid = pid1)
        assertEquals(connecting, tunnel.tunnelHealth!!.snapshot())
        sv.stop()
        assertEquals(connecting, tunnel.tunnelHealth!!.snapshot())

        val crashMarker = File(tmp.newFolder("tunnel-crash-marker"), "first-run")
        val svCrash = newSupervisor(
            listOf(helperSpec("cloudflared", mode = "tunnel-crash", tag = crashMarker.path)),
        ).also { it.start() }
        val crashing = daemon(svCrash, "cloudflared")
        val crashDeadline = System.nanoTime() + 10_000_000_000L
        while (crashing.state != Supervisor.State.BACKOFF && System.nanoTime() < crashDeadline) {
            Thread.sleep(20)
        }
        assertEquals(Supervisor.State.BACKOFF, crashing.state)
        assertEquals(connecting, crashing.tunnelHealth!!.snapshot())
        svCrash.stop()
        assertEquals(Supervisor.State.STOPPED, crashing.state)
        assertEquals(connecting, crashing.tunnelHealth!!.snapshot())
    }
}
