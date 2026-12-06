package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MinecraftCoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun freshInstallDefaultsAreReturnedWhenFilesAreMissing() {
        val s = MinecraftCore.state(tmp.root)
        assertFalse(s.eula)
        assertNull(s.version)
        assertEquals(25, s.javaMajor)
        assertFalse(s.hasWorld)
        assertEquals(1024, s.memoryMb)
        assertEquals(5, s.players)
        assertTrue(s.onlineMode)
        assertNull(s.motd)
    }

    @Test
    fun eulaReadsCrLfAndApplyPreservesPropertiesCommentsAndCustomDir() {
        val root = tmp.newFolder("alpine")
        val customStorage = tmp.newFolder("external-mc")
        File(root, "opt/homedroid-paper").apply {
            mkdirs()
            File(this, ".version").writeText("1.21.11-123\n")
            File(this, ".java").writeText("21\n")
        }
        File(customStorage, "world").mkdirs()
        File(customStorage, "eula.txt").writeText("# comment\r\neula=true\r\n")
        File(customStorage, "server.properties").writeText(
            "# header\nmotd=Old world\nmax-players=5\nonline-mode=true\npvp=false\n"
        )

        val before = MinecraftCore.state(root, customStorage.absolutePath)
        assertTrue(before.eula)
        assertTrue(before.hasWorld)
        assertEquals("1.21.11-123", before.version)
        assertEquals(21, before.javaMajor)
        assertEquals("Old world", before.motd)

        val after = MinecraftCore.apply(
            root,
            customStorage.absolutePath,
            memoryMb = 1536,
            players = 12,
            onlineMode = false,
            motd = "  Pocket   World \n ",
        )
        assertEquals(1536, after.memoryMb)
        assertEquals(12, after.players)
        assertFalse(after.onlineMode)
        assertEquals("Pocket   World", after.motd)
        val props = File(customStorage, "server.properties").readText()
        assertTrue(props.contains("# header\n"))
        assertTrue(props.contains("pvp=false\n"))
        assertFalse(File(root, "srv/minecraft/server.properties").exists())
    }

    @Test
    fun firstApplySeedsPhoneSafePropertyDefaults() {
        val s = MinecraftCore.apply(
            tmp.root,
            acceptEula = true,
            memoryMb = 1536,
            players = 8,
            onlineMode = false,
            motd = "LAN world",
        )
        assertTrue(s.eula)
        val props = File(MinecraftCore.dir(tmp.root), "server.properties").readText()
        assertTrue(props.contains("view-distance=6\n"))
        assertTrue(props.contains("simulation-distance=4\n"))
        assertTrue(props.contains("enable-rcon=false\n"))
        assertTrue(props.contains("max-players=8\n"))
        assertTrue(props.contains("online-mode=false\n"))
        assertTrue(props.contains("motd=LAN world\n"))
    }

    @Test
    fun memoryIsClampedAndInvalidSettingsThrow() {
        val dir = MinecraftCore.dir(tmp.root).apply { mkdirs() }
        File(dir, "homedroid.txt").writeText("xmx-mb=9999\n")
        assertEquals(2048, MinecraftCore.state(tmp.root).memoryMb)
        File(dir, "homedroid.txt").writeText("xmx-mb=128\n")
        assertEquals(512, MinecraftCore.state(tmp.root).memoryMb)

        assertThrowsIllegal { MinecraftCore.apply(tmp.root, memoryMb = 256) }
        assertThrowsIllegal { MinecraftCore.apply(tmp.root, players = 101) }
        assertThrowsIllegal { MinecraftCore.apply(tmp.root, motd = "a".repeat(60)) }
        assertThrowsIllegal { MinecraftCore.parsePatch(JSONObject("""{"memoryMb": "1024"}""")) }
        assertThrowsIllegal { MinecraftCore.parsePatch(JSONObject("""{"players": 5.5}""")) }
        assertThrowsIllegal { MinecraftCore.parsePatch(JSONObject("""{"acceptEula": "true"}""")) }
        assertThrowsIllegal { MinecraftCore.parsePatch(JSONObject("""{"motd": 123}""")) }
    }

    @Test
    fun parsesFillV3VersionsFiltersRcsAndLegacyAndSortsNewestFirst() {
        val json = """
            {
              "versions": {
                "26.3": ["26.3", "26.3-rc-3"],
                "1.21": ["1.21.11", "1.21.4", "1.21.1"],
                "1.17": ["1.17.1"],
                "1.16": ["1.16.5"],
                "1.12": ["1.12.2"]
              }
            }
        """.trimIndent()
        assertEquals(
            listOf("26.3", "1.21.11", "1.21.4", "1.21.1", "1.17.1"),
            MinecraftCore.parseProjectVersions(json),
        )
        assertTrue(MinecraftCore.isDowngrade("26.3-273", "1.21.11"))
        assertFalse(MinecraftCore.isDowngrade("1.21.4-232", "1.21.11"))
        assertFalse(MinecraftCore.isDowngrade("1.21.4-232", "1.21.4"))
        assertEquals("1.21.4", MinecraftCore.minecraftVersion("1.21.4-232"))
    }

    @Test
    fun mapsJavaMinimumToAlpineOpenJdkPackages() {
        assertEquals(17 to "openjdk17-jre-headless", MinecraftCore.javaPackageForMinimum(16))
        assertEquals(17 to "openjdk17-jre-headless", MinecraftCore.javaPackageForMinimum(17))
        assertEquals(21 to "openjdk21-jre-headless", MinecraftCore.javaPackageForMinimum(21))
        assertEquals(25 to "openjdk25-jre-headless", MinecraftCore.javaPackageForMinimum(25))
        assertThrowsIllegal { MinecraftCore.javaPackageForMinimum(29) }
    }

    @Test
    fun parsesFillV3BuildValidatesChecksumAndGeneratesInstallScript() {
        val verJson = """{"version":{"id":"1.21.4","java":{"version":{"minimum":21}}}}"""
        val sum = "5ee4f542f628a14c644410b08c94ea42e772ef4d29fe92973636b6813d4eaffc"
        val buildJson = """
            {
              "id": 232,
              "downloads": {
                "server:default": {
                  "url": "https://fill-data.papermc.io/v1/objects/$sum/paper-1.21.4-232.jar",
                  "checksums": {"sha256": "$sum"}
                }
              }
            }
        """.trimIndent()
        val minJava = MinecraftCore.parseVersionJavaMinimum(verJson)
        val build = MinecraftCore.parseBuild("1.21.4", minJava, buildJson)
        assertEquals("1.21.4-232", build.stamp)
        assertEquals(21, build.javaMajor)
        assertEquals("openjdk21-jre-headless", build.javaPackage)
        val script = MinecraftCore.installBuildScript(build)
        assertTrue(script.contains("apk add --no-cache openjdk21-jre-headless ca-certificates"))
        assertTrue(script.contains("sha256sum -c -"))
        assertTrue(script.contains("printf '%s' '1.21.4-232' > \"${'$'}dir/.version.new\""))
        assertTrue(script.contains("printf '%s' '21' > \"${'$'}dir/.java.new\""))

        // Rejects mismatched host, invalid checksum, or unsupported version request.
        val badUrl = buildJson.replace("fill-data.papermc.io", "evil.example")
        assertThrowsIllegal { MinecraftCore.parseBuild("1.21.4", 21, badUrl) }
        assertThrowsIllegal { MinecraftCore.parseVersionRequest(JSONObject("""{"version":"1.16.5"}""")) }
        assertThrowsIllegal { MinecraftCore.parseVersionRequest(JSONObject("""{"version":"26.3-rc-3"}""")) }
    }

    private fun assertThrowsIllegal(block: () -> Unit) {
        val caught = try {
            block(); false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected IllegalArgumentException", caught)
    }
}
