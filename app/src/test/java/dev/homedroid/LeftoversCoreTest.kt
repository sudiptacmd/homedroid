package dev.homedroid

import dev.homedroid.LeftoversCore.Proc
import dev.homedroid.LeftoversCore.Record
import dev.homedroid.LeftoversCore.Stat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LeftoversCoreTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    private val lib = "/data/app/~~new==/dev.homedroid-new==/lib/arm64"
    private val oldLib = "/data/app/~~old==/dev.homedroid-old==/lib/arm64"
    private val files = "/data/user/0/dev.homedroid/files"
    private val paths = LeftoversCore.AppPaths("dev.homedroid", lib, listOf(files))

    private fun proc(
        pid: Int, ppid: Int = 1, session: Int = pid, pgrp: Int = session, start: Long = 100,
        uid: Int = UID, state: Char = 'S', argv: List<String> = emptyList(), exe: String? = null,
    ) = Proc(pid, uid, Stat(state, ppid, pgrp, session, start), { argv }, { exe })

    private val self = proc(SELF, ppid = 2, session = 0, pgrp = 2, start = 900)

    private fun found(
        vararg procs: Proc,
        records: List<Record> = listOf(Record("adguardhome", 500, 100, BOOT)),
        boot: String = BOOT,
        commands: Map<String, List<String>> = emptyMap(),
    ) = LeftoversCore.leftovers(listOf(self, *procs), SELF, records, boot, paths, { commands })
        .map { (p, name) -> p.pid to name }.toMap()

    @Test fun recordedSessionIncludesMembersInOtherGroups() {
        val got = found(proc(500), proc(501, ppid = 500, session = 500, pgrp = 501), proc(600))
        assertEquals(mapOf(500 to "adguardhome", 501 to "adguardhome"), got)
    }

    @Test fun reusedPidRejectsTheWholeRecord() {
        assertEquals(emptyMap<Int, String>(), found(proc(500, start = 101), proc(501, session = 500, exe = "$lib/libproot.so")))
    }

    @Test fun differentBootIsIgnored() {
        assertEquals(emptyMap<Int, String>(), found(proc(500), boot = "another"))
    }

    @Test fun unknownBootNeedsAMatchingLeaderThatRunsOurProgram() {
        assertEquals(mapOf(500 to "adguardhome"), found(proc(500, exe = "$lib/libproot.so"), boot = ""))
        assertEquals(emptyMap<Int, String>(), found(proc(500), boot = ""))
        assertEquals(emptyMap<Int, String>(), found(proc(501, session = 500, exe = "$lib/libproot.so"), boot = ""))
    }

    @Test fun deadLeaderLeavesMembersThatStartedLaterAndRunOurPrograms() {
        val got = found(
            proc(501, session = 500, start = 110, exe = "$oldLib/libproot-loader.so (deleted)"),
            proc(502, session = 500, start = 110, argv = listOf("$files/llama/llama-server")),
            proc(503, session = 500, start = 110, exe = "/system/bin/sh"),
            proc(504, session = 500, start = 90, exe = "$lib/libcaddy.so"),
            proc(505, session = 500, start = 110, exe = "/data/app/~~x==/dev.homedroid.other-x==/lib/arm64/libcaddy.so"),
        )
        assertEquals(setOf(501, 502), got.keys)
    }

    @Test fun currentProcessItsDescendantsAndOtherUsersAreNeverTargets() {
        val got = found(
            proc(500, ppid = SELF),
            proc(501, ppid = 500, session = 500),
            proc(502, session = 500, pgrp = 2),
            proc(503, session = 500, uid = UID + 1),
            proc(504, session = 500, state = 'Z'),
        )
        assertEquals(emptyMap<Int, String>(), got)
    }

    @Test fun unreadableSelfMeansNothingIsTouched() {
        val got = LeftoversCore.leftovers(listOf(proc(500)), SELF, listOf(Record("a", 500, 100, BOOT)), BOOT, paths, { emptyMap() })
        assertTrue(got.isEmpty())
    }

    @Test fun usersSshCommandsAreNeverTargets() {
        val records = listOf(Record("sshd", 500, 100, BOOT))
        val command = proc(501, ppid = 500, session = 500, exe = "$lib/libproot-loader.so")
        assertEquals(mapOf(500 to "sshd"), found(proc(500), command, records = records))
        assertEquals(emptyMap<Int, String>(), found(command, records = records))
        val sshd = listOf("$lib/libsshd.so", "-listen", ":8022")
        assertEquals(
            mapOf(500 to "sshd"),
            found(proc(500, argv = sshd), command, records = emptyList(), commands = mapOf("sshd" to sshd)),
        )
    }

    private fun prootArgv(dir: String, program: String, vararg options: String) =
        listOf("$dir/libproot.so", "-0", "-r", "$files/alpine", *options, "/usr/bin/env", "-i", "HOME=/root", program)

    @Test fun withoutARecordTheSameCommandFromAnOlderVersionMatches() {
        val wanted = mapOf(
            "adguardhome" to listOf("/system/bin/sh", "-c", "wait", "sh", "/storage/x") + prootArgv(lib, "/opt/AdGuardHome", "-b", "/dev/shm"),
            "sshd" to listOf("$lib/libsshd.so", "-listen", ":8022", "-terminal-listen", "127.0.0.1:8024"),
        )
        val got = found(
            proc(700, argv = prootArgv(oldLib, "/opt/AdGuardHome")),
            proc(701, ppid = 700, session = 700, argv = listOf("/opt/AdGuardHome")),
            proc(710, argv = listOf("$oldLib/libsshd.so", "-listen", ":8022", "-terminal-listen", "127.0.0.1:8023")),
            // Ours, but not a service: a shell opened with `alpine`, and a network tool.
            proc(720, argv = prootArgv(lib, "/bin/sh")),
            // Same command, but not the leader of its session.
            proc(730, session = 999, argv = prootArgv(lib, "/opt/AdGuardHome")),
            records = emptyList(), commands = wanted,
        )
        assertEquals(mapOf(700 to "adguardhome", 701 to "adguardhome", 710 to "sshd"), got)
    }

    @Test fun serviceListIsOnlyBuiltForUnrecordedDaemons() {
        LeftoversCore.leftovers(listOf(self, proc(500), proc(600)), SELF, listOf(Record("a", 500, 100, BOOT)), BOOT, paths, { error("not needed") })
    }

    @Test fun recordsRoundTripAndDamagedOnesAreDropped() {
        val r = Record("web app", 12, 34, BOOT)
        assertEquals(r, LeftoversCore.parseRecord(LeftoversCore.formatRecord(r)))
        assertEquals(r.copy(bootId = ""), LeftoversCore.parseRecord(LeftoversCore.formatRecord(r.copy(bootId = ""))))
        for (bad in listOf("", "1 12 34", "1 12 34 boot nam", "1 x 34 boot a\n", "1 1 34 boot a\n", "2 12 34 boot a\n")) {
            assertNull(bad, LeftoversCore.parseRecord(bad))
        }
        val dir = tmp.newFolder()
        File(dir, "broken").writeText("\u0000\u0000")
        File(dir, "ok").writeText(LeftoversCore.formatRecord(r))
        val logged = ArrayList<String>()
        assertEquals(listOf(r), LeftoversCore.RecordStore(dir, BOOT).read(logged::add))
        assertEquals(1, logged.size)
    }

    @Test fun parsesStartTimeAfterAnAwkwardCommandName() {
        val tail = "S 1 5 5 0 -1 4194560 1 0 0 0 0 0 0 0 20 0 1 0 8765 1000 10"
        assertEquals(Stat('S', 1, 5, 5, 8765), LeftoversCore.parseStat("5 (a) b)) $tail"))
        assertNull(LeftoversCore.parseStat("5 (a) S 1 5 5"))
    }

    private fun fakeProc(pid: Int, start: Long): File {
        val proc = tmp.newFolder()
        File(proc, "$pid").mkdirs()
        File(proc, "$pid/stat").writeText("$pid (x) S 1 $pid $pid 0 -1 0 0 0 0 0 0 0 0 0 20 0 1 0 $start 0 0")
        return proc
    }

    @Test fun clearingAnOldRecordKeepsTheReplacementAndUnreadableProcRecordsNothing() {
        val store = LeftoversCore.RecordStore(tmp.newFolder(), BOOT)
        val old = store.add("caddy", 40, fakeProc(40, 1))!!
        val new = store.add("caddy", 41, fakeProc(41, 2))!!
        store.clear(old)
        assertEquals(listOf(new), store.read())
        store.clear(new)
        assertTrue(store.read().isEmpty())
        assertNull(store.add("caddy", 42, tmp.newFolder()))
        assertTrue(LeftoversCore.readProcs(File(tmp.root, "missing")).isEmpty())
    }

    @Test fun sweepSharesOneGracePeriodThenKills() {
        var procs = listOf(self, proc(500), proc(600))
        var now = 0L
        val sent = ArrayList<Pair<Int, Boolean>>()
        val logged = ArrayList<String>()
        val dir = tmp.newFolder()
        for (r in listOf(Record("a", 500, 100, BOOT), Record("b", 600, 100, BOOT))) File(dir, r.name).writeText(LeftoversCore.formatRecord(r))
        LeftoversCore.sweep(
            { procs }, SELF, LeftoversCore.RecordStore(dir, BOOT), paths, { emptyMap() },
            signal = { pid, force -> sent += pid to force; if (force) procs = procs.filterNot { it.pid == pid } },
            log = logged::add, clockMs = { now }, sleep = { now += it },
        )
        assertEquals(setOf(500 to false, 600 to false), sent.take(2).toSet())
        assertEquals(setOf(500 to true, 600 to true), sent.drop(2).toSet())
        assertEquals(3_000L, now)
        assertTrue(logged.any { it.startsWith("Stopping leftover a ") })
        assertTrue(dir.list()!!.isEmpty())
    }

    // ---- real processes (Linux) ------------------------------------------------------------------

    /** Runs [script] in a shell that exits at once, so what it starts in the background is reparented. */
    private fun orphan(script: String): Int {
        val p = ProcessBuilder("sh", "-c", script).start()
        val pid = p.inputStream.bufferedReader().readLine().trim().toInt()
        p.waitFor()
        return pid
    }

    private fun alive(pid: Int) = LeftoversCore.readStat(pid)?.state.let { it != null && it != 'Z' && it != 'X' }

    private fun until(condition: () -> Boolean): Boolean {
        repeat(200) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return false
    }

    private fun sweepReal(store: LeftoversCore.RecordStore) = LeftoversCore.sweep(
        { LeftoversCore.readProcs() }, ProcessHandle.current().pid().toInt(), store,
        LeftoversCore.AppPaths("dev.homedroid", "/nowhere", listOf("/usr", "/bin")), { emptyMap() },
        signal = { pid, force -> ProcessHandle.of(pid.toLong()).ifPresent { if (force) it.destroyForcibly() else it.destroy() } },
        log = {},
    )

    @Test fun stopsARealOrphanedSessionAndLeavesOthersAlone() {
        assumeTrue(File("/proc/self/stat").canRead() && File("/usr/bin/setsid").canExecute())
        val store = LeftoversCore.RecordStore(tmp.newFolder())
        val started = ArrayList<Int>()
        try {
            val leader = orphan("setsid sleep 60 >/dev/null 2>&1 & echo \$!").also(started::add)
            val other = orphan("setsid sleep 60 >/dev/null 2>&1 & echo \$!").also(started::add)
            // A leader that exits, leaving a child behind in its session.
            val pidFile = tmp.newFile()
            val gate = tmp.newFile()
            val deadLeader = orphan("setsid sh -c 'sleep 60 & echo \$! > $pidFile; while [ -e $gate ]; do sleep 0.05; done' >/dev/null 2>&1 & echo \$!")
                .also(started::add)
            assertTrue(until { pidFile.readText().endsWith("\n") })
            val member = pidFile.readText().trim().toInt().also(started::add)
            assertTrue(until { LeftoversCore.readStat(leader)?.session == leader })
            assertNotNull(store.add("alone", leader))
            assertNotNull(store.add("parent-gone", deadLeader))
            gate.delete()
            assertTrue(until { !alive(deadLeader) })
            assertTrue(until { LeftoversCore.readStat(other)?.session == other })

            sweepReal(store)

            assertTrue("recorded leader stopped", until { !alive(leader) })
            assertTrue("member of a dead leader stopped", until { !alive(member) })
            assertTrue("unrelated process left alone", alive(other))
        } finally {
            started.forEach { pid -> ProcessHandle.of(pid.toLong()).ifPresent { it.destroyForcibly() } }
        }
    }

    @Test fun supervisorRecordsARunningDaemonAndForgetsItOnStop() {
        assumeTrue(File("/proc/self/stat").canRead() && File("/usr/bin/setsid").canExecute())
        val store = LeftoversCore.RecordStore(tmp.newFolder())
        val sv = Supervisor(
            logsDir = tmp.newFolder(), defaultWorkdir = tmp.root, baseEnv = { emptyMap() },
            specs = listOf(Spec("sleeper", listOf("sleep", "60"))), commandPrefix = { listOf("/usr/bin/setsid") },
            groupOf = { Setsid.groupOf(it) },
            signalGroup = { _, _ -> false }, clockMs = { System.nanoTime() / 1_000_000 }, persistLogs = { false },
            openLog = { BufferedLogFile(it, 1024, persist = { false }) }, records = store,
        )
        try {
            sv.start()
            assertTrue(until { store.read().any { it.name == "sleeper" && alive(it.pgid) } })
        } finally {
            sv.stop()
        }
        assertTrue(until { store.read().isEmpty() })
    }

    private companion object {
        const val SELF = 100
        const val UID = 10123
        const val BOOT = "boot-1"
    }

    @Test fun customContainersAreRecognisedWithAndWithoutEnv() {
        val paths = LeftoversCore.AppPaths("dev.homedroid", lib, listOf(files))
        fun proot(rootfs: String, vararg guest: String) = listOf("$lib/libproot.so", "-0", "--link2symlink", "--kill-on-exit",
            "-r", rootfs, "-w", "/", "--sysvipc", "-b", "/dev", "-b", "$files/appdata/custom-x/data:/data", *guest)
        val rootfs = "$files/images/custom-x-server"
        for (guest in listOf(arrayOf("/whoami", "-b", "8088"), arrayOf("/usr/bin/env", "-i", "A=1", "/app"), arrayOf("/bin/env", "-i", "/app"))) {
            assertEquals(listOf("@lib/libproot.so", rootfs) + guest, LeftoversCore.signature(proot(rootfs, *guest), paths))
        }
        assertNull(LeftoversCore.signature(proot(rootfs), paths))
    }
}
