package dev.homedroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppUpdatesCoreTest {
    @get:Rule val tmp = TemporaryFolder()
    @Test fun parsesMediaStackBuildsAndMapsArches() {
        assertEquals("aarch64", AppUpdatesCore.alpineArchFor("arm64"))
        assertEquals("armv7", AppUpdatesCore.alpineArchFor("arm"))
        assertEquals("x86_64", AppUpdatesCore.alpineArchFor("x86_64"))
        assertNull(AppUpdatesCore.alpineArchFor("riscv64"))

        val script = """
            build() {
              prowlarr/aarch64) v=3.1.0.5799; echo "https://github.com/Prowlarr/Prowlarr/releases/download/v${'$'}v/Prowlarr.master.${'$'}v.linux-musl-core-arm64.tar.gz 39b4c106ea0540204954f1f61570635b17c151009de679ef76a4ee1e718d3aec" ;;
              sonarr/x86_64)    v=5.0.0.3041; echo "https://github.com/Sonarr/Sonarr/releases/download/v${'$'}v/Sonarr.develop.${'$'}v.linux-musl-x64.tar.gz b408c83f3aa33c8616fe0ac9c479ac6036b6928d54d381c19cf4fd57158834d3" ;;
            }
        """.trimIndent()
        val targets = AppUpdatesCore.parseMediaStackTargets(script)
        assertEquals("3.1.0.5799", targets["prowlarr" to "aarch64"]?.version)
        assertEquals("b408c83f3aa33c8616fe0ac9c479ac6036b6928d54d381c19cf4fd57158834d3", targets["sonarr" to "x86_64"]?.sha256)
    }

    @Test fun stampChecksMatchMismatchAndMissing() {
        val sum = "39b4c106ea0540204954f1f61570635b17c151009de679ef76a4ee1e718d3aec"
        val cur = AppUpdatesCore.checkStamp("$sum\n", sum, "3.1.0.5799", 100)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, cur.status)
        assertEquals("3.1.0.5799", cur.installedVersion)
        assertEquals("3.1.0.5799", cur.availableVersion)
        assertFalse(cur.eligible)

        val oldSum = "0".repeat(64)
        val out = AppUpdatesCore.checkStamp(oldSum, sum, "3.1.0.5799", 100)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, out.status)
        assertNull(out.installedVersion)
        assertEquals("3.1.0.5799", out.availableVersion)
        assertTrue(out.eligible)

        val stCur = AppUpdatesCore.checkStamp("1.2.0/2.0.0", "1.2.0/2.0.0", nowSec = 100)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, stCur.status)
        assertEquals("1.2.0", stCur.installedVersion)

        val stOut = AppUpdatesCore.checkStamp("1.1.0/1.9.0", "1.2.0/2.0.0", nowSec = 100)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, stOut.status)
        assertEquals("1.1.0", stOut.installedVersion)
        assertEquals("1.2.0", stOut.availableVersion)

        val missing = AppUpdatesCore.checkStamp(null, sum, "3.1.0.5799", 100)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, missing.status)
    }

    @Test fun ociChecksCurrentOutdatedAndLegacyUnknown() {
        val expected = mapOf(
            "server" to "ghcr.io/immich-app/immich-server:v3.2.4",
            "postgres" to "ghcr.io/immich-app/postgres:14-vectorchord0.4.3-pgvectors0.2.0",
        )
        val current = AppUpdatesCore.checkOci(expected, expected, 50)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, current.status)
        assertEquals("v3.2.4", current.installedVersion)

        val partialLegacy = AppUpdatesCore.checkOci(expected, mapOf("server" to expected["server"], "postgres" to null), 50)
        assertEquals(AppUpdatesCore.STATUS_UNKNOWN, partialLegacy.status)

        val outdated = AppUpdatesCore.checkOci(
            expected,
            mapOf("server" to "ghcr.io/immich-app/immich-server:v3.2.0", "postgres" to null),
            50,
        )
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, outdated.status)
        assertEquals("v3.2.0", outdated.installedVersion)
        assertEquals("v3.2.4", outdated.availableVersion)
    }

    @Test fun ociRemoteChecksTagEditsAndMovingDigestChanges() {
        val expected = mapOf("server" to "traefik/whoami:latest")
        val d1 = "sha256:111111111111aaaa"
        val d2 = "sha256:222222222222bbbb"

        val current = AppUpdatesCore.checkOciRemote(expected, expected, mapOf("server" to d1), mapOf("server" to d1), 90)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, current.status)
        assertEquals("latest", current.installedVersion)

        val digestChanged = AppUpdatesCore.checkOciRemote(expected, expected, mapOf("server" to d1), mapOf("server" to d2), 90)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, digestChanged.status)
        assertEquals("latest (111111111111)", digestChanged.installedVersion)
        assertEquals("latest (222222222222)", digestChanged.availableVersion)

        val refEdited = AppUpdatesCore.checkOciRemote(
            mapOf("server" to "traefik/whoami:v1.10.3"),
            mapOf("server" to "traefik/whoami:v1.10.1"),
            mapOf("server" to d1),
            mapOf("server" to d1),
            90,
        )
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, refEdited.status)
        assertEquals("v1.10.1", refEdited.installedVersion)
        assertEquals("v1.10.3", refEdited.availableVersion)
    }

    @Test fun apkParsingHandlesHyphenatedPackagesAndVersions() {
        val db = """
            C:Q1abc=
            P:jellyfin
            V:10.10.6-r0

            P:jellyfin-web
            V:10.10.6-r0

            P:qbittorrent-nox
            V:5.0.4-r1

            P:adguardhome
            V:0.107.56-r0
        """.trimIndent()
        val installed = AppUpdatesCore.parseApkInstalled(db)
        assertEquals("5.0.4-r1", installed["qbittorrent-nox"])

        val apkVersionOut = """
            Installed:                                Available:
            jellyfin-web-10.10.6-r0                   < 10.10.7-r0
            qbittorrent-nox-5.0.4-r1                  < 5.1.0-r0
        """.trimIndent()
        val upgradable = AppUpdatesCore.parseApkUpgradable(apkVersionOut, installed)
        assertEquals("10.10.7-r0", upgradable["jellyfin-web"])
        assertEquals("5.1.0-r0", upgradable["qbittorrent-nox"])

        val jf = AppUpdatesCore.checkApk(listOf("jellyfin", "jellyfin-web"), installed, upgradable, 77)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, jf.status)
        assertEquals("10.10.6-r0", jf.installedVersion)
        assertEquals("10.10.7-r0", jf.availableVersion)

        val ag = AppUpdatesCore.checkApk(listOf("adguardhome"), installed, upgradable, 77)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, ag.status)
        assertEquals("0.107.56-r0", ag.installedVersion)

        val missingDependency = AppUpdatesCore.checkApk(listOf("jellyfin", "font-dejavu"), installed, emptyMap(), 77)
        assertEquals(AppUpdatesCore.STATUS_UNKNOWN, missingDependency.status)
        assertEquals(installed["jellyfin"], missingDependency.installedVersion)
    }

    @Test fun pypiRespectsRequiresPythonAndSkipsPreReleasesAndYanked() {
        assertTrue(AppUpdatesCore.matchesDistInfoDir("homeassistant-2026.10.4.dist-info", "homeassistant"))
        assertTrue(AppUpdatesCore.matchesDistInfoDir("home_assistant-2026.10.4.dist-info", "home-assistant"))
        assertFalse(AppUpdatesCore.matchesDistInfoDir("homeassistant_frontend-2026.10.4.dist-info", "homeassistant"))
        assertFalse(AppUpdatesCore.matchesDistInfoDir("homeassistant-2026.10.4", "homeassistant"))
        assertEquals("2026.10.4", AppUpdatesCore.parseDistInfoVersion("Metadata-Version: 2.1\nName: homeassistant\nVersion: 2026.10.4\n\nVersion: ignored"))
        assertEquals("3.12.9", AppUpdatesCore.parsePyvenvPython("home = /usr/bin\nversion_info = 3.12.9\n"))

        val json = """
            {
              "info": { "version": "2026.12.0", "requires_python": ">=3.13", "yanked": false },
              "releases": {
                "2026.10.4": [ { "requires_python": ">=3.12", "yanked": false } ],
                "2026.11.2": [ { "requires_python": ">=3.12,<3.14", "yanked": false } ],
                "2026.11.3b0": [ { "requires_python": ">=3.12", "yanked": false } ],
                "2026.11.4": [ { "requires_python": ">=3.12", "yanked": true } ],
                "2026.12.0": [ { "requires_python": ">=3.13", "yanked": false } ]
              }
            }
        """.trimIndent()
        val out = AppUpdatesCore.checkPypi("2026.10.4", json, "3.12.9", 88)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, out.status)
        assertEquals("2026.10.4", out.installedVersion)
        assertEquals("2026.11.2", out.availableVersion)

        val cur = AppUpdatesCore.checkPypi("2026.11.2", json, "3.12.9", 88)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, cur.status)

        val py313 = AppUpdatesCore.checkPypi("2026.11.2", json, "3.13.1", 88)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, py313.status)
        assertEquals("2026.12.0", py313.availableVersion)

        assertTrue(AppUpdatesCore.pythonSatisfies("3.12.10", "~=3.12.1,!=3.12.0"))
        assertFalse(AppUpdatesCore.pythonSatisfies("3.12.0", "~=3.12.1,!=3.12.0"))
        assertTrue(AppUpdatesCore.pythonSatisfies("3.12.9", "==3.12.*"))
    }

    @Test fun updateAllSelectionAndBatchSummary() {
        assertEquals(
            listOf("jellyfin", "seerr"),
            AppUpdatesCore.selectUpdateAllIds(listOf("jellyfin", "seerr"), null),
        )
        assertEquals(
            listOf("seerr"),
            AppUpdatesCore.selectUpdateAllIds(listOf("jellyfin", "seerr"), setOf("seerr", "qbittorrent")),
        )
        assertEquals(
            emptyList<String>(),
            AppUpdatesCore.selectUpdateAllIds(listOf("jellyfin", "seerr"), setOf("homeassistant")),
        )
        assertNull(AppUpdatesCore.formatBatchSummary(2, listOf("Jellyfin", "Seerr"), emptyList()))
        assertEquals(
            "Updated 1 of 2 apps; failed: Home Assistant (timeout)",
            AppUpdatesCore.formatBatchSummary(2, listOf("Jellyfin"), listOf("Home Assistant" to "timeout")),
        )
    }

    @Test fun guestFileGuardsTraversalAndReadsVenvMetadata() {
        val alpine = tmp.newFolder("alpine")
        assertEquals(File(alpine, "opt/homeassistant"), AppUpdatesCore.guestFile(alpine, "/opt/homeassistant"))
        assertEquals(File(alpine, "var/lib/x"), AppUpdatesCore.guestFile(alpine, "var/lib/x"))
        assertNull(AppUpdatesCore.guestFile(alpine, null))
        assertNull(AppUpdatesCore.guestFile(alpine, "/"))
        assertNull(AppUpdatesCore.guestFile(alpine, "/opt/../etc/passwd"))
        assertNull(AppUpdatesCore.guestFile(alpine, "/opt/./homeassistant"))

        // Missing venv returns null pair.
        assertEquals(null to null, AppUpdatesCore.readPypiInstalled(alpine, "/opt/homeassistant", "homeassistant"))

        // Venv with pyvenv.cfg (version_info) and multiple dist-info dirs.
        val site = File(alpine, "opt/homeassistant/lib/python3.12/site-packages").apply { mkdirs() }
        File(alpine, "opt/homeassistant/pyvenv.cfg").writeText("home = /usr/bin\nversion_info = 3.12.9\n")
        File(site, "homeassistant_frontend-20261001.0.dist-info").apply { mkdirs() }
            .let { File(it, "METADATA").writeText("Name: homeassistant-frontend\nVersion: 20261001.0\n") }
        File(site, "homeassistant-2026.10.4.dist-info").apply { mkdirs() }
            .let { File(it, "METADATA").writeText("Metadata-Version: 2.1\nName: homeassistant\nVersion: 2026.10.4\n") }

        assertEquals("2026.10.4" to "3.12.9", AppUpdatesCore.readPypiInstalled(alpine, "/opt/homeassistant", "homeassistant"))

        // Fallback to version= and lib/pythonX.Y directory name when pyvenv.cfg lacks version_info.
        File(alpine, "opt/homeassistant/pyvenv.cfg").writeText("home = /usr/bin\nversion = 3.12.8\n")
        assertEquals("2026.10.4" to "3.12.8", AppUpdatesCore.readPypiInstalled(alpine, "/opt/homeassistant", "homeassistant"))

        File(alpine, "opt/homeassistant/pyvenv.cfg").delete()
        assertEquals("2026.10.4" to "3.12", AppUpdatesCore.readPypiInstalled(alpine, "/opt/homeassistant", "homeassistant"))
    }

    @Test fun npmDriverReadsInstalledAndComparesRegistryVersion() {
        val alpine = tmp.newFolder("alpine-npm")
        val pkgDir = File(alpine, "usr/local/lib/node_modules/openmausbot").apply { mkdirs() }
        File(pkgDir, "package.json").writeText("""{"name":"openmausbot","version":"0.1.211"}""")
        assertEquals("0.1.211", AppUpdatesCore.readNpmInstalled(alpine, "openmausbot"))
        assertNull(AppUpdatesCore.readNpmInstalled(alpine, "missing-pkg"))
        assertNull(AppUpdatesCore.readNpmInstalled(alpine, "../escape"))

        val current = AppUpdatesCore.checkNpm("0.1.211", """{"version":"0.1.211"}""", nowSec = 100L)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, current.status)
        assertEquals("0.1.211", current.installedVersion)
        assertEquals("0.1.211", current.availableVersion)

        val outdated = AppUpdatesCore.checkNpm("0.1.210", """{"version":"0.1.211"}""", nowSec = 100L)
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, outdated.status)
        assertEquals("0.1.210", outdated.installedVersion)
        assertEquals("0.1.211", outdated.availableVersion)

        val unknown = AppUpdatesCore.checkNpm(null, """{"version":"0.1.211"}""", nowSec = 100L)
        assertEquals(AppUpdatesCore.STATUS_UNKNOWN, unknown.status)
    }

    @Test fun failedTargetBranchCheckNeverReportsCurrent() {
        val current = AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_CURRENT, "1.0-r0", "1.0-r0", checkedAt = 5L)
        val checked = AppUpdatesCore.unverifiedBranch(current, "fetch failed")
        assertEquals(AppUpdatesCore.STATUS_ERROR, checked.status)
        assertEquals("1.0-r0", checked.installedVersion)
        assertNull(checked.availableVersion)
        assertEquals("fetch failed", checked.error)
        val outdated = AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_OUTDATED, "1.0-r0", "1.1-r0", checkedAt = 5L)
        assertEquals(outdated, AppUpdatesCore.unverifiedBranch(outdated, "fetch failed"))
    }

    @Test fun invalidationOutdatesEarlierCheckTokens() {
        val gen = AppUpdatesCore.CheckGenerations()
        val a = gen.token("a")
        val b = gen.token("b")
        gen.invalidate("a")
        assertNotEquals(a, gen.token("a"))
        assertEquals(b, gen.token("b"))
        gen.invalidate(null)
        assertNotEquals(b, gen.token("b"))
        assertEquals(gen.token("c"), gen.token("c"))
    }

    @Test fun severalNpmPackagesAreCurrentOnlyWhenAllAreVerified() {
        val current = AppUpdatesCore.checkNpm("1.0.0", """{"version":"1.0.0"}""", nowSec = 1L)
        val outdated = AppUpdatesCore.checkNpm("2.0.0", """{"version":"2.1.0"}""", nowSec = 1L)
        val unknown = AppUpdatesCore.checkNpm(null, """{"version":"2.1.0"}""", nowSec = 1L)
        val error = AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_ERROR, "3.0.0", error = "offline")
        assertEquals(current, AppUpdatesCore.combineNpm(listOf(current, current)))
        assertEquals(outdated, AppUpdatesCore.combineNpm(listOf(current, error, outdated)))
        assertEquals(error, AppUpdatesCore.combineNpm(listOf(current, unknown, error)))
        assertEquals(unknown, AppUpdatesCore.combineNpm(listOf(current, unknown)))
    }

    @Test fun localEvaluationsSerializeIdenticallyAcrossPolls() {
        val images = mapOf("server" to "docker.io/library/nginx:1.27.0")
        val oci = { AppUpdatesCore.checkOci(images, images).toJson().toString() }
        val stamp = { AppUpdatesCore.checkStamp("v1", "v1").toJson().toString() }

        assertEquals(0L, AppUpdatesCore.checkOci(images, images).checkedAt)
        assertEquals(0L, AppUpdatesCore.checkStamp("v1", "v1").checkedAt)
        assertEquals(oci(), oci())
        assertEquals(stamp(), stamp())
    }
}
