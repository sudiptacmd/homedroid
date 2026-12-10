package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SupervisorCoreTest {
    private fun spec(
        name: String,
        cmd: List<String> = listOf("/bin/$name"),
        env: Map<String, String> = emptyMap(),
        workdir: File? = null,
    ) = Spec(name, cmd, env, workdir)

    @Test fun identicalSpecsAreANoop() {
        val current = listOf(spec("sshd"), spec("caddy"), spec("jellyfin"))
        val desired = listOf(spec("sshd"), spec("caddy"), spec("jellyfin"))

        val plan = SupervisorCore.plan(current, desired)
        assertTrue(plan.isEmpty)
        assertEquals(emptyList<String>(), plan.toStop)
        assertEquals(emptyList<Spec>(), plan.toStart)
        assertEquals(listOf("sshd", "caddy", "jellyfin"), plan.unchanged)
    }

    @Test fun orderOnlyChangeDoesNotRestartAnything() {
        val current = listOf(spec("sshd"), spec("caddy"), spec("jellyfin"))
        val desired = listOf(spec("jellyfin"), spec("sshd"), spec("caddy"))

        val plan = SupervisorCore.plan(current, desired)
        assertTrue(plan.isEmpty)
        assertEquals(listOf("sshd", "caddy", "jellyfin"), plan.unchanged)
    }

    @Test fun addsSingleAndMultiServiceAppsWithoutTouchingRunningServices() {
        val current = listOf(spec("sshd"), spec("caddy"))
        val immich = listOf(spec("immich-postgres"), spec("immich-valkey"), spec("immich-server"))
        val desired = current + spec("jellyfin") + immich

        val plan = SupervisorCore.plan(current, desired)
        assertFalse(plan.isEmpty)
        assertEquals(emptyList<String>(), plan.toStop)
        assertEquals(listOf(spec("jellyfin")) + immich, plan.toStart)
        assertEquals(listOf("sshd", "caddy"), plan.unchanged)
    }

    @Test fun removesSingleAndMultiServiceAppsWithoutTouchingUnrelatedServices() {
        val immich = listOf(spec("immich-postgres"), spec("immich-valkey"), spec("immich-server"))
        val current = listOf(spec("sshd"), spec("caddy"), spec("jellyfin")) + immich
        val desired = listOf(spec("sshd"), spec("caddy"))

        val plan = SupervisorCore.plan(current, desired)
        assertEquals(listOf("jellyfin", "immich-postgres", "immich-valkey", "immich-server"), plan.toStop)
        assertEquals(emptyList<Spec>(), plan.toStart)
        assertEquals(listOf("sshd", "caddy"), plan.unchanged)
    }

    @Test fun restartsOnlyDaemonsWhoseCommandEnvOrWorkdirChanged() {
        val current = listOf(
            spec("sshd", listOf("sshd", "-listen", ":2222")),
            spec("caddy", listOf("caddy", "run")),
            spec("ai-llama", listOf("llama-server"), env = mapOf("THREADS" to "4"), workdir = File("/data/llama")),
            spec("jellyfin", listOf("jellyfin")),
        )
        val desired = listOf(
            spec("sshd", listOf("sshd", "-listen", ":2223")), // command changed
            spec("caddy", listOf("caddy", "run")),
            spec("ai-llama", listOf("llama-server"), env = mapOf("THREADS" to "6"), workdir = File("/data/llama")), // env changed
            spec("jellyfin", listOf("jellyfin")),
        )

        val plan = SupervisorCore.plan(current, desired)
        assertEquals(listOf("sshd", "ai-llama"), plan.toStop)
        assertEquals(
            listOf(
                spec("sshd", listOf("sshd", "-listen", ":2223")),
                spec("ai-llama", listOf("llama-server"), env = mapOf("THREADS" to "6"), workdir = File("/data/llama")),
            ),
            plan.toStart,
        )
        assertEquals(listOf("caddy", "jellyfin"), plan.unchanged)

        // Workdir-only change also restarts just that daemon.
        val workdirPlan = SupervisorCore.plan(
            listOf(spec("ai-llama", workdir = File("/a")), spec("sshd")),
            listOf(spec("ai-llama", workdir = File("/b")), spec("sshd")),
        )
        assertEquals(listOf("ai-llama"), workdirPlan.toStop)
        assertEquals(listOf(spec("ai-llama", workdir = File("/b"))), workdirPlan.toStart)
        assertEquals(listOf("sshd"), workdirPlan.unchanged)
    }

    @Test fun sharedStorageChangeRestartsOnlySharingGroup() {
        val current = listOf(
            spec("sshd"),
            spec("jellyfin", listOf("proot", "-b", "/old/media:/media", "jellyfin")),
            spec("qbittorrent", listOf("proot", "-b", "/old/media:/downloads", "qbittorrent")),
            spec("syncthing", listOf("proot", "-b", "/sync:/sync", "syncthing")),
        )
        val desired = listOf(
            spec("sshd"),
            spec("jellyfin", listOf("proot", "-b", "/mnt/sd/media:/media", "jellyfin")),
            spec("qbittorrent", listOf("proot", "-b", "/mnt/sd/media:/downloads", "qbittorrent")),
            spec("syncthing", listOf("proot", "-b", "/sync:/sync", "syncthing")),
        )

        val plan = SupervisorCore.plan(current, desired)
        assertEquals(listOf("jellyfin", "qbittorrent"), plan.toStop)
        assertEquals(
            listOf(
                spec("jellyfin", listOf("proot", "-b", "/mnt/sd/media:/media", "jellyfin")),
                spec("qbittorrent", listOf("proot", "-b", "/mnt/sd/media:/downloads", "qbittorrent")),
            ),
            plan.toStart,
        )
        assertEquals(listOf("sshd", "syncthing"), plan.unchanged)
    }

    @Test fun forceRestartBehaviorAcrossRunningAbsentAndNewDaemons() {
        val current = listOf(spec("sshd"), spec("tailscaled"), spec("jellyfin"))
        val desired = listOf(spec("sshd"), spec("tailscaled"), spec("n8n-server"))

        val plan = SupervisorCore.plan(
            running = current,
            desired = desired,
            forceRestart = setOf("tailscaled", "jellyfin", "missing", "n8n-server"),
        )
        // tailscaled stays in desired -> stopped & started once; jellyfin removed -> stopped only;
        // missing absent everywhere -> ignored; n8n-server newly added -> started once, never duplicated.
        assertEquals(listOf("tailscaled", "jellyfin"), plan.toStop)
        assertEquals(listOf(spec("tailscaled"), spec("n8n-server")), plan.toStart)
        assertEquals(listOf("sshd"), plan.unchanged)
    }

    @Test fun duplicateDesiredNamesKeepLastEntry() {
        val current = listOf(spec("sshd"))
        val desired = listOf(
            spec("sshd"),
            spec("caddy", listOf("caddy", "--first")),
            spec("caddy", listOf("caddy", "--second")),
        )

        val plan = SupervisorCore.plan(current, desired)
        assertEquals(emptyList<String>(), plan.toStop)
        assertEquals(listOf(spec("caddy", listOf("caddy", "--second"))), plan.toStart)
        assertEquals(listOf("sshd"), plan.unchanged)
    }

    @Test fun updateRestartGroupExcludesSiblingApkAppsWhenNoApkUpgraded() {
        val installed = listOf(
            SupervisorCore.AppGroupInfo("jellyfin", listOf("jellyfin"), "apk"),
            SupervisorCore.AppGroupInfo("immich", listOf("immich-postgres", "immich-valkey", "immich-server"), "oci"),
            SupervisorCore.AppGroupInfo("radarr", listOf("radarr"), "stamp"),
            SupervisorCore.AppGroupInfo("homeassistant", listOf("homeassistant"), "pypi"),
        )

        val group = SupervisorCore.updateRestartGroup(
            installedApps = installed,
            targetAppIds = setOf("immich", "radarr"),
            apkUpgraded = false,
        )
        assertEquals(listOf("immich", "radarr"), group.appIds)
        assertEquals(listOf("immich-postgres", "immich-valkey", "immich-server", "radarr"), group.serviceNames)
    }

    @Test fun updateRestartGroupIncludesSiblingApkAppsOnApkUpgrade() {
        val installed = listOf(
            SupervisorCore.AppGroupInfo("jellyfin", listOf("jellyfin"), "apk"),
            SupervisorCore.AppGroupInfo("syncthing", listOf("syncthing"), "apk"),
            SupervisorCore.AppGroupInfo("immich", listOf("immich-postgres", "immich-valkey", "immich-server"), "oci"),
            SupervisorCore.AppGroupInfo("seerr", listOf("seerr-server", "seerr-link"), "oci"),
            SupervisorCore.AppGroupInfo("radarr", listOf("radarr"), "stamp"),
            SupervisorCore.AppGroupInfo("homeassistant", listOf("homeassistant"), "pypi"),
            SupervisorCore.AppGroupInfo("minecraft", listOf("minecraft"), "manual"),
        )

        val group = SupervisorCore.updateRestartGroup(
            installedApps = installed,
            targetAppIds = setOf("jellyfin", "seerr", "not-installed"),
            apkUpgraded = true,
        )
        // Targets (jellyfin, seerr) + sibling apk app (syncthing), excluding oci/stamp/pypi/manual & non-installed ids.
        assertEquals(listOf("jellyfin", "syncthing", "seerr"), group.appIds)
        assertEquals(listOf("jellyfin", "syncthing", "seerr-server", "seerr-link"), group.serviceNames)
    }

    @Test fun updateRestartGroupHandlesEmptyTargets() {
        val installed = listOf(
            SupervisorCore.AppGroupInfo("jellyfin", listOf("jellyfin"), "apk"),
        )
        assertEquals(
            SupervisorCore.RestartGroup(emptyList(), emptyList()),
            SupervisorCore.updateRestartGroup(installed, emptySet(), apkUpgraded = false),
        )
        assertEquals(
            SupervisorCore.RestartGroup(emptyList(), emptyList()),
            SupervisorCore.updateRestartGroup(installed, emptySet(), apkUpgraded = true),
        )
    }

    @Test fun aggregateAppStateWaitsUntilAllDaemonsRemoved() {
        assertEquals("stopped", SupervisorCore.aggregateAppState(emptyList()))
        assertEquals("stopped", SupervisorCore.aggregateAppState(listOf(null)))
        assertEquals("stopped", SupervisorCore.aggregateAppState(listOf(null, null, null)))

        // Any tracked daemon in "stopped" (halt in progress) or partial presence reports "stopping".
        assertEquals("stopping", SupervisorCore.aggregateAppState(listOf("stopped")))
        assertEquals("stopping", SupervisorCore.aggregateAppState(listOf("running", "stopped", "running")))
        assertEquals("stopping", SupervisorCore.aggregateAppState(listOf("stopped", "stopped")))
        assertEquals("stopping", SupervisorCore.aggregateAppState(listOf("backoff", "stopped")))
        assertEquals("stopping", SupervisorCore.aggregateAppState(listOf("running", null)))

        // Active health ordering when all daemons are present: running < starting < backoff.
        assertEquals("running", SupervisorCore.aggregateAppState(listOf("running", "running")))
        assertEquals("starting", SupervisorCore.aggregateAppState(listOf("running", "starting")))
        assertEquals("backoff", SupervisorCore.aggregateAppState(listOf("running", "starting", "backoff")))
    }
}
