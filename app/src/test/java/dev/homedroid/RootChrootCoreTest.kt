package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RootChrootCoreTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    private val launcher = "/data/user/0/dev.homedroid/files/run/chroot/launcher.sh"

    @Test fun switchAndOciNeverSelectModulesImplicitly() {
        val mqtt = listOf(RootChrootCore.Candidate("mosquitto", true))
        val t3 = listOf(RootChrootCore.Candidate("n8n-server", false))
        val legacy = JSONObject().put("oci", true)
        assertFalse(RootChrootCore.policy(legacy).allows("mosquitto", mqtt))
        assertFalse(RootChrootCore.policy(legacy).allows("n8n", t3))
        val trial = RootChrootCore.settings(JSONObject("""{"selected":["mosquitto","mosquitto"]}"""), JSONObject())
        assertEquals(1, trial.getJSONArray("selected").length())
        val policy = RootChrootCore.policy(trial)
        assertTrue(policy.allows("mosquitto", mqtt))
        assertFalse(policy.allows("syncthing", listOf(RootChrootCore.Candidate("syncthing", true))))
        val picked = RootChrootCore.settings(JSONObject("""{"selected":["n8n"]}"""), trial)
        assertFalse(RootChrootCore.policy(picked).allows("n8n", t3))
        val enabled = RootChrootCore.settings(legacy, picked)
        val images = RootChrootCore.policy(enabled)
        assertTrue(images.allows("n8n", t3))
        assertFalse(images.allows("seerr", listOf(RootChrootCore.Candidate("seerr-server", false))))
        assertFalse(images.allows("mosquitto", mqtt))
        assertFalse(images.allows("n8n", t3 + RootChrootCore.Candidate("helper", true, fileBind = true)))
        assertFalse(RootChrootCore.policy(RootChrootCore.settings(JSONObject("""{"selected":[]}"""), enabled)).allows("n8n", t3))
    }

    @Test fun owedFilesAreNotedPerDaemon() {
        val names = setOf("n8n-server", "mosquitto")
        assertEquals("mosquitto\nn8n-server\n", RootChrootCore.formatOwed(names))
        assertEquals(names, RootChrootCore.parseOwed(RootChrootCore.formatOwed(names)))
        assertNull("an older version only noted that there were some", RootChrootCore.parseOwed("1\n"))
        assertEquals(emptySet<String>(), RootChrootCore.parseOwed(RootChrootCore.formatOwed(emptySet())))
        assertEquals("a damaged line is dropped", setOf("mosquitto"), RootChrootCore.parseOwed("../x\nmosquitto\n"))
    }

    @Test fun choosingAModuleAgainGivesItAFreshStart() {
        fun policy(vararg ids: String, oci: Boolean = false) = RootChrootCore.Policy(ids.toSet(), oci)
        assertEquals(setOf("mosquitto"), policy().changedFrom(policy("mosquitto")))
        assertEquals(setOf("a", "c"), policy("b", "c").changedFrom(policy("a", "b")))
        assertEquals("images may move", setOf("a", "b"), policy("a", oci = true).changedFrom(policy("a", "b")))
        assertTrue(policy("a").changedFrom(policy("a")).isEmpty())
        val fallback = RootChrootCore.Fallback()
        repeat(3) { for (name in listOf("mosquitto", "sonarr")) fallback.record(name, RootChrootCore.SETUP_FAILED, 10) }
        fallback.forget(listOf("mosquitto"))
        assertFalse(fallback.isFallback("mosquitto"))
        assertTrue("another module's fallback stays", fallback.isFallback("sonarr"))
        assertFalse("its failures are counted from zero", fallback.record("mosquitto", RootChrootCore.SETUP_FAILED, 10))
    }

    @Test fun malformedModuleSelectionFailsClosed() {
        for (value in listOf("null", "true", "42", """["mosquitto",1]""", """["*"]""", """["custom-test"]""", """["../app"]""")) {
            val invalid = JSONObject("""{"selected":$value}""")
            assertTrue(RootChrootCore.policy(invalid).selected.isEmpty())
            assertTrue(runCatching { RootChrootCore.settings(invalid, JSONObject()) }.exceptionOrNull() is RootCore.Invalid)
        }
    }

    @Test fun onlyAlpineOrOptedInImagesWithoutSysvipcAreEligible() {
        fun ok(name: String, alpine: Boolean, ipc: Boolean = false, oci: Boolean = false, shell: Boolean = true, shadowed: Boolean = false) =
            RootChrootCore.eligible(RootChrootCore.Candidate(name, alpine, ipc, shell, shadowed), oci)
        assertTrue(ok("jellyfin", alpine = true))
        assertFalse("the kernel has no SysV IPC", ok("postgres", alpine = true, ipc = true))
        assertFalse("names become pid file names", ok("../evil", alpine = true))
        assertFalse(ok("", alpine = true))
        assertTrue(ok("app-svc.1_x", alpine = true))
        assertFalse("a pulled OCI image stays on proot unless opted in", ok("immich-server", alpine = false))
        assertTrue("an opted-in image with a shell and env", ok("immich-server", alpine = false, oci = true))
        assertFalse("no /bin/sh or env", ok("immich-server", alpine = false, oci = true, shell = false))
        assertFalse("a /data bind hides the rootfs path", ok("immich-server", alpine = false, oci = true, shadowed = true))
        assertFalse("user containers are never chrooted", ok("custom-my-thing", alpine = false, oci = true))
        assertFalse("System V IPC still rules it out", ok("immich-server", alpine = false, ipc = true, oci = true))
        assertFalse(ok("custom-alpine", alpine = true, oci = true))
    }

    @Test fun aBindOverTheRootfsPathShadowsItsAliases() {
        val aliases = RootChrootCore.aliases("/data/user/0/dev.homedroid/files/alpine", "/data/data/dev.homedroid/files/alpine")
        assertFalse(RootChrootCore.isAliasShadowed(aliases, emptyList()))
        assertTrue("Immich/Node-RED/Fireshare bind /data", RootChrootCore.isAliasShadowed(aliases, listOf("/mnt/media" to "/data")))
        assertTrue("/data/ also counts", RootChrootCore.isAliasShadowed(aliases, listOf("/mnt/media" to "/data/")))
        assertTrue("binding / hides everything", RootChrootCore.isAliasShadowed(aliases, listOf("/mnt/media" to "/")))
        assertTrue("a parent of the canonical path", RootChrootCore.isAliasShadowed(aliases, listOf("/mnt/x" to "/data/data/dev.homedroid")))
        assertFalse("an unrelated path is fine", RootChrootCore.isAliasShadowed(aliases, listOf("/mnt/x" to "/datastore")))
        assertFalse("a child of the alias is not a shadow", RootChrootCore.isAliasShadowed(aliases, listOf("/mnt/x" to "/data/data/dev.homedroid/files/alpine/config")))
    }

    @Test fun theOciSettingIsAValidatedBooleanAndDefaultsToOff() {
        assertFalse(RootChrootCore.ociEnabled(org.json.JSONObject()))
        assertTrue(RootChrootCore.ociEnabled(org.json.JSONObject().put("oci", true)))
        assertFalse(RootChrootCore.ociEnabled(org.json.JSONObject().put("oci", "yes")))
        val current = org.json.JSONObject().put("other", 1)
        val on = RootChrootCore.settings(org.json.JSONObject().put("oci", true), current)
        assertEquals(true, on.getBoolean("oci"))
        assertEquals(1, on.getInt("other"))
        assertEquals("the current settings are not changed in place", null, current.opt("oci"))
        val off = RootChrootCore.settings(org.json.JSONObject().put("oci", false), on)
        assertEquals(false, off.getBoolean("oci"))
        for (bad in listOf("true", 1, org.json.JSONObject.NULL)) {
            val e = runCatching { RootChrootCore.settings(org.json.JSONObject().put("oci", bad), current) }.exceptionOrNull()
            assertTrue("$bad is rejected", e is RootCore.Invalid)
            assertEquals("invalid", (e as RootCore.Invalid).code)
        }
        assertEquals("nothing posted, nothing changes", current.toString(), RootChrootCore.settings(org.json.JSONObject(), current).toString())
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

    @Test fun moduleFoldersAreAlsoAtTheirOwnPathForProotsLinks() {
        val files = "/data/data/p/files"
        val data = "$files/appdata/n8n"
        val rootfs = "$files/images/n8n/server"
        // An image module's binds, as Services builds them.
        val spec = listOf(
            "$data/home" to "/root", "$rootfs/root" to "/mnt/image-root", "$data/t3" to "/root/.t3", "$data/runtime" to "/opt/app",
            "$data/storage" to "/srv/projects", "$data/links" to "$data/links",
        )
        val binds = RootChrootCore.binds(
            systemDirs = listOf("/proc", "/sys"), androidDirs = emptyList(), linkerConfig = null, libDir = "",
            volumeRoots = listOf("/storage/emulated/0"), specBinds = spec, disksDir = "$files/disks",
        )
        fun aliases(vararg hosts: String) = RootChrootCore.hostAliases(binds, hosts.toList(), rootfs)
        val own = aliases(*spec.map { it.first }.toTypedArray())
        assertEquals(listOf("$data/home", "$data/t3", "$data/runtime", "$data/storage"), own.map { it.guest })
        assertTrue("same path on both sides, never fatal", own.all { it.host == it.guest && !it.required })
        // The launcher works through its options in order: the rootfs alias, the module's binds, then these.
        val suffix = RootChrootCore.launchCommand("/su", launcher, "x", rootfs, "/root", listOf(rootfs), binds + own, listOf("true")).last()
        val order = listOf("-a '$rootfs'", "-b '$data/t3' '/root/.t3'", "-o '$data/t3' '$data/t3'").map { suffix.indexOf(it) }
        assertTrue("$order in $suffix", order.first() >= 0 && order == order.sorted() && order.toSet().size == 3)

        assertEquals("parents first, once", listOf("$data/a", "$data/a/deep"), aliases("$data/a/deep", "$data/a/", "$data/a").map { it.guest })
        assertEquals("already at their own path", emptyList<Any>(), aliases("$data/links", "$data/links/sub"))
        assertEquals("an optional bind may have failed", listOf("/storage/emulated/0/Code"), aliases("/storage/emulated/0/Code").map { it.guest })
        assertEquals("the rootfs alias covers them", emptyList<Any>(), aliases("$rootfs/root", rootfs))
        assertEquals("would hide the rootfs", emptyList<Any>(), aliases(files, "$files/images/", "/", "relative"))
        assertEquals("a similar name is another folder", listOf("$rootfs-old"), aliases("$rootfs-old").map { it.guest })
    }

    @Test fun bindsAddTheDisksFolderAndMountNestedPathsAfterTheirParent() {
        val binds = RootChrootCore.binds(
            systemDirs = listOf("/proc", "/sys"),
            androidDirs = emptyList(),
            linkerConfig = null,
            libDir = "",
            volumeRoots = listOf("/storage/emulated/0"),
            specBinds = listOf("/host/t3" to "/root/.t3", "/host/home" to "/root", "/host/data" to "/data"),
            disksDir = "/files/disks",
        )
        assertEquals(listOf("/proc", "/sys", "/storage/emulated/0", "/files/disks", "/root", "/data", "/root/.t3"), binds.map { it.guest })
        assertFalse("the disks folder is optional", binds.first { it.guest == "/files/disks" }.required)
        assertFalse("an empty lib dir adds no bind", binds.any { it.guest.isEmpty() })
        // Stable for equal depth: the caller's order is kept.
        assertEquals(listOf("/root", "/data"), binds.filter { it.guest in listOf("/root", "/data") }.map { it.guest })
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
        // `--enter NAME` is followed by the WATCH pid WRAP inserts ($$), then the launcher's own arguments.
        assertEquals("exec /system/bin/sh '$launcher' --enter 'app-svc'", prefix)
        assertEquals(
            "'/data/user/0/dev.homedroid/files/alpine' '/root' -e '/usr/bin/env' -a '/data/data/dev.homedroid/files/alpine' " +
                "-b '/dev' '/dev' -o '/data/app/~~a==/lib/arm64' '/data/app/~~a==/lib/arm64' " +
                "-- 'HOME=/root' 'MSG=it'\\''s here' '/usr/bin/app' '--flag' 'two words'",
            suffix,
        )
    }

    @Test fun theLaunchCommandCarriesThePrivateDevAndTheEnvToUse() {
        val cmd = RootChrootCore.launchCommand(
            "/su", launcher, "jf", "/rootfs", "/config", emptyList(), emptyList(), listOf("app"),
            shmDir = "/files/shm/jf", mediaDev = true, envBin = "/bin/env",
        )
        val suffix = cmd[5]
        assertTrue(suffix, suffix.startsWith("'/rootfs' '/config' -d '/files/shm/jf' -e '/bin/env' -M -- "))
        assertTrue(RootChrootCore.isChroot(cmd))
        // No shm folder and no MediaCodec profile: no -d and no -M, but the env is always explicit.
        val plain = RootChrootCore.launchCommand("/su", launcher, "jf", "/rootfs", "/config", emptyList(), emptyList(), listOf("app"))
        assertTrue(plain[5], plain[5].startsWith("'/rootfs' '/config' -e '/usr/bin/env' -- "))
        assertFalse(plain[5].contains(" -d ") || plain[5].contains(" -M "))
    }

    @Test fun stopAndSweepCommandsQuoteAndRejectBadNames() {
        assertEquals("/system/bin/sh '$launcher' --stop TERM 'a' 'b-c'", RootChrootCore.stopCommand(launcher, "TERM", listOf("a", "b-c", "x; reboot", "")))
        assertEquals("/system/bin/sh '$launcher' --sweep KILL 'keep'", RootChrootCore.sweepCommand(launcher, "KILL", listOf("keep", "\$(id)")))
        assertEquals("/system/bin/sh '$launcher' --gone", RootChrootCore.goneCommand(launcher, emptyList()))
        val all = RootChrootCore.stopAllCommand(launcher, emptyList()).lines()
        assertEquals("nothing can run without a launcher", "if [ -f '$launcher' ]; then", all[0])
        assertTrue("already gone: no waiting", all[1].contains("--gone > /dev/null || {") && all[1].contains("--sweep TERM"))
        assertEquals("sleep 3", all[2])
        assertTrue(all[3].contains("--sweep KILL"))
        assertTrue("the status is whether they really ended", all[4].endsWith("--gone; }"))
        val some = RootChrootCore.stopAllCommand(launcher, listOf("a")).lines()
        assertTrue(some[1].contains("--stop TERM 'a'") && some[3].contains("--stop KILL 'a'") && some[4].contains("--gone 'a'"))
        assertEquals(0, sh("-c", RootChrootCore.stopAllCommand(tmp.root.path + "/none.sh", emptyList())).first)
    }

    @Test fun filesComeBackOnlyForDaemonsThatLeaveTheChroot() {
        val root = { name: String -> Spec(name, listOf("/system/bin/sh", launcher, name)) }
        val proot = { name: String -> Spec(name, listOf("/lib/libproot.so", name)) }
        val stopped = listOf(root("valkey"), root("stays"), root("removed"), proot("plain"))
        assertEquals(listOf("valkey"), RootChrootCore.handback(stopped, listOf(proot("valkey"), root("stays"), proot("plain"), proot("new"))))
        assertEquals(emptyList<String>(), RootChrootCore.handback(emptyList(), listOf(proot("valkey"))))
    }

    @Test fun chownOnlyTouchesWhatIsNotTheAppsAndStaysOnOneFilesystem() {
        val cmd = RootChrootCore.chownCommand(10293, listOf("/f/alpine", "/f/appdata"), "/f/images")
        assertTrue("the first existing folder's context is used", cmd.contains("for d in '/f/alpine' '/f/appdata'; do [ -e \"\$d\" ]"))
        assertTrue(cmd.contains("ls -Zd \"\$d\" | cut -d' ' -f1"))
        assertTrue("both uid and gid are checked", cmd.contains("find \"\$d\" -xdev \\( ! -user 10293 -o ! -group 10293 \\) -print0"))
        assertTrue(cmd.contains("chown -h 10293:10293"))
        assertTrue(cmd.contains("chcon -h"))
        assertTrue("chcon skips unknown '?' contexts", cmd.contains("[ \"\$c\" != \"?\" ]"))
        assertTrue("a missing folder is skipped", cmd.contains("[ ! -e \"\$d\" ] && continue"))
        assertTrue("a failed chown is never masked", cmd.contains("|| fail=1"))
        assertTrue(cmd.trimEnd().endsWith("exit \$fail"))
        assertEquals("true", RootChrootCore.chownCommand(1, emptyList(), "/f/images"))
    }

    @Test fun maintenanceFoldersCoverWhatARootDaemonMayHaveWritten() {
        assertEquals(
            listOf("/f/appdata/jellyfin", "/f/images/immich-server", "/f/shm/immich-server"),
            RootChrootCore.maintenanceDirs("/f", listOf("jellyfin"), listOf("immich-server")),
        )
        assertEquals(
            listOf("/f/appdata/jellyfin", "/f/images/jellyfin-server", "/f/shm/jellyfin-server", "/f/alpine/var/lib/jellyfin"),
            RootChrootCore.maintenanceDirs("/f", listOf("jellyfin"), listOf("jellyfin-server"), extraDirs = listOf("/f/alpine/var/lib/jellyfin")),
        )
        assertEquals(
            listOf("/f/appdata/a", "/f/images/s", "/f/shm/s", "/f/shm/alpine", "/f/alpine"),
            RootChrootCore.maintenanceDirs("/f", listOf("a", "a"), listOf("s", "s"), includeAlpine = true),
        )
    }

    @Test fun maintenanceFoldersFollowImageNamesNotServiceNames() {
        // romm has three daemons (romm-api, romm-worker, romm-web) but one image, romm-server: a multi-service app
        // must not name folders after its daemons, which do not exist under images/ or shm/.
        val dirs = RootChrootCore.maintenanceDirs("/f", listOf("romm"), listOf("romm-server"))
        assertTrue("the image folder is recovered", "/f/images/romm-server" in dirs)
        assertTrue("its shared memory too", "/f/shm/romm-server" in dirs)
        assertFalse("a daemon name is not an image folder", dirs.any { "/f/images/romm-api" == it || "/f/shm/romm-api" == it })
        assertFalse(dirs.any { it.contains("romm-worker") || it.contains("romm-web") })
    }

    @Test fun internalPathsStayInsideTheAppsOwnStorage() {
        val root = "/data/user/0/dev.homedroid/files"
        val disks = "$root/disks"
        fun internal(path: String, base: String = root) = RootChrootCore.isInternalPath(base, path, disks)
        assertTrue(internal(root))
        assertTrue(internal("$root/appdata/minecraft/storage"))
        assertTrue(internal("$root/appdata/x", base = "$root/"))
        assertTrue("the Alpine library lives inside the app's files", internal("$root/alpine/srv/minecraft"))
        assertFalse("external storage is never chowned by a module operation", internal("/storage/emulated/0/minecraft"))
        assertFalse("a sibling prefix is not inside", internal("/data/user/0/dev.homedroid/files2"))
        assertFalse(internal("/data/user/0/dev.homedroid"))
        assertFalse("a USB disk is mounted below the app's files", internal("$disks/1A2B-3C4D/Homedroid/Minecraft"))
        assertFalse(internal(disks))
        assertTrue("only the disks folder itself", internal("$root/disks2/x"))
    }

    @Test fun aGlobalHandbackNeedsEveryChrootDaemonGone() {
        val chroot = { name: String -> Spec(name, listOf("/system/bin/sh", launcher, name)) }
        val proot = { name: String -> Spec(name, listOf("/lib/libproot.so", name)) }
        assertTrue(RootChrootCore.isGlobalHandback(listOf("a"), listOf("a"), emptyList()))
        assertTrue(RootChrootCore.isGlobalHandback(listOf("a"), emptyList(), listOf(proot("b"))))
        assertFalse("a sibling still runs in the chroot", RootChrootCore.isGlobalHandback(listOf("a"), listOf("a", "b"), emptyList()))
        assertFalse("a sibling is about to start in the chroot", RootChrootCore.isGlobalHandback(listOf("a"), listOf("a"), listOf(chroot("c"))))
        assertTrue("the leaving daemons may still be listed", RootChrootCore.isGlobalHandback(listOf("a", "b"), listOf("a", "b"), listOf(proot("a"))))
    }

    /** Runs the real chown script on [data] with a stub `chown` that logs its files, for a uid that owns none of them. */
    private fun runChown(box: File, data: File, rc: Int, exclude: List<String> = emptyList(), chown: String = ""): Pair<Int, List<String>> {
        val bin = File(box, "bin").apply { mkdirs() }
        val log = File(box, "log").apply { delete() }
        fun stub(name: String, body: String) = File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        stub("ls", "echo 'u:object_r:app_data_file:s0 x'")
        stub("chcon", "exit 0")
        stub("chown", "$chown\nshift 2; for f in \"\$@\"; do echo \"\$f\" >> '${log.path}'; done; exit $rc")
        val p = ProcessBuilder("/bin/sh", "-c", RootChrootCore.chownCommand(54321, listOf(data.path), "${box.path}/images", exclude))
            .apply { environment()["PATH"] = "${bin.path}:/usr/bin:/bin" }.redirectErrorStream(true).start()
        p.inputStream.readBytes()
        return p.waitFor() to (if (log.exists()) log.readLines().map { it.removePrefix(data.path) } else emptyList())
    }

    @Test fun aFailedChownIsNeverMaskedByASuccessfulChcon() {
        val box = tmp.newFolder("chown-run")
        val data = File(box, "data").apply { mkdirs() }
        File(data, "root-owned.txt").writeText("x")
        assertEquals("a failed chown fails the run even when chcon succeeds", 1, runChown(box, data, 1).first)
        assertEquals("and a successful chown passes", 0 to setOf("", "/root-owned.txt"), runChown(box, data, 0).let { it.first to it.second.toSet() })
    }

    /** Android 11's `find -exec {} +` starts nothing at all once there are many thousands of files. */
    @Test fun recoveryPassesManyFilesInBatches() {
        val box = tmp.newFolder("chown-many")
        val data = File(box, "data").apply { mkdirs() }
        val names = (1..1200).map { "f $it" } + listOf("-n", "two\nlines")
        names.forEach { File(data, it).writeText("") }
        val (rc, touched) = runChown(box, data, 0)
        assertEquals(0, rc)
        assertEquals("every file once, and the folder", names.size + 2, touched.size)
        assertTrue(touched.containsAll(names.filter { '\n' !in it }.map { "/$it" }))
        assertFalse(RootChrootCore.chownCommand(1, listOf("/f/images"), "/f/images").contains("{} +"))
        // Only the first batch fails.
        val once = File(box, "once")
        assertEquals(1, runChown(box, data, 0, chown = "[ -e '${once.path}' ] || { : > '${once.path}'; exit 1; }").first)
        // The paths could not all be listed.
        File(box, "bin/find").apply { writeText("#!/bin/sh\nexit 1\n"); setExecutable(true) }
        assertEquals(1, runChown(box, data, 0).first)
    }

    /** Otherwise Claude Code's folder in it would be the app's, and refused, the next time the module enters the chroot. */
    @Test fun recoveryEmptiesTheChrootsOwnTmp() {
        val box = tmp.newFolder("chown-tmp")
        val images = File(box, "images").apply { mkdirs() }
        val secret = File(box, "outside/secret").apply { parentFile!!.mkdirs(); writeText("x") }
        val own = File(images, "n8n-server/${RootChrootCore.TMP_DIR}")
        val kept = File(images, "n8n-server/tmp/old").apply { parentFile!!.mkdirs(); writeText("x") }
        // Once with the folder of all images, once with this one's.
        for (dir in listOf(images, own.parentFile!!)) {
            File(own, "claude-0/a b").mkdirs(); File(own, ".hidden").writeText("x")
            java.nio.file.Files.createSymbolicLink(File(own, "link").toPath(), secret.parentFile!!.toPath())
            assertEquals(0, runChown(box, dir, 0).first)
            assertEquals("the folder stays: it is what the next start mounts", emptyList<String>(), own.list()!!.toList())
        }
        assertTrue("links are not followed", secret.exists())
        assertTrue("the image's own /tmp stays", kept.exists())
        val linked = File(images, "other").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(linked, RootChrootCore.TMP_DIR).toPath(), secret.parentFile!!.toPath())
        assertEquals(0, runChown(box, images, 0).first)
        assertTrue("nor is a link in its place", secret.exists())
        // A folder of that name in a module's data is the user's.
        val data = File(box, "appdata/x").apply { mkdirs() }
        val named = File(data, "${RootChrootCore.TMP_DIR}/mine").apply { parentFile!!.mkdirs(); writeText("x") }
        for (dir in listOf(data, data.parentFile!!)) assertEquals(0, runChown(box, dir, 0).first)
        assertTrue(named.exists())
    }

    @Test fun recoveryLeavesTheDataOfRunningDaemonsAlone() {
        val box = tmp.newFolder("chown-exclude")
        val data = File(box, "alpine").apply { mkdirs() }
        for (f in listOf("var/lib/live [1]/db", "var/lib/live 1/db", "var/lib/mine/db")) File(data, f).apply { parentFile!!.mkdirs(); writeText("x") }
        val (rc, touched) = runChown(box, data, 0, listOf("${data.path}/var/lib/live [1]", "${data.path}/none"))
        assertEquals(0, rc)
        assertTrue("/var/lib/mine/db" in touched)
        assertTrue("the excluded path is not a pattern", "/var/lib/live 1/db" in touched)
        assertFalse(touched.toString(), touched.any { it.startsWith("/var/lib/live [1]") })
    }

    @Test fun aModulesDaemonsEnterAndLeaveTheChrootTogether() {
        fun d(name: String, alpine: Boolean = false, ipc: Boolean = false, shadowed: Boolean = false) =
            RootChrootCore.Candidate(name, alpine, ipc, aliasShadowed = shadowed)
        val romm = listOf(d("romm-api"), d("romm-valkey", alpine = true))
        assertTrue(RootChrootCore.eligible(romm, ociEnabled = true))
        assertFalse("the Alpine helper waits for the opt-in too", RootChrootCore.eligible(romm, ociEnabled = false))
        assertFalse(RootChrootCore.eligible(listOf(d("x-db", alpine = true, ipc = true), d("x-web", alpine = true)), true))
        assertFalse(RootChrootCore.eligible(emptyList(), true))
    }

    @Test fun catalogModulesNeverMixRuntimes() {
        val alias = listOf("/data/data/dev.homedroid/files/images/x")
        fun module(id: String) = Apps.parse(File("src/main/assets/apps.json").readText()).first { it.id == id }.let { app ->
            app.services.map {
                RootChrootCore.Candidate(
                    "$id-${it.name}", it.image == null, it.sysvipc,
                    aliasShadowed = it.image != null && RootChrootCore.isAliasShadowed(alias, it.binds),
                )
            }
        }
        for (id in listOf("fireshare", "immich", "brightbean")) {
            assertTrue("$id has a daemon that could enter alone", module(id).any { RootChrootCore.eligible(it, true) })
            assertFalse(id, RootChrootCore.eligible(module(id), true))
        }
        for (id in listOf("romm", "seerr")) assertTrue(id, RootChrootCore.eligible(module(id), true))
    }

    @Test fun onlyConfirmedStopsCountAsEnded() {
        val names = listOf("a-db", "a-web", "b")
        assertEquals(emptySet<String>(), RootChrootCore.survivors(names, true, ""))
        assertEquals(setOf("a-db"), RootChrootCore.survivors(names, false, "noise\nstill running: a-db other"))
        assertEquals("a timeout says nothing: none is taken for ended", names.toSet(), RootChrootCore.survivors(names, false, ""))
        assertEquals(names.toSet(), RootChrootCore.survivors(names, false, "still running:"))
        assertEquals("every recorded daemon was asked about", setOf("a-db", "b"), RootChrootCore.survivors(emptyList(), false, "still running: a-db b"))
        val modules = listOf(listOf("a-db", "a-web"), listOf("b"))
        assertEquals(setOf("a-db", "a-web"), RootChrootCore.withSiblings(listOf("a-db"), modules))
        assertEquals(emptySet<String>(), RootChrootCore.withSiblings(emptyList(), modules))
    }

    @Test fun alpineDaemonsAreToldApartPerService() {
        val apps = Apps.parse(File("src/main/assets/apps.json").readText()).associateBy { it.id }
        assertEquals(listOf("romm-valkey"), apps.getValue("romm").alpineServiceNames)
        assertEquals(listOf("sonarr"), apps.getValue("sonarr").alpineServiceNames)
        assertEquals(emptyList<String>(), apps.getValue("n8n").alpineServiceNames)
    }

    @Test fun programFoldersAnAppWritesToAreItsOwn() {
        val apps = Apps.parse(File("src/main/assets/apps.json").readText()).associateBy { it.id }
        assertEquals("Home Assistant installs into its venv as it runs", listOf("/opt/homeassistant"), apps.getValue("homeassistant").programDirs)
        assertEquals(listOf("/opt/Sonarr"), apps.getValue("sonarr").programDirs)
        assertEquals("a stamp in a shared folder names no folder", emptyList<String>(), apps.getValue("filex").programDirs)
        for (app in apps.values) for (dir in app.programDirs) {
            assertTrue("${app.id}: $dir", Regex("/opt/[^/]+").matches(dir))
            assertTrue("${app.id} removes $dir itself", app.uninstall.contains(dir))
        }
    }

    @Test fun diskUsageIsReadPastErrorLines() {
        assertEquals("du -skx '/a b'", RootChrootCore.duCommand("/a b"))
        assertEquals(1234L, RootChrootCore.parseDu("du: /a/x: No such file or directory\n1234\t/a"))
        assertNull(RootChrootCore.parseDu("du: /a: Permission denied"))
        assertNull(RootChrootCore.parseDu(""))
    }

    @Test fun theProbeCreatesDeviceNodesInsteadOfBindingThem() {
        val text = script.readText()
        assertTrue("toybox needs mknod to make a char device", text.contains("for t in unshare chroot mount mknod stat readlink; do"))
        assertFalse("toybox mount would loop-mount a non-directory bind source", text.contains("mount -o bind /dev/null"))
        assertTrue("the probe makes its null node with mknod", text.contains("mknod -m 666 \"\$PD/null\" c 1 3"))
    }

    @Test fun aDiskChangeNamesTheChrootDaemonsItAffects() {
        val rootfs = "/f/alpine"
        val chroot = { name: String, extra: String ->
            Spec(name, listOf("/system/bin/sh", "-c", "su -c", "${RootChrootCore.rootLauncherPath("dev.homedroid")} $rootfs", extra))
        }
        val daemons = listOf(
            chroot("on-disk", ""),
            chroot("on-disks-dir", "/f/disks"),
            Spec("plain", listOf("/lib/libproot.so", "-r", "/f/alpine")),
        )
        val storage = mapOf("on-disk" to "/f/disks/1A2B/media", "plain" to "/f/disks/1A2B/media", "on-disks-dir" to "/f/appdata/x")
        assertEquals(listOf("on-disk", "on-disks-dir"), RootChrootCore.affectedByDisk(daemons, "/f/disks/1A2B", storage, "/f/disks"))
        // A daemon whose storage is elsewhere but whose command binds the disks folder still holds the disk.
        assertEquals(listOf("on-disks-dir"), RootChrootCore.affectedByDisk(daemons, "/f/disks/9Z", storage, "/f/disks"))
        assertEquals(listOf("on-disk"), RootChrootCore.affectedByDisk(daemons, "/f/disks/1A2B", storage, null))
        assertEquals(emptyList<String>(), RootChrootCore.affectedByDisk(daemons, "/storage/emulated/0", storage, null))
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

    /** Claude Code refuses to start when its folder in /tmp belongs to the app's user, as everything made under proot does. */
    @Test fun anImageModuleGetsItsOwnTmp() {
        val data = RootChrootCore.Bind("/f/appdata/x", "/tmp/x", true)
        val tmp = RootChrootCore.tmpBind("/f/images/x-server", listOf(data))
        assertEquals(RootChrootCore.Bind("/f/images/x-server/${RootChrootCore.TMP_DIR}", "/tmp", false), tmp)
        assertNull("the module brings its own", RootChrootCore.tmpBind("/f/images/x-server", listOf(RootChrootCore.Bind("/f/appdata/x", "/tmp/", true))))
    }

    @Test fun aModuleTurnedOffInTheChrootGetsItsFilesBackBeforeProotRunsIt() {
        val modules = listOf(listOf("api", "db"), listOf("n8n"))
        assertEquals(setOf("n8n"), RootChrootCore.owedBefore("n8n", setOf("n8n", "api"), modules))
        assertEquals("the whole module at once", setOf("api", "db"), RootChrootCore.owedBefore("api", setOf("api", "db", "n8n"), modules))
        assertEquals("only what was in the chroot", setOf("api"), RootChrootCore.owedBefore("api", setOf("api"), modules))
        assertEquals(emptySet<String>(), RootChrootCore.owedBefore("db", setOf("api"), modules))
        assertEquals(emptySet<String>(), RootChrootCore.owedBefore("other", emptySet(), modules))
    }

    @Test fun gitTrustsReposMadeUnderProotUnlessTheUserDecidedOtherwise() {
        assertEquals("[safe]\n\tdirectory = *\n", RootChrootCore.gitConfigTrustingRepos(""))
        assertEquals("[user]\n\tname = x\n[safe]\n\tdirectory = *\n", RootChrootCore.gitConfigTrustingRepos("[user]\n\tname = x"))
        val written = RootChrootCore.gitConfigTrustingRepos("[core]\n")!!
        assertNull("written once", RootChrootCore.gitConfigTrustingRepos(written))
        assertNull(RootChrootCore.gitConfigTrustingRepos("[Safe] # mine\n\tdirectory = /srv/one\n"))
        assertNotNull("a comment decides nothing", RootChrootCore.gitConfigTrustingRepos("# [safe]\n"))
    }

    /** Runs the launcher's own bind_submounts with `mount` replaced: it prints what it would bind, or fails with [mountFails]. */
    private fun submounts(rootfs: File, host: File, target: File, mounted: List<String>, mountFails: Boolean = false): Pair<Int, String> {
        val info = tmp.newFile().apply {
            writeText(mounted.joinToString("") { "1 2 0:3 / ${it.replace(" ", "\\040")} rw - ext4 x rw\n" })
        }
        val function = script.readText().substringAfter("\nbind_submounts() {").substringBefore("\n}\n")
        val mount = if (mountFails) "return 1" else "shift 2; echo \"\$1 > \$2\""
        return sh(
            "-c", "ROOTREAL=\$1; MOUNTINFO=\$2\nmount() { $mount; }\nbind_submounts() {$function\n}\nbind_submounts \"\$3\" \"\$4\"",
            "sh", rootfs.path, info.path, host.path, target.path,
        )
    }

    /** toybox 0.8.3's `rbind` leaves out what is mounted below: /apex was empty and a USB disk's folder would be. */
    @Test fun whatIsMountedBelowABoundFolderIsBoundToo() {
        // A space in the host's own path, and the rootfs below the host.
        val host = File(tmp.newFolder("submounts").canonicalFile, "my files")
        val rootfs = File(host, "alpine"); val target = File(rootfs, "mnt")
        val below = listOf("a", "a/deep", "my disk")
        for (d in below) { File(host, d).mkdirs(); File(target, d).mkdirs() }
        File(host, "file").writeText("")
        val mounted = listOf("$host") + below.map { "$host/$it" } + listOf("$host/file", "$host/unplugged", "${host}2/x", "$target/a")
        val (rc, out) = submounts(rootfs, host, target, mounted)
        assertEquals(out, 0, rc)
        assertEquals(below.map { "$host/$it > $target/$it" }, out.trim().lines())
        assertEquals("already there: nothing is mounted twice", 0 to "", submounts(rootfs, host, host, mounted))
        assertEquals("nothing is mounted below", 0 to "", submounts(rootfs, host, target, emptyList()))
    }

    @Test fun aMissingSubmountOfADataFolderFailsTheLaunch() {
        val box = tmp.newFolder("submount-fails").canonicalFile
        val host = File(box, "disks"); val target = File(box, "root/disks")
        File(host, "USB1").mkdirs(); target.mkdirs()
        val gone = submounts(File(box, "root"), host, target, listOf("$host/USB1"))
        assertEquals("no folder to mount it on: ${gone.second}", 1, gone.first)
        File(target, "USB1").mkdirs()
        val refused = submounts(File(box, "root"), host, target, listOf("$host/USB1"), mountFails = true)
        assertEquals(refused.second, 1, refused.first)
        assertTrue(refused.second.contains("could not mount $host/USB1"))
        assertTrue("and the launcher stops on it", script.readText().contains("bind_submounts \"\$host\" \"\$target\" || fail "))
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

    @Test fun theLauncherEnterRefusesBadArgumentsWithTheSetupCode() {
        val copy = tmp.newFolder("run-enter").resolve("launcher.sh").also { script.copyTo(it) }
        // No root here: only the argument checks run before nsenter/unshare is attempted.
        for (args in listOf(listOf("--enter", "bad name", "1"), listOf("--enter", "x", "12x"), listOf("--enter", "", "1"), listOf("--enter", "x", ""))) {
            val (rc, out) = sh(copy.path, *args.toTypedArray())
            assertEquals("$args: $out", RootChrootCore.SETUP_FAILED, rc)
            assertTrue(out, out.startsWith("homedroid-chroot: bad "))
        }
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

    /**
     * The real launcher with a fake process table (`PID INODE` lines): `stat` reads it and `kill` removes from it,
     * except the pids in "stuck" and, for TERM, those in "stubborn".
     */
    private inner class FakePhone {
        val dir: File = tmp.newFolder()
        private val bin = File(dir, "bin").apply { mkdirs() }
        private val table = File(dir, "table")
        private val launcher = File(dir, "launcher.sh")
        init {
            fun stub(name: String, body: String) = File(bin, name).apply { writeText("#!/bin/sh\nD='${dir.path}'\n$body\n"); setExecutable(true) }
            stub("sleep", "exit 0")
            stub("stat", """
                case ${'$'}3 in
                %i) p=${'$'}{4#/proc/}; p=${'$'}{p%%/*}
                    case ${'$'}p in self) echo 7 ;; 1) echo 1 ;; *) sed -n "s/^${'$'}p //p" "${'$'}D/table" | grep . ;; esac ;;
                *) while read -r p i; do echo "${'$'}i /proc/${'$'}p/ns/mnt"; done < "${'$'}D/table" ;;
                esac""".trimIndent())
            stub("fakekill", """
                sig=${'$'}1; shift
                echo "${'$'}sig ${'$'}*" >> "${'$'}D/kills"
                for p in "${'$'}@"; do
                    grep -qx "${'$'}p" "${'$'}D/stuck" 2>/dev/null && continue
                    [ "${'$'}sig" = -TERM ] && grep -qx "${'$'}p" "${'$'}D/stubborn" 2>/dev/null && continue
                    sed -i "/^${'$'}p /d" "${'$'}D/table"
                done""".trimIndent())
            // Like toybox: without `--` it also reads the options that follow the command as its own.
            stub("nsenter", """
                ended=0
                for a in "${'$'}@"; do
                    case ${'$'}ended${'$'}a in 0--) ended=1 ;; 0-t | 0-m) ;; 0-*) echo "nsenter: Unknown option '${'$'}a'"; exit 1 ;; esac
                done
                while [ "${'$'}1" != -- ]; do shift; done
                shift
                echo entered
                exec "${'$'}@"
                """.trimIndent())
            stub("unshare", "echo \"unshare ${'$'}*\"")
            val text = script.readText()
            launcher.writeText(text.lines().filterNot { it.startsWith("PATH=") }.joinToString("\n")
                .replace("/system/bin/toybox kill", "${bin.path}/fakekill"))
        }
        fun processes(vararg lines: String) = table.writeText(lines.joinToString("") { "$it\n" })
        fun left() = table.readLines()
        fun list(name: String, vararg pids: String) = File(dir, name).writeText(pids.joinToString("") { "$it\n" })
        fun pidFile(name: String) = File(dir, "$name.pid")
        fun kills() = File(dir, "kills").takeIf { it.exists() }?.readLines().orEmpty()
        fun run(vararg args: String): Pair<Int, String> {
            val p = ProcessBuilder(listOf("/bin/sh", launcher.path) + args)
                .apply { environment()["PATH"] = "${bin.path}:/usr/bin:/bin" }.redirectErrorStream(true).start()
            p.outputStream.close()
            val out = p.inputStream.bufferedReader().readText()
            return p.waitFor() to out
        }
    }

    @Test fun enteringTheAppsNamespaceKeepsTheLaunchersOwnOptions() {
        val phone = FakePhone()
        phone.processes("500 88", "600 7")
        val options = arrayOf("/rootfs", "/root", "-d", "/shm", "-e", "/usr/bin/env", "-M", "-b", "/proc", "/proc", "--", "sh", "-c", "true")
        val started = "unshare -m /system/bin/sh ${File(phone.dir, "launcher.sh").path}"
        assertEquals(0 to "entered\n$started a 500 ${options.joinToString(" ")}\n", phone.run("--enter", "a", "500", *options))
        assertEquals("already in the app's namespace", 0 to "$started a 600 ${options.joinToString(" ")}\n", phone.run("--enter", "a", "600", *options))
    }

    @Test fun aStoppedDaemonIsGoneAndItsRecordToo() {
        val phone = FakePhone()
        phone.processes("100 55", "101 55", "102 55", "200 66")
        phone.pidFile("app").writeText("100 55 102\n")
        assertEquals(113 to "still running: app\n", phone.run("--gone", "app", "other"))
        assertEquals("no names: every recorded daemon", 113, phone.run("--gone").first)
        assertEquals(0 to "", phone.run("--stop", "KILL", "app"))
        assertEquals("only its own namespace", listOf("200 66"), phone.left())
        assertFalse(phone.pidFile("app").exists())
        assertEquals(0 to "", phone.run("--gone", "app"))
        assertEquals(0 to "", phone.run("--gone"))
    }

    @Test fun aProcessThatSurvivesKillIsStillReported() {
        val phone = FakePhone()
        phone.processes("100 55", "101 55", "102 55")
        phone.list("stuck", "101")
        phone.pidFile("app").writeText("100 55 102\n")
        assertEquals(113, phone.run("--stop", "KILL", "app").first)
        assertEquals("the survivor is what is recorded now", "101 55", phone.pidFile("app").readText().trim())
        assertEquals(113 to "still running: app\n", phone.run("--gone", "app"))
        phone.processes()
        assertEquals("its I/O finished and it ended", 0, phone.run("--gone", "app").first)
    }

    @Test fun childrenThatOutliveTheirDaemonAreFoundThroughTheWatcher() {
        val phone = FakePhone()
        phone.processes("100 55", "101 55", "102 55")
        phone.list("stubborn", "101", "102")
        phone.pidFile("app").writeText("100 55 102\n")
        assertEquals(0, phone.run("--stop", "TERM", "app").first)
        assertEquals("the daemon itself ended", listOf("101 55", "102 55"), phone.left())
        assertEquals(113, phone.run("--gone", "app").first)
        assertEquals(0, phone.run("--stop", "KILL", "app").first)
        assertEquals(emptyList<String>(), phone.left())
    }

    @Test fun aReusedNamespaceNumberIsNeverSignalled() {
        val phone = FakePhone()
        // The daemon and its watcher are gone; an ordinary app got the same inode.
        phone.processes("900 55")
        phone.pidFile("app").writeText("100 55 102\n")
        phone.pidFile("old").writeText("100 55\n")
        phone.pidFile("odd").writeText("900 55 1;2\n")
        assertEquals(0, phone.run("--gone").first)
        assertEquals(0, phone.run("--stop", "KILL", "app", "old", "odd").first)
        assertEquals(listOf("900 55"), phone.left())
        assertEquals(emptyList<String>(), phone.kills())
    }
}
