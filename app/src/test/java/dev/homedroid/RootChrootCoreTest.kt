package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RootChrootCoreTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    private val launcher = "/data/user/0/dev.homedroid/files/run/chroot/launcher.sh"

    @Test fun onlyTheAlpineRootfsWithoutSysvipcIsEligible() {
        assertTrue(RootChrootCore.eligible(alpineRootfs = true, sysvipc = false, name = "jellyfin"))
        assertFalse("a pulled OCI image stays on proot", RootChrootCore.eligible(false, false, "immich-server"))
        assertFalse("the kernel has no SysV IPC", RootChrootCore.eligible(true, true, "postgres"))
        assertFalse("names become pid file names", RootChrootCore.eligible(true, false, "../evil"))
        assertFalse(RootChrootCore.eligible(true, false, ""))
        assertTrue(RootChrootCore.eligible(true, false, "app-svc.1_x"))
    }

    @Test fun recognisesChrootCommandsAnywhereInTheArgv() {
        val cmd = RootChrootCore.launchCommand("/debug_ramdisk/su", launcher, "x", "/r", "/root", emptyList(), emptyList(), listOf("true"))
        assertTrue(RootChrootCore.isChroot(cmd))
        // Services puts a storage wait wrapper in front of the command.
        assertTrue(RootChrootCore.isChroot(listOf("/system/bin/sh", "-c", "wait", "sh", "/storage/x") + cmd))
        assertFalse(RootChrootCore.isChroot(listOf("/lib/libproot.so", "-0", "-r", "/r", "/usr/bin/env", "-i")))
        assertFalse(RootChrootCore.isChroot(emptyList()))
    }

    @Test fun bindsFollowWhatProotGetsAndDropDuplicateGuests() {
        val binds = RootChrootCore.binds(
            systemDirs = listOf("/dev", "/proc", "/sys"),
            androidDirs = listOf("/system", "/apex"),
            linkerConfig = "/linkerconfig/ld.config.txt",
            libDir = "/data/app/~~x==/dev.homedroid-y==/lib/arm64",
            volumeRoots = listOf("/storage/emulated/0", "/proc"),
            specBinds = listOf("/data/appdata/jf" to "/config", "/hostproc" to "/proc"),
        )
        assertEquals(listOf("/dev", "/proc", "/sys", "/system", "/apex", "/linkerconfig/ld.config.txt"), binds.take(6).map { it.guest })
        assertEquals("the first bind of a guest path wins: the module can't shadow /proc", "/proc", binds.first { it.guest == "/proc" }.host)
        assertTrue(binds.first { it.guest == "/dev" }.required)
        assertFalse("Android's own folders are optional", binds.first { it.guest == "/system" }.required)
        val mine = binds.first { it.guest == "/config" }
        assertTrue(mine.required)
        assertEquals("/data/appdata/jf", mine.host)
        assertEquals(1, binds.count { it.guest == "/proc" })
        assertTrue(binds.any { it.guest.startsWith("/data/app/~~x==") })
    }

    @Test fun aliasesListTheCanonicalRootfsPathOnceFirst() {
        assertEquals(listOf("/data/data/p/files/alpine", "/data/user/0/p/files/alpine"), RootChrootCore.aliases("/data/user/0/p/files/alpine", "/data/data/p/files/alpine"))
        assertEquals(listOf("/a/alpine"), RootChrootCore.aliases("/a/alpine", "/a/alpine"))
    }

    @Test fun theLaunchCommandIsDeterministicAndKeepsEveryValueQuoted() {
        fun build() = RootChrootCore.launchCommand(
            "/debug_ramdisk/su", launcher, "app-svc", "/data/user/0/dev.homedroid/files/alpine", "/root",
            listOf("/data/data/dev.homedroid/files/alpine"),
            listOf(RootChrootCore.Bind("/dev", "/dev", true), RootChrootCore.Bind("/data/app/~~a==/lib/arm64", "/data/app/~~a==/lib/arm64", false)),
            listOf("HOME=/root", "MSG=it's here", "/usr/bin/app", "--flag", "two words"),
        )
        assertEquals("a Spec is compared by value", build(), build())
        val cmd = build()
        assertEquals(listOf("/system/bin/sh", "-c", RootChrootCore.WRAP, "/debug_ramdisk/su"), cmd.take(4))
        assertEquals("exec \"\$0\" -c \"\$1 \$\$ \$2\"", RootChrootCore.WRAP)
        val prefix = cmd[4]
        val suffix = cmd[5]
        assertEquals("exec unshare -m /system/bin/sh '$launcher' 'app-svc'", prefix)
        assertEquals(
            "'/data/user/0/dev.homedroid/files/alpine' '/root' -a '/data/data/dev.homedroid/files/alpine' " +
                "-b '/dev' '/dev' -o '/data/app/~~a==/lib/arm64' '/data/app/~~a==/lib/arm64' " +
                "-- 'HOME=/root' 'MSG=it'\\''s here' '/usr/bin/app' '--flag' 'two words'",
            suffix,
        )
    }

    @Test fun stopAndSweepCommandsQuoteAndRejectBadNames() {
        assertEquals("/system/bin/sh '$launcher' --stop TERM 'a' 'b-c'", RootChrootCore.stopCommand(launcher, "TERM", listOf("a", "b-c", "x; reboot", "")))
        assertEquals("/system/bin/sh '$launcher' --sweep KILL 'keep'", RootChrootCore.sweepCommand(launcher, "KILL", listOf("keep", "\$(id)")))
        val all = RootChrootCore.stopAllCommand(launcher, emptyList()).lines()
        assertTrue(all[0].contains("--sweep TERM"))
        assertEquals("sleep 3", all[1])
        assertTrue(all[2].contains("--sweep KILL"))
        val some = RootChrootCore.stopAllCommand(launcher, listOf("a")).lines()
        assertTrue(some[0].contains("--stop TERM 'a'") && some[2].contains("--stop KILL 'a'"))
    }

    @Test fun filesComeBackOnlyForDaemonsThatLeaveTheChroot() {
        val root = { name: String -> Spec(name, listOf("/system/bin/sh", launcher, name)) }
        val proot = { name: String -> Spec(name, listOf("/lib/libproot.so", name)) }
        val stopped = listOf(root("valkey"), root("stays"), root("removed"), proot("plain"))
        assertEquals(listOf("valkey"), RootChrootCore.handback(stopped, listOf(proot("valkey"), root("stays"), proot("plain"), proot("new"))))
        assertEquals(emptyList<String>(), RootChrootCore.handback(emptyList(), listOf(proot("valkey"))))
    }

    @Test fun chownOnlyTouchesWhatIsNotTheAppsAndStaysOnOneFilesystem() {
        val cmd = RootChrootCore.chownCommand(10293, listOf("/f/alpine", "/f/appdata"))
        assertTrue(cmd.contains("find '/f/alpine' '/f/appdata' -xdev ! -user 10293 -exec sh -c"))
        assertTrue(cmd.contains("chown -h 10293:10293"))
        assertTrue(cmd.contains("chcon -h"))
        assertTrue(cmd.contains("ls -Zd '/f/alpine'"))
        assertEquals("true", RootChrootCore.chownCommand(1, emptyList()))
    }

    @Test fun parsesTheProbeOutput() {
        val good = RootChrootCore.parseProbe("ok tools\nok rootfs\nok private\nok bind\nok chroot\nok links\n")
        assertTrue(good.ok); assertNull(good.failed); assertEquals("ok", good.links)
        val none = RootChrootCore.parseProbe("ok tools\nok rootfs\nok private\nok bind\nok chroot\nok nolinks")
        assertTrue(none.ok); assertEquals("none", none.links)
        val broken = RootChrootCore.parseProbe("ok tools\nok rootfs\nok private\nok bind\nok chroot\nfail links")
        assertFalse(broken.ok); assertEquals("links", broken.failed); assertEquals("broken", broken.links)
        val noChroot = RootChrootCore.parseProbe("ok tools\nok rootfs\nok private\nok bind\nfail chroot")
        assertFalse(noChroot.ok); assertEquals("chroot", noChroot.failed)
        val none2 = RootChrootCore.parseProbe("fail tools")
        assertEquals("tools", none2.failed)
        // A probe that stopped without saying why still fails, at the first step it didn't reach.
        val cut = RootChrootCore.parseProbe("ok tools\nok rootfs\nsu: something odd")
        assertFalse(cut.ok); assertEquals("private", cut.failed)
        val empty = RootChrootCore.parseProbe("")
        assertFalse(empty.ok); assertEquals("tools", empty.failed)
    }

    @Test fun chrootIsOnlyUsedWhenEverythingAllowsItWithoutAskingRoot() {
        assertTrue(RootChrootCore.active(featureOn = true, rootOn = true, rootDenied = false, ready = true, hint = false))
        assertTrue("the last run's probe lets a start go straight to chroot", RootChrootCore.active(true, true, false, ready = false, hint = true))
        assertFalse("nothing probed yet", RootChrootCore.active(true, true, false, false, false))
        assertFalse(RootChrootCore.active(false, true, false, true, true))
        assertFalse(RootChrootCore.active(true, false, false, true, true))
        assertFalse("root refused: modules start under proot", RootChrootCore.active(true, true, rootDenied = true, ready = true, hint = true))
    }

    @Test fun fallsBackToProotAfterThreeFailedLaunchesInARow() {
        val f = RootChrootCore.Fallback()
        assertFalse(f.record("jf", RootChrootCore.SETUP_FAILED, 50))
        assertFalse(f.record("jf", 1, 900))
        assertFalse(f.isFallback("jf"))
        assertTrue(f.record("jf", 127, 100))
        assertTrue(f.isFallback("jf"))
        assertEquals(RootChrootCore.Reason("exited", 127), f.reasons()["jf"])
        assertFalse("already fallen back", f.record("jf", 1, 10))
        assertFalse("other daemons are unaffected", f.isFallback("sonarr"))
    }

    @Test fun aDaemonThatRanForAWhileIsNotAFailedLaunch() {
        val f = RootChrootCore.Fallback()
        repeat(2) { f.record("x", 1, 100) }
        assertFalse("it ran long enough, then exited: the count starts again", f.record("x", 1, RootChrootCore.FAST_EXIT_MS + 1))
        assertFalse(f.record("x", 1, 100))
        assertFalse(f.record("x", 1, 100))
        assertFalse(f.isFallback("x"))
        assertTrue(f.record("x", RootChrootCore.WORKDIR_FAILED, 5))
        assertEquals("workdir", f.reasons()["x"]!!.code)
        f.clear()
        assertFalse(f.isFallback("x"))
        assertTrue(f.reasons().isEmpty())
    }

    @Test fun aCleanFastExitIsNotAFailure() {
        val f = RootChrootCore.Fallback()
        repeat(5) { assertFalse(f.record("oneshot", 0, 10)) }
        assertFalse(f.isFallback("oneshot"))
    }

    @Test fun reasonCodesNameTheLauncherErrors() {
        assertEquals("setup_failed", RootChrootCore.reasonCode(111))
        assertEquals("workdir", RootChrootCore.reasonCode(112))
        assertEquals("exited", RootChrootCore.reasonCode(1))
    }

    // ---- the launcher script ----------------------------------------------------------------

    private val script = File("src/main/assets/chroot-launcher.sh")

    private fun sh(vararg args: String, dir: File = tmp.root): Pair<Int, String> {
        val p = ProcessBuilder(listOf("/bin/sh") + args).directory(dir).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    @Test fun theLauncherIsValidShell() {
        assertTrue(script.isFile)
        val (rc, out) = sh("-n", script.absolutePath)
        assertEquals(out, 0, rc)
        // Written to be run by the system sh: no bash-only syntax.
        val text = script.readText()
        assertFalse(text.contains("[["))
        assertFalse(text.contains("\${@:"))
    }

    @Test fun theLauncherRefusesBadArgumentsWithTheSetupCode() {
        val copy = tmp.newFolder("run").resolve("launcher.sh").also { script.copyTo(it) }
        val (rc, out) = sh(copy.path, "x", "1", "/nonexistent", "/", "--")
        assertEquals(out, RootChrootCore.SETUP_FAILED, rc)
        assertTrue(out, out.contains("homedroid-chroot: bad arguments"))
        val (rc2, out2) = sh(copy.path, "bad name", "1", "/nonexistent", "/", "-b", "/dev", "/dev", "--", "true")
        assertEquals(out2, RootChrootCore.SETUP_FAILED, rc2)
        assertTrue(out2, out2.contains("bad name"))
        val (rc3, out3) = sh(copy.path, "x", "12x", "/nonexistent", "/", "-b", "/dev", "/dev", "--", "true")
        assertEquals(out3, RootChrootCore.SETUP_FAILED, rc3)
        val (rc4, out4) = sh(copy.path, "x", "1", "/nonexistent", "/", "-b", "/dev", "/dev", "--", "true")
        assertEquals(out4, RootChrootCore.SETUP_FAILED, rc4)
        assertTrue(out4, out4.contains("is missing"))
    }

    @Test fun stoppingNeverSignalsAStalePidOrTheSystemsOwnNamespace() {
        val run = tmp.newFolder("run2")
        val copy = run.resolve("launcher.sh").also { script.copyTo(it) }
        val me = ProcessHandle.current().pid()
        // This process's real mount namespace: the one a stale or reused pid would show.
        val ns = File("/proc/self/ns/mnt").toPath().let { java.nio.file.Files.readSymbolicLink(it).toString() }
        val inode = Regex("""\[(\d+)]""").find(ns)?.groupValues?.get(1)
        run.resolve("stale.pid").writeText("$me 123456789\n")
        if (inode != null) run.resolve("host.pid").writeText("$me $inode\n")
        for (signal in listOf("TERM", "KILL")) {
            val (rc, out) = sh(copy.path, "--stop", signal, "stale", "host")
            assertEquals(out, 0, rc)
        }
        // Reaching this line means the test JVM wasn't signalled. A KILL stop forgets the pid files.
        assertFalse(run.resolve("stale.pid").exists())
        assertFalse(run.resolve("host.pid").exists())
        run.resolve("keepme.pid").writeText("$me 1\n")
        val (rc, _) = sh(copy.path, "--sweep", "KILL", "keepme")
        assertEquals(0, rc)
        assertTrue(run.resolve("keepme.pid").exists())
    }

    @Test fun rootRunsALauncherTheAppCannotWrite() {
        val path = RootChrootCore.rootLauncherPath("dev.homedroid")
        assertEquals("/data/adb/homedroid/dev.homedroid/run/chroot/launcher.sh", path)
        assertTrue(RootChrootCore.isChroot(listOf("su", "-c", "exec unshare -m /system/bin/sh '$path' x")))
        assertFalse(RootChrootCore.validPackage("../etc"))
        assertFalse(RootChrootCore.validPackage("dev.homedroid; rm"))
        val sha = "a".repeat(64)
        val c = RootChrootCore.installCommand("/data/user/0/dev.homedroid/files/run/chroot/launcher.sh", path, sha)
        assertTrue("chown -R 0:0 '/data/adb/homedroid/dev.homedroid'" in c)
        assertTrue("chmod -R go-rwx '/data/adb/homedroid/dev.homedroid'" in c)
        // The copy is checked against the APK's hash before it replaces the launcher.
        assertTrue(c.indexOf("sha256sum '$path.new'") < c.indexOf("mv -f '$path.new' '$path'"))
        assertTrue("exit 1" in c)
        assertEquals(false, runCatching { RootChrootCore.installCommand("a", path, "nothex") }.isSuccess)
    }

    /** Runs the real install script as "root" in a user namespace (skipped where unshare -r isn't allowed). */
    @Test fun installOnlyAcceptsTheAppsOwnLauncher() {
        if (ProcessBuilder("unshare", "-r", "true").start().waitFor() != 0) return
        val base = tmp.newFolder("install")
        val good = "#!/system/bin/sh\necho launcher\n".toByteArray()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(good).joinToString("") { "%02x".format(it) }
        val appCopy = File(base, "app-launcher.sh").apply { writeBytes(good) }
        val dst = File(base, "adb/homedroid/dev.homedroid/run/chroot/launcher.sh")
        fun install(): Int = ProcessBuilder("unshare", "-r", "/bin/sh", "-c", RootChrootCore.installCommand(appCopy.path, dst.path, sha))
            .redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() }
        assertEquals(0, install())
        assertTrue(dst.readBytes().contentEquals(good))
        // A module rewrote the app's copy: root refuses it and keeps the verified launcher.
        appCopy.writeText("#!/system/bin/sh\nevil\n")
        assertEquals(0, install())
        assertTrue(dst.readBytes().contentEquals(good))
        dst.delete()
        assertEquals(1, install())
        assertFalse(dst.exists()); assertFalse(File(dst.path + ".new").exists())
    }
}
