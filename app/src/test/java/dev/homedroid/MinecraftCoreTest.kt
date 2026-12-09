package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class MinecraftCoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The four ZIP magic bytes every real `.jar` starts with. */
    private val JAR_HEADER = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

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

    @Test
    fun savePluginStoresAJarAndReplacesTheDisabledCopy() {
        val jar = JAR_HEADER + byteArrayOf(1, 2, 3, 4)
        val saved = MinecraftCore.savePlugin(
            tmp.root, filename = "EssentialsX.jar", stream = ByteArrayInputStream(jar), contentLength = jar.size.toLong(),
        )
        assertEquals("EssentialsX.jar", saved.name)
        assertTrue(saved.enabled)
        assertEquals(jar.size.toLong(), saved.sizeBytes)
        val plugins = File(MinecraftCore.dir(tmp.root), "plugins")
        assertTrue(File(plugins, "EssentialsX.jar").isFile)
        assertEquals(jar.size.toLong(), File(plugins, "EssentialsX.jar").length())
        assertEquals(listOf("EssentialsX.jar" to true), MinecraftCore.listPlugins(tmp.root).map { it.name to it.enabled })

        // Replacing a jar that was turned off brings it back enabled and keeps no disabled copy.
        MinecraftCore.togglePlugin(tmp.root, name = "EssentialsX.jar", enabled = false)
        assertTrue(File(plugins, "EssentialsX.jar.disabled").isFile)
        val replaced = MinecraftCore.savePlugin(
            tmp.root, filename = "EssentialsX.jar", stream = ByteArrayInputStream(jar), contentLength = jar.size.toLong(),
        )
        assertTrue(replaced.enabled)
        assertTrue(File(plugins, "EssentialsX.jar").isFile)
        assertFalse(File(plugins, "EssentialsX.jar.disabled").exists())
        // No temporary file is left behind either.
        assertEquals(listOf("EssentialsX.jar"), plugins.list().orEmpty().sorted())
    }

    @Test
    fun savePluginCreatesThePluginsFolderAndAcceptsACustomStorageDir() {
        val storage = tmp.newFolder("external-mc")
        val jar = JAR_HEADER + "payload".toByteArray()
        val saved = MinecraftCore.savePlugin(
            tmp.root, storage.absolutePath, "WorldEdit.jar", ByteArrayInputStream(jar), jar.size.toLong(),
        )
        assertEquals("WorldEdit.jar", saved.name)
        assertTrue(File(storage, "plugins/WorldEdit.jar").isFile)
        assertFalse(File(MinecraftCore.dir(tmp.root), "plugins/WorldEdit.jar").exists())
        assertEquals(listOf("WorldEdit.jar"), MinecraftCore.listPlugins(tmp.root, storage.absolutePath).map { it.name })
    }

    @Test
    fun savePluginRejectsUnsafeNamesInsteadOfTrimmingThem() {
        val plugins = File(MinecraftCore.dir(tmp.root), "plugins")
        for (bad in listOf("", " ", "..", "../escape.jar", "nested/evil.jar", "..\\escape.jar", "notes.txt", ".hidden.jar", "a".repeat(3) + "/x.jar")) {
            assertThrowsMessage("Plugin name must be a .jar file name") {
                MinecraftCore.savePlugin(tmp.root, filename = bad, stream = ByteArrayInputStream(JAR_HEADER))
            }
        }
        assertFalse(plugins.exists() && plugins.list().orEmpty().isNotEmpty())
        assertFalse(File(tmp.root, "escape.jar").exists())
    }

    @Test
    fun checkPluginNameAcceptsPlainJarNamesOnly() {
        assertEquals("WorldEdit-7.3.jar", MinecraftCore.checkPluginName(" WorldEdit-7.3.jar "))
        for (bad in listOf("", "../x.jar", "a/b.jar", "a\\b.jar", "Plugin.JAR", "x.zip", "My Plugin.jar")) {
            assertThrowsMessage("Plugin name must be a .jar file name") { MinecraftCore.checkPluginName(bad) }
        }
    }

    @Test
    fun resourcePackUrlRefusesBackslashes() {
        assertThrowsIllegal { MinecraftCore.apply(tmp.root, resourcePack = "https://example.com/a\\b.zip") }
    }

    @Test
    fun savePluginRejectsFilesThatAreNotJars() {
        // Empty, short and non-ZIP payloads are refused, and nothing is written.
        for (bytes in listOf(ByteArray(0), byteArrayOf(0x50, 0x4B), "not a jar".toByteArray(), byteArrayOf(0x50, 0x4B, 0x05, 0x06))) {
            assertThrowsMessage("That file isn't a plugin .jar") {
                MinecraftCore.savePlugin(tmp.root, filename = "Fake.jar", stream = ByteArrayInputStream(bytes), contentLength = bytes.size.toLong())
            }
        }
        assertTrue(MinecraftCore.listPlugins(tmp.root).isEmpty())
        val plugins = File(MinecraftCore.dir(tmp.root), "plugins")
        assertEquals(emptyList<String>(), plugins.list().orEmpty().toList())
    }

    @Test
    fun savePluginEnforcesTheSixtyFourMegabyteCapOnTheDeclaredLengthAndWhileStreaming() {
        val jar = JAR_HEADER + "payload".toByteArray()
        assertThrowsMessage("Plugins must be 64 MB or smaller") {
            MinecraftCore.savePlugin(
                tmp.root, filename = "Huge.jar", stream = ByteArrayInputStream(jar), contentLength = MinecraftCore.PLUGIN_MAX_BYTES + 1,
            )
        }
        // A body that lies about its length is stopped at the cap instead of filling the disk.
        val endless = object : InputStream() {
            private var sent = 0L
            override fun read(): Int = throw UnsupportedOperationException("read(ByteArray) only")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent > MinecraftCore.PLUGIN_MAX_BYTES) return -1
                val n = minOf(len.toLong(), MinecraftCore.PLUGIN_MAX_BYTES + 1 - sent).toInt()
                for (i in 0 until 4) if (sent + i < JAR_HEADER.size) b[off + i] = JAR_HEADER[(sent + i).toInt()]
                for (i in 4 until n) b[off + i] = 7
                sent += n
                return n
            }
        }
        assertThrowsMessage("Plugins must be 64 MB or smaller") {
            MinecraftCore.savePlugin(tmp.root, filename = "Endless.jar", stream = endless)
        }
        assertTrue(MinecraftCore.listPlugins(tmp.root).isEmpty())
        assertEquals(emptyList<String>(), File(MinecraftCore.dir(tmp.root), "plugins").list().orEmpty().toList())
    }

    @Test
    fun deletePluginRemovesEnabledAndDisabledJarsAndReportsMissingOnes() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        val plugins = File(dir, "plugins").also { it.mkdirs() }
        File(plugins, "EssentialsX.jar").writeText("jar")
        File(plugins, "WorldEdit.jar.disabled").writeText("jar")

        val enabled = MinecraftCore.deletePlugin(tmp.root, name = "EssentialsX.jar")
        assertEquals("EssentialsX.jar", enabled.name)
        assertTrue(enabled.enabled)
        assertEquals(3L, enabled.sizeBytes)
        assertFalse(File(plugins, "EssentialsX.jar").exists())

        // The disabled copy is found by its plain name too.
        val disabled = MinecraftCore.deletePlugin(tmp.root, name = "WorldEdit.jar")
        assertFalse(disabled.enabled)
        assertFalse(File(plugins, "WorldEdit.jar.disabled").exists())
        assertTrue(MinecraftCore.listPlugins(tmp.root).isEmpty())

        assertThrowsMessage("Plugin not found: Missing.jar") {
            MinecraftCore.deletePlugin(tmp.root, name = "Missing.jar")
        }
        assertThrowsMessage("Plugin not found: Missing.jar") {
            MinecraftCore.deletePlugin(MinecraftCore.dir(tmp.newFolder("bare-root")), name = "Missing.jar")
        }
    }

    @Test
    fun deletePluginRejectsTraversalAndUnsafeNames() {
        val plugins = File(MinecraftCore.dir(tmp.root), "plugins").also { it.mkdirs() }
        File(plugins, "notes.txt").writeText("not a plugin")
        File(tmp.root, "outside.jar").writeText("not a plugin")
        for (bad in listOf("", " ", "..", "../outside.jar", "nested/x.jar", "..\\outside.jar", "notes.txt", "\\outside.jar")) {
            assertThrowsMessage("Plugin name must be a .jar file name") {
                MinecraftCore.deletePlugin(tmp.root, name = bad)
            }
        }
        // Nothing was deleted by any of the refused names.
        assertTrue(File(plugins, "notes.txt").isFile)
        assertTrue(File(tmp.root, "outside.jar").isFile)
    }

    @Test
    fun parsePluginDeleteRequiresANonEmptyName() {
        assertEquals("EssentialsX.jar", MinecraftCore.parsePluginDelete(JSONObject("""{"name":"EssentialsX.jar"}""")))
        assertEquals("WorldEdit.jar", MinecraftCore.parsePluginDelete(JSONObject("""{"name":" WorldEdit.jar "}""")))
        // The route hands the name on untouched; the `.disabled` suffix belongs to deletePlugin.
        assertEquals("WorldEdit.jar.disabled", MinecraftCore.parsePluginDelete(JSONObject("""{"name":"WorldEdit.jar.disabled"}""")))
        assertThrowsMessage("name must be text") {
            MinecraftCore.parsePluginDelete(JSONObject("""{"name":42}"""))
        }
        assertThrowsMessage("name must be text") {
            MinecraftCore.parsePluginDelete(JSONObject("{}"))
        }
        assertThrowsMessage("name must be text") {
            MinecraftCore.parsePluginDelete(JSONObject("""{"name":"   "}"""))
        }
    }

    @Test
    fun resourcePackNameShowsTheFileOrHostAnActivePackPointsAt() {
        assertEquals("pack.zip", MinecraftCore.resourcePackName("https://cdn.example.com/packs/pack.zip"))
        assertEquals("My Pack.zip", MinecraftCore.resourcePackName("http://example.com/My Pack.zip"))
        assertEquals("pack.zip", MinecraftCore.resourcePackName("https://cdn.example.com/pack.zip?v=2#top"))
        assertEquals("cdn.example.com", MinecraftCore.resourcePackName("https://cdn.example.com"))
        assertEquals("cdn.example.com", MinecraftCore.resourcePackName("https://cdn.example.com/"))
        assertEquals("", MinecraftCore.resourcePackName(null))
        assertEquals("", MinecraftCore.resourcePackName("   "))
    }

    private fun assertThrowsIllegal(block: () -> Unit) {
        val caught = try {
            block(); false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected IllegalArgumentException", caught)
    }

    @Test
    fun freshStateCarriesTheBalancedContractDefaults() {
        val s = MinecraftCore.state(tmp.root)
        assertEquals(MinecraftCore.PROFILE_BALANCED, s.performanceProfile)
        assertEquals(6, s.viewDistance)
        assertEquals(4, s.simulationDistance)
        assertTrue(s.allowNether)
        assertEquals(256, s.networkCompressionThreshold)
        assertEquals(MinecraftCore.GC_PROFILE_DEFAULT, s.gcProfile)
        assertEquals(MinecraftCore.ENTITY_DENSITY_DEFAULT, s.entityDensity)
        assertNull(s.resourcePack)
        assertNull(s.resourcePackSha1)
        assertFalse(s.requireResourcePack)
        assertNull(s.resourcePackPrompt)

        val bare = MinecraftCore.State(true, null, 25, false, 1024, 5, true, null)
        assertEquals(MinecraftCore.PROFILE_BALANCED, bare.performanceProfile)
        assertEquals(6, bare.viewDistance)
        assertEquals(256, bare.networkCompressionThreshold)
        assertEquals(MinecraftCore.ENTITY_DENSITY_DEFAULT, bare.entityDensity)
        val json = bare.toJson()
        assertEquals("balanced", json.getString("performanceProfile"))
        assertEquals(6, json.getInt("viewDistance"))
        assertEquals(4, json.getInt("simulationDistance"))
        assertTrue(json.getBoolean("allowNether"))
        assertEquals(256, json.getInt("networkCompressionThreshold"))
        assertEquals("default", json.getString("gcProfile"))
        assertEquals("default", json.getString("entityDensity"))
        assertTrue(json.isNull("resourcePack"))
        assertTrue(json.isNull("resourcePackSha1"))
        assertFalse(json.getBoolean("requireResourcePack"))
        assertTrue(json.isNull("resourcePackPrompt"))
    }

    @Test
    fun presetValuesMatchTheContractTable() {
        val lowRam = MinecraftCore.presetValues(MinecraftCore.PROFILE_LOW_RAM)
        assertEquals(4, lowRam["viewDistance"])
        assertEquals(3, lowRam["simulationDistance"])
        assertEquals(false, lowRam["allowNether"])
        assertEquals(512, lowRam["networkCompressionThreshold"])
        assertEquals(MinecraftCore.GC_PROFILE_LOW_RAM_G1GC, lowRam["gcProfile"])
        assertEquals(MinecraftCore.ENTITY_DENSITY_REDUCED, lowRam["entityDensity"])
        assertEquals(6, lowRam.size)

        val balanced = MinecraftCore.presetValues(MinecraftCore.PROFILE_BALANCED)
        assertEquals(6, balanced["viewDistance"])
        assertEquals(4, balanced["simulationDistance"])
        assertEquals(true, balanced["allowNether"])
        assertEquals(256, balanced["networkCompressionThreshold"])
        assertEquals(MinecraftCore.GC_PROFILE_DEFAULT, balanced["gcProfile"])
        assertEquals(MinecraftCore.ENTITY_DENSITY_DEFAULT, balanced["entityDensity"])

        assertTrue(MinecraftCore.presetValues(MinecraftCore.PROFILE_CUSTOM).isEmpty())
        assertFalse(lowRam.containsKey("memoryMb"))
        assertFalse(lowRam.containsKey("players"))
        assertFalse(lowRam.containsKey("onlineMode"))
        assertThrowsMessage("The performance profile must be low-ram, balanced or custom") {
            MinecraftCore.presetValues("turbo")
        }
    }

    @Test
    fun lowRamPresetFillsEveryOptimizationFieldAndWritesTheServerFiles() {
        val s = MinecraftCore.apply(tmp.root, performanceProfile = MinecraftCore.PROFILE_LOW_RAM)
        assertEquals(MinecraftCore.PROFILE_LOW_RAM, s.performanceProfile)
        assertEquals(4, s.viewDistance)
        assertEquals(3, s.simulationDistance)
        assertFalse(s.allowNether)
        assertEquals(512, s.networkCompressionThreshold)
        assertEquals(MinecraftCore.GC_PROFILE_LOW_RAM_G1GC, s.gcProfile)
        assertEquals(MinecraftCore.ENTITY_DENSITY_REDUCED, s.entityDensity)

        val dir = MinecraftCore.dir(tmp.root)
        val props = File(dir, "server.properties").readText()
        assertTrue(props.contains("view-distance=4\n"))
        assertTrue(props.contains("simulation-distance=3\n"))
        assertTrue(props.contains("allow-nether=false\n"))
        assertTrue(props.contains("network-compression-threshold=512\n"))

        val markers = File(dir, "homedroid.txt").readLines()
        assertTrue(markers.contains("performance-profile=low-ram"))
        assertTrue(markers.contains("gc-profile=low-ram-g1gc"))
        assertTrue(markers.contains("entity-density=reduced"))

        assertEquals(
            "spawn-limits:\n  monsters: 45\n  animals: 8\n  ambient: 8\n",
            File(dir, "bukkit.yml").readText(),
        )
        assertEquals(
            "world-settings:\n  default:\n    entity-activation-range:\n      animals: 24\n" +
                "      monsters: 24\n      misc: 12\n    mob-spawn-range: 4\n",
            File(dir, "spigot.yml").readText(),
        )
    }

    @Test
    fun changingOneFieldDerivesTheCustomProfile() {
        val s = MinecraftCore.apply(tmp.root, viewDistance = 7)
        assertEquals(MinecraftCore.PROFILE_CUSTOM, s.performanceProfile)
        assertEquals(7, s.viewDistance)
        assertEquals(4, s.simulationDistance)
        assertTrue(s.allowNether)
        assertEquals(256, s.networkCompressionThreshold)
        assertTrue(
            File(MinecraftCore.dir(tmp.root), "homedroid.txt").readLines()
                .contains("performance-profile=custom"),
        )
    }

    @Test
    fun explicitPresetWinsOverDefaultsAndIndividualOverridesWinOverThePreset() {
        val balanced = MinecraftCore.apply(tmp.root, performanceProfile = MinecraftCore.PROFILE_BALANCED)
        assertEquals(MinecraftCore.PROFILE_BALANCED, balanced.performanceProfile)
        assertEquals(6, balanced.viewDistance)
        assertEquals(4, balanced.simulationDistance)
        assertTrue(balanced.allowNether)
        assertEquals(256, balanced.networkCompressionThreshold)

        val mixed = MinecraftCore.apply(
            tmp.root,
            performanceProfile = MinecraftCore.PROFILE_LOW_RAM,
            viewDistance = 8,
            networkCompressionThreshold = MinecraftCore.NET_COMPRESSION_UNSET,
        )
        assertEquals(MinecraftCore.PROFILE_LOW_RAM, mixed.performanceProfile)
        assertEquals(8, mixed.viewDistance)
        assertEquals(3, mixed.simulationDistance)
        assertFalse(mixed.allowNether)
        assertEquals(MinecraftCore.NET_COMPRESSION_UNSET, mixed.networkCompressionThreshold)
        assertEquals(MinecraftCore.GC_PROFILE_LOW_RAM_G1GC, mixed.gcProfile)
        assertEquals(MinecraftCore.ENTITY_DENSITY_REDUCED, mixed.entityDensity)
    }

    @Test
    fun applyValidatesEveryNewFieldBeforeWritingAnything() {
        val dir = MinecraftCore.dir(tmp.root)
        val urlError =
            "The resource pack link must start with http:// or https:// and be 512 characters or fewer"
        assertThrowsMessage("The performance profile must be low-ram, balanced or custom") {
            MinecraftCore.apply(tmp.root, performanceProfile = "turbo")
        }
        assertThrowsMessage("View distance must be between 2 and 10") {
            MinecraftCore.apply(tmp.root, viewDistance = 11)
        }
        assertThrowsMessage("View distance must be between 2 and 10") {
            MinecraftCore.apply(tmp.root, memoryMb = 1536, viewDistance = 1)
        }
        assertThrowsMessage("Simulation distance must be between 2 and 8") {
            MinecraftCore.apply(tmp.root, simulationDistance = 9)
        }
        assertThrowsMessage("Network compression must be -1 or between 64 and 1024") {
            MinecraftCore.apply(tmp.root, networkCompressionThreshold = 63)
        }
        assertThrowsMessage("Network compression must be -1 or between 64 and 1024") {
            MinecraftCore.apply(tmp.root, networkCompressionThreshold = 2048)
        }
        assertThrowsMessage("The GC profile must be default or low-ram-g1gc") {
            MinecraftCore.apply(tmp.root, gcProfile = "zgc")
        }
        assertThrowsMessage("Entity density must be minimal, reduced or default") {
            MinecraftCore.apply(tmp.root, entityDensity = "insane")
        }
        assertThrowsMessage(urlError) {
            MinecraftCore.apply(tmp.root, resourcePack = "ftp://example.com/pack.zip")
        }
        assertThrowsMessage(urlError) {
            MinecraftCore.apply(tmp.root, resourcePack = "https://example.com/" + "a".repeat(500))
        }
        assertThrowsMessage(urlError) {
            MinecraftCore.apply(tmp.root, resourcePack = "https://example.com/pa\u0000ck.zip")
        }
        assertThrowsMessage("The resource pack SHA-1 must be 40 lowercase hex characters") {
            MinecraftCore.apply(tmp.root, resourcePackSha1 = "abc123")
        }
        assertThrowsMessage("The resource pack prompt must be 120 characters or fewer") {
            MinecraftCore.apply(tmp.root, resourcePackPrompt = "a".repeat(121))
        }

        // Every rejection above happened before the folder was touched.
        assertFalse(File(dir, "eula.txt").exists())
        assertFalse(File(dir, "homedroid.txt").exists())
        assertFalse(File(dir, "server.properties").exists())
        assertFalse(File(dir, "bukkit.yml").exists())
        assertFalse(File(dir, "spigot.yml").exists())
    }

    @Test
    fun parsePatchValidatesTheNewFieldsAndReportsRestarts() {
        val empty = MinecraftCore.parsePatch(JSONObject("{}"))
        assertNull(empty.performanceProfile)
        assertNull(empty.viewDistance)
        assertNull(empty.simulationDistance)
        assertNull(empty.allowNether)
        assertNull(empty.networkCompressionThreshold)
        assertNull(empty.gcProfile)
        assertNull(empty.entityDensity)
        assertNull(empty.resourcePack)
        assertNull(empty.resourcePackSha1)
        assertNull(empty.requireResourcePack)
        assertNull(empty.resourcePackPrompt)
        assertFalse(empty.hasSettingsChange)
        assertFalse(MinecraftCore.parsePatch(JSONObject("""{"acceptEula":true}""")).hasSettingsChange)

        val settingsOnly = listOf(
            """{"performanceProfile":"balanced"}""",
            """{"viewDistance":6}""",
            """{"simulationDistance":4}""",
            """{"allowNether":true}""",
            """{"networkCompressionThreshold":256}""",
            """{"gcProfile":"default"}""",
            """{"entityDensity":"default"}""",
            """{"resourcePack":"https://example.com/pack.zip"}""",
            """{"resourcePackSha1":""}""",
            """{"requireResourcePack":true}""",
            """{"resourcePackPrompt":"hi"}""",
        )
        for (json in settingsOnly) {
            assertTrue(json, MinecraftCore.parsePatch(JSONObject(json)).hasSettingsChange)
        }

        val cleared = MinecraftCore.parsePatch(
            JSONObject("""{"resourcePack":null,"resourcePackSha1":null,"resourcePackPrompt":null}"""),
        )
        assertEquals("", cleared.resourcePack)
        assertEquals("", cleared.resourcePackSha1)
        assertEquals("", cleared.resourcePackPrompt)

        val sha = "0123456789abcdef0123456789abcdef01234567"
        assertEquals(
            sha,
            MinecraftCore.parsePatch(JSONObject("""{"resourcePackSha1":"${sha.uppercase()}"}""")).resourcePackSha1,
        )
        assertEquals(
            "Download the pack",
            MinecraftCore.parsePatch(JSONObject("""{"resourcePackPrompt":"Download\r\nthe pack"}""")).resourcePackPrompt,
        )

        assertThrowsMessage("The performance profile must be low-ram, balanced or custom") {
            MinecraftCore.parsePatch(JSONObject("""{"performanceProfile":"fast"}"""))
        }
        assertThrowsMessage("View distance must be between 2 and 10") {
            MinecraftCore.parsePatch(JSONObject("""{"viewDistance":0}"""))
        }
        assertThrowsMessage("viewDistance must be a whole number") {
            MinecraftCore.parsePatch(JSONObject("""{"viewDistance":"6"}"""))
        }
        assertThrowsMessage("Simulation distance must be between 2 and 8") {
            MinecraftCore.parsePatch(JSONObject("""{"simulationDistance":9}"""))
        }
        assertThrowsMessage("allowNether must be true or false") {
            MinecraftCore.parsePatch(JSONObject("""{"allowNether":"yes"}"""))
        }
        assertThrowsMessage("Network compression must be -1 or between 64 and 1024") {
            MinecraftCore.parsePatch(JSONObject("""{"networkCompressionThreshold":0}"""))
        }
        assertThrowsMessage("The GC profile must be default or low-ram-g1gc") {
            MinecraftCore.parsePatch(JSONObject("""{"gcProfile":"serial"}"""))
        }
        assertThrowsMessage("Entity density must be minimal, reduced or default") {
            MinecraftCore.parsePatch(JSONObject("""{"entityDensity":"high"}"""))
        }
        assertThrowsMessage(
            "The resource pack link must start with http:// or https:// and be 512 characters or fewer",
        ) {
            MinecraftCore.parsePatch(JSONObject("""{"resourcePack":"example.com/pack.zip"}"""))
        }
        assertThrowsMessage("The resource pack SHA-1 must be 40 lowercase hex characters") {
            MinecraftCore.parsePatch(JSONObject("""{"resourcePackSha1":"xyz"}"""))
        }
        assertThrowsMessage("requireResourcePack must be true or false") {
            MinecraftCore.parsePatch(JSONObject("""{"requireResourcePack":1}"""))
        }
        assertThrowsMessage("The resource pack prompt must be 120 characters or fewer") {
            MinecraftCore.parsePatch(JSONObject("""{"resourcePackPrompt":"${"a".repeat(121)}"}"""))
        }
    }

    @Test
    fun resourcePackKeysAreWrittenAndClearedTogether() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        val saved = MinecraftCore.apply(
            tmp.root,
            resourcePack = "https://cdn.example.com/pack.zip",
            resourcePackSha1 = sha.uppercase(),
            requireResourcePack = true,
            resourcePackPrompt = "Download\r\nthe pack",
        )
        assertEquals("https://cdn.example.com/pack.zip", saved.resourcePack)
        assertEquals(sha, saved.resourcePackSha1)
        assertTrue(saved.requireResourcePack)
        assertEquals("Download the pack", saved.resourcePackPrompt)

        val props = File(MinecraftCore.dir(tmp.root), "server.properties").readText()
        assertTrue(props.contains("resource-pack=https://cdn.example.com/pack.zip\n"))
        assertTrue(props.contains("resource-pack-sha1=$sha\n"))
        assertTrue(props.contains("require-resource-pack=true\n"))
        assertTrue(props.contains("resource-pack-prompt=Download the pack\n"))

        val cleared = MinecraftCore.apply(tmp.root, resourcePack = "")
        assertNull(cleared.resourcePack)
        assertNull(cleared.resourcePackSha1)
        assertNull(cleared.resourcePackPrompt)
        assertTrue(cleared.requireResourcePack)
        val after = File(MinecraftCore.dir(tmp.root), "server.properties").readLines()
        assertFalse(after.any { it.startsWith("resource-pack=") })
        assertFalse(after.any { it.startsWith("resource-pack-sha1=") })
        assertFalse(after.any { it.startsWith("resource-pack-prompt=") })
        assertTrue(after.contains("require-resource-pack=true"))
    }

    @Test
    fun clearingTheSha1OrPromptAloneKeepsTheRestOfThePack() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        MinecraftCore.apply(
            tmp.root,
            resourcePack = "https://cdn.example.com/pack.zip",
            resourcePackSha1 = sha,
            resourcePackPrompt = "Hello",
        )
        val withoutPrompt = MinecraftCore.apply(tmp.root, resourcePackPrompt = "")
        assertNull(withoutPrompt.resourcePackPrompt)
        assertEquals("https://cdn.example.com/pack.zip", withoutPrompt.resourcePack)
        assertEquals(sha, withoutPrompt.resourcePackSha1)

        val withoutSha = MinecraftCore.apply(tmp.root, resourcePackSha1 = "")
        assertNull(withoutSha.resourcePackSha1)
        assertEquals("https://cdn.example.com/pack.zip", withoutSha.resourcePack)
        assertNull(withoutSha.resourcePackPrompt)
    }

    @Test
    fun homedroidKeepsUnrelatedKeysWhileMergingOptimizationMarkers() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        File(dir, "homedroid.txt").writeText("# phone tuning\r\nxmx-mb=1536\r\ncustom-key=keep-me\r\n")

        val s = MinecraftCore.apply(tmp.root, gcProfile = MinecraftCore.GC_PROFILE_LOW_RAM_G1GC)
        assertEquals(MinecraftCore.GC_PROFILE_LOW_RAM_G1GC, s.gcProfile)
        assertEquals(1536, s.memoryMb)
        assertEquals(MinecraftCore.PROFILE_CUSTOM, s.performanceProfile)
        val lines = File(dir, "homedroid.txt").readLines()
        assertTrue(lines.contains("# phone tuning"))
        assertTrue(lines.contains("xmx-mb=1536"))
        assertTrue(lines.contains("custom-key=keep-me"))
        assertTrue(lines.contains("gc-profile=low-ram-g1gc"))
        assertTrue(lines.contains("performance-profile=custom"))

        MinecraftCore.apply(tmp.root, memoryMb = 1024)
        val after = File(dir, "homedroid.txt").readLines()
        assertTrue(after.contains("xmx-mb=1024"))
        assertTrue(after.contains("gc-profile=low-ram-g1gc"))
        assertTrue(after.contains("custom-key=keep-me"))
        assertTrue(after.contains("performance-profile=custom"))
        assertFalse(after.contains("xmx-mb=1536"))

        // A hand-edited profile that isn't a known value is ignored, not served back.
        File(dir, "homedroid.txt").writeText("performance-profile=bogus\n")
        assertEquals(MinecraftCore.PROFILE_BALANCED, MinecraftCore.state(tmp.root).performanceProfile)
        File(dir, "homedroid.txt").writeText("gc-profile=bogus\nentity-density=bogus\n")
        val cleaned = MinecraftCore.state(tmp.root)
        assertEquals(MinecraftCore.GC_PROFILE_DEFAULT, cleaned.gcProfile)
        assertEquals(MinecraftCore.ENTITY_DENSITY_DEFAULT, cleaned.entityDensity)
    }

    @Test
    fun listsAndTogglesPluginJars() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        val plugins = File(dir, "plugins").also { it.mkdirs() }
        File(plugins, "EssentialsX.jar").writeText("jar")
        File(plugins, "WorldEdit.jar.disabled").writeText("jar")
        File(plugins, "notes.txt").writeText("not a plugin")
        File(plugins, ".hidden.jar").writeText("not a plugin")
        File(plugins, "nested").mkdirs()

        val listed = MinecraftCore.listPlugins(tmp.root)
        assertEquals(listOf("EssentialsX.jar", "WorldEdit.jar"), listed.map { it.name })
        assertEquals(listOf(true, false), listed.map { it.enabled })
        assertEquals(3L, listed[0].sizeBytes)
        val json = listed[0].toJson()
        assertEquals("EssentialsX.jar", json.getString("name"))
        assertTrue(json.getBoolean("enabled"))
        assertEquals(3L, json.getLong("sizeBytes"))

        val enabled = MinecraftCore.togglePlugin(tmp.root, name = "WorldEdit.jar", enabled = true)
        assertEquals("WorldEdit.jar", enabled.name)
        assertTrue(enabled.enabled)
        assertTrue(File(plugins, "WorldEdit.jar").isFile)
        assertFalse(File(plugins, "WorldEdit.jar.disabled").exists())

        // Already enabled: enabling again changes nothing and still reports the plugin.
        assertTrue(MinecraftCore.togglePlugin(tmp.root, name = "EssentialsX.jar", enabled = true).enabled)
        assertTrue(File(plugins, "EssentialsX.jar").isFile)

        val disabled = MinecraftCore.togglePlugin(tmp.root, name = "WorldEdit.jar.disabled", enabled = false)
        assertEquals("WorldEdit.jar", disabled.name)
        assertFalse(disabled.enabled)
        assertTrue(File(plugins, "WorldEdit.jar.disabled").isFile)
        // Already disabled: disabling again is a no-op.
        assertFalse(MinecraftCore.togglePlugin(tmp.root, name = "WorldEdit.jar", enabled = false).enabled)
        assertEquals(listOf("EssentialsX.jar", "WorldEdit.jar"), MinecraftCore.listPlugins(tmp.root).map { it.name })

        assertTrue(MinecraftCore.listPlugins(tmp.newFolder("empty-root")).isEmpty())
    }

    @Test
    fun togglePluginRejectsUnsafeNamesAndMissingFiles() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        File(dir, "plugins").mkdirs()
        for (bad in listOf("..", ".", "/", "\\", "../escape.jar", "nested/evil.jar", "notes.txt", ".hidden.jar")) {
            assertThrowsMessage("Plugin name must be a .jar file name") {
                MinecraftCore.togglePlugin(tmp.root, name = bad, enabled = true)
            }
        }
        assertThrowsMessage("Plugin not found: Missing.jar") {
            MinecraftCore.togglePlugin(tmp.root, name = "Missing.jar", enabled = true)
        }
        assertThrowsMessage("Plugin not found: Missing.jar") {
            MinecraftCore.togglePlugin(tmp.root, name = "Missing.jar.disabled", enabled = false)
        }
        // Without a plugins folder at all, the plugin simply isn't there.
        assertThrowsMessage("Plugin not found: Missing.jar") {
            MinecraftCore.togglePlugin(tmp.newFolder("bare-root"), name = "Missing.jar", enabled = false)
        }
    }

    @Test
    fun pluginRenamesAndDeletesRejectSymlinksEscapingThePluginsFolder() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        val plugins = File(dir, "plugins").also { it.mkdirs() }
        val outside = File(tmp.root, "outside.jar").apply { writeText("not a plugin") }
        val link = File(plugins, "Linked.jar")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (e: Exception) {
            org.junit.Assume.assumeTrue("Symbolic links are unavailable here: ${e.message}", false)
            return
        }
        assertThrowsMessage("Plugin name must be a .jar file name") {
            MinecraftCore.togglePlugin(tmp.root, name = "Linked.jar", enabled = false)
        }
        // Deleting goes through the same canonical check, so the link can never unlink the real file.
        assertThrowsMessage("Plugin name must be a .jar file name") {
            MinecraftCore.deletePlugin(tmp.root, name = "Linked.jar")
        }
        assertTrue(outside.isFile)
    }

    @Test
    fun parsePluginToggleRequiresNameAndEnabled() {
        assertEquals(
            "EssentialsX.jar" to true,
            MinecraftCore.parsePluginToggle(JSONObject("""{"name":"EssentialsX.jar","enabled":true}""")),
        )
        assertEquals(
            "WorldEdit.jar" to false,
            MinecraftCore.parsePluginToggle(JSONObject("""{"name":"WorldEdit.jar","enabled":false}""")),
        )
        assertThrowsMessage("name must be text") {
            MinecraftCore.parsePluginToggle(JSONObject("""{"name":123,"enabled":true}"""))
        }
        assertThrowsMessage("name must be text") {
            MinecraftCore.parsePluginToggle(JSONObject("""{"enabled":true}"""))
        }
        assertThrowsMessage("enabled must be true or false") {
            MinecraftCore.parsePluginToggle(JSONObject("""{"name":"a.jar"}"""))
        }
        assertThrowsMessage("enabled must be true or false") {
            MinecraftCore.parsePluginToggle(JSONObject("""{"name":"a.jar","enabled":"yes"}"""))
        }
    }

    @Test
    fun entityDensityDefaultCreatesBothYamlFilesWithPaperDefaults() {
        val s = MinecraftCore.apply(tmp.root, entityDensity = MinecraftCore.ENTITY_DENSITY_DEFAULT)
        val dir = MinecraftCore.dir(tmp.root)
        assertEquals(MinecraftCore.ENTITY_DENSITY_DEFAULT, s.entityDensity)
        assertEquals(MinecraftCore.PROFILE_BALANCED, s.performanceProfile)
        assertEquals(
            "spawn-limits:\n  monsters: 70\n  animals: 10\n  ambient: 15\n",
            File(dir, "bukkit.yml").readText(),
        )
        assertEquals(
            "world-settings:\n  default:\n    entity-activation-range:\n      animals: 32\n" +
                "      monsters: 32\n      misc: 16\n    mob-spawn-range: 4\n",
            File(dir, "spigot.yml").readText(),
        )
    }

    @Test
    fun entityDensityRewritesExistingYamlInPlaceAndKeepsCommentsAndUnknownKeys() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        File(dir, "bukkit.yml").writeText(
            """
            # Paper reads spawn limits from here.
            settings:
              allow-end: true

            spawn-limits:
              monsters: 70
              animals: 10

            # trailing section
            ticks-per:
              autosave: 6000
            """.trimIndent() + "\n",
        )
        File(dir, "spigot.yml").writeText(
            """
            # Paper reads these per world.
            world-settings:
              default:
                # keep me
                view-distance: 10
              world_nether:
                entity-activation-range:
                  animals: 4
            world:
              # activation ranges follow
              entity-activation-range:
                animals: 32
                monsters: 32
                misc: 16
            """.trimIndent() + "\n",
        )

        MinecraftCore.apply(tmp.root, entityDensity = MinecraftCore.ENTITY_DENSITY_MINIMAL)

        val bukkit = File(dir, "bukkit.yml").readLines()
        assertTrue(bukkit.contains("# Paper reads spawn limits from here."))
        assertTrue(bukkit.contains("settings:"))
        assertTrue(bukkit.contains("  allow-end: true"))
        assertTrue(bukkit.contains("  monsters: 20"))
        assertTrue(bukkit.contains("  animals: 4"))
        assertTrue(bukkit.contains("  ambient: 4"))
        assertTrue(bukkit.contains("# trailing section"))
        assertTrue(bukkit.contains("ticks-per:"))
        assertTrue(bukkit.contains("  autosave: 6000"))
        assertEquals(1, bukkit.count { it == "spawn-limits:" })

        // The values go under world-settings -> default, the only place Spigot and Paper read.
        assertEquals(
            """
            # Paper reads these per world.
            world-settings:
              default:
                # keep me
                view-distance: 10
                entity-activation-range:
                  animals: 16
                  monsters: 16
                  misc: 8
                mob-spawn-range: 3
              world_nether:
                entity-activation-range:
                  animals: 4
            world:
              # activation ranges follow
              entity-activation-range:
                animals: 32
                monsters: 32
                misc: 16
            """.trimIndent() + "\n",
            File(dir, "spigot.yml").readText(),
        )

        val spigot = File(dir, "spigot.yml").readLines()
        assertEquals(1, spigot.count { it == "world-settings:" })
        assertEquals(1, spigot.count { it == "  default:" })
        assertTrue(spigot.contains("    # keep me"))
        assertTrue(spigot.contains("    view-distance: 10"))
        assertTrue(spigot.contains("    mob-spawn-range: 3"))
        // The sibling world and the legacy top-level section keep their own ranges untouched.
        assertTrue(spigot.contains("  world_nether:"))
        assertTrue(spigot.contains("      animals: 4"))
        assertEquals(1, spigot.count { it == "world:" })
        assertTrue(spigot.contains("  # activation ranges follow"))
        assertTrue(spigot.contains("    animals: 32"))
        assertTrue(spigot.contains("    monsters: 32"))
        assertTrue(spigot.contains("    misc: 16"))
    }

    @Test
    fun entityDensityCreatesMissingSectionsInsideExistingFiles() {
        val dir = MinecraftCore.dir(tmp.root).also { it.mkdirs() }
        File(dir, "bukkit.yml").writeText("ticks-per:\n  autosave: 6000\n")
        File(dir, "spigot.yml").writeText("world-settings:\n  default:\n    view-distance: 10\n")

        MinecraftCore.apply(tmp.root, entityDensity = MinecraftCore.ENTITY_DENSITY_REDUCED)

        assertEquals(
            "ticks-per:\n  autosave: 6000\nspawn-limits:\n  monsters: 45\n  animals: 8\n  ambient: 8\n",
            File(dir, "bukkit.yml").readText(),
        )
        assertEquals(
            "world-settings:\n  default:\n    view-distance: 10\n" +
                "    entity-activation-range:\n      animals: 24\n      monsters: 24\n      misc: 12\n" +
                "    mob-spawn-range: 4\n",
            File(dir, "spigot.yml").readText(),
        )
    }

    @Test
    fun estimateLoadMatchesTheContractFormula() {
        val balanced = MinecraftCore.state(tmp.root)
        val gentle = MinecraftCore.estimateLoad(balanced, lowRamPhone = false)
        assertEquals(1280, gentle.estimatedMb)
        assertEquals("medium", gentle.cpuTier)
        assertEquals(emptyList<String>(), gentle.tips)
        val gentleJson = MinecraftCore.loadJson(balanced, false)
        assertEquals(1280, gentleJson.getInt("estimatedMb"))
        assertEquals("medium", gentleJson.getString("cpuTier"))
        assertEquals(0, gentleJson.getJSONArray("tips").length())

        assertEquals(listOf("nether", "viewDistance"), MinecraftCore.estimateLoad(balanced, lowRamPhone = true).tips)

        val lowRam = MinecraftCore.apply(tmp.root, performanceProfile = MinecraftCore.PROFILE_LOW_RAM)
        val low = MinecraftCore.estimateLoad(lowRam, lowRamPhone = false)
        assertEquals("low", low.cpuTier)
        assertEquals(emptyList<String>(), low.tips)
        assertEquals(1280, low.estimatedMb)
        assertEquals(emptyList<String>(), MinecraftCore.estimateLoad(lowRam, lowRamPhone = true).tips)

        // A heavy server: view 10, simulation 8, default density, nether on, 20 players, no compression.
        val heavy = MinecraftCore.apply(
            tmp.newFolder("heavy"),
            memoryMb = 2048,
            players = 20,
            viewDistance = 10,
            simulationDistance = 8,
            allowNether = true,
            networkCompressionThreshold = MinecraftCore.NET_COMPRESSION_UNSET,
            entityDensity = MinecraftCore.ENTITY_DENSITY_DEFAULT,
        )
        val heavyLoad = MinecraftCore.estimateLoad(heavy, lowRamPhone = false)
        assertEquals("high", heavyLoad.cpuTier)
        assertEquals(2304, heavyLoad.estimatedMb)
        assertEquals(emptyList<String>(), heavyLoad.tips)
        assertEquals(
            listOf("memory", "nether", "viewDistance"),
            MinecraftCore.estimateLoad(heavy, lowRamPhone = true).tips,
        )
    }

    @Test
    fun lowRamPhoneThresholdsCoverTheGalaxyA12() {
        assertTrue(MinecraftCore.isLowRamPhone(3072))
        assertTrue(MinecraftCore.isLowRamPhone(4096))
        assertFalse(MinecraftCore.isLowRamPhone(6144))
        assertFalse(MinecraftCore.isLowRamPhone(0))
    }

    @Test
    fun minecraftRunScriptAppliesTheGcProfileFlags() {
        val apps = JSONArray(appsJson().readText())
        var minecraft: JSONObject? = null
        for (i in 0 until apps.length()) {
            val app = apps.getJSONObject(i)
            if (app.optString("id") == "minecraft") minecraft = app
        }
        val run = requireNotNull(minecraft) { "minecraft entry missing from apps.json" }.getJSONArray("run")
        assertEquals("/bin/sh", run.getString(0))
        assertEquals("-ec", run.getString(1))
        val script = run.getString(2)
        val lines = script.split("\n")

        assertTrue(
            lines.contains(
                "gc=\$(tr -d '\\r' 2>/dev/null < homedroid.txt | sed -n " +
                    "'s/^gc-profile=\\([A-Za-z0-9-]*\\)\$/\\1/p' | head -n1)",
            ),
        )
        assertTrue(lines.contains("case \"\$gc\" in"))
        assertTrue(lines.contains("  *) gcflags='' ;;"))
        assertEquals("esac", lines[lines.indexOf("  *) gcflags='' ;;") + 1])

        val flags = listOf(
            "-XX:+UseG1GC",
            "-XX:+ParallelRefProcEnabled",
            "-XX:MaxGCPauseMillis=200",
            "-XX:+UnlockExperimentalVMOptions",
            "-XX:G1NewSizePercent=20",
            "-XX:G1MaxNewSizePercent=40",
            "-XX:G1HeapRegionSize=4M",
            "-XX:G1ReservePercent=15",
            "-XX:InitiatingHeapOccupancyPercent=20",
        )
        for (flag in flags) assertTrue("run script is missing $flag", script.contains(flag))
        val gcLine = lines.first { it.contains("low-ram-g1gc) gcflags=") }
        for (flag in flags) assertTrue("low-ram-g1gc case is missing $flag", gcLine.contains(flag))

        // The flags only reach Java through the exec line, and only when the profile asks for them.
        assertEquals(
            "exec \"\$jav\" -XX:-UseContainerSupport -XX:-UsePerfData \$gcflags -Xms256M -Xmx\${mem}M " +
                "-jar /opt/homedroid-paper/paper.jar --nogui",
            lines.last(),
        )
        assertTrue(lines.indexOf("esac") < lines.indexOf("j=\$(cat /opt/homedroid-paper/.java 2>/dev/null)"))
    }

    /** apps.json from wherever Gradle started this JVM (the repository root or the app module). */
    private fun appsJson(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val nested = File(dir, "app/src/main/assets/apps.json")
            if (nested.isFile) return nested
            val flat = File(dir, "src/main/assets/apps.json")
            if (flat.isFile) return flat
            dir = dir.parentFile
        }
        throw AssertionError("apps.json not found from ${System.getProperty("user.dir")}")
    }

    /** Asserts [block] throws [IllegalArgumentException] carrying exactly [expected] as its message. */
    private fun assertThrowsMessage(expected: String, block: () -> Unit) {
        val caught = try {
            block()
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertEquals(expected, caught?.message)
    }
}
