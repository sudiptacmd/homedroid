package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MinecraftCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun root() = tmp.newFolder("alpine")

    @Test fun missingFilesFallBackToTheInstallDefaults() {
        val s = MinecraftCore.state(root())
        assertFalse(s.eula)
        assertNull(s.version)
        assertEquals(MinecraftCore.DEFAULT_MEMORY_MB, s.memoryMb)
        assertEquals(MinecraftCore.DEFAULT_PLAYERS, s.players)
        assertTrue(s.onlineMode)
        assertNull(s.motd)
    }

    @Test fun readsWhatTheRunScriptWrites() {
        val root = root()
        MinecraftCore.dir(root).apply { mkdirs() }.let { dir ->
            File(dir, "eula.txt").writeText("# https://aka.ms/MinecraftEULA\neula=false\n")
            File(dir, "server.properties").writeText(
                "enable-rcon=false\nonline-mode=true\nmax-players=5\nview-distance=6\nsimulation-distance=4\n",
            )
            File(dir, "homedroid.txt").writeText("xmx-mb=2048\n")
        }
        File(root, "opt/homedroid-paper").apply { mkdirs() }.let { File(it, ".version").writeText("26.3-273") }
        val s = MinecraftCore.state(root)
        assertFalse(s.eula)
        assertEquals("26.3-273", s.version)
        assertEquals(2048, s.memoryMb)
        assertEquals(5, s.players)
        assertTrue(s.onlineMode)
    }

    @Test fun acceptingTheEulaWritesTheLineTheRunScriptGrepsFor() {
        val root = root()
        val state = MinecraftCore.apply(root, acceptEula = true)
        assertTrue(state.eula)
        assertTrue(MinecraftCore.isEulaAccepted(root))
        val eula = File(MinecraftCore.dir(root), "eula.txt").readLines()
        assertEquals("eula=true", eula.last())
        assertTrue(eula.any { it == "# ${MinecraftCore.EULA_URL}" })
    }

    @Test fun applyingSettingsMergesServerPropertiesAndKeepsUnknownKeys() {
        val root = root()
        val dir = MinecraftCore.dir(root).apply { mkdirs() }
        File(dir, "server.properties").writeText("#Generated once\nview-distance=6\nmotd=A Minecraft Server\n")
        val state = MinecraftCore.apply(root, players = 12, onlineMode = false, motd = "  A12 world  ")
        assertEquals(12, state.players)
        assertFalse(state.onlineMode)
        assertEquals("A12 world", state.motd)
        val props = File(dir, "server.properties").readText()
        assertTrue(props.startsWith("#Generated once\n"))
        assertTrue(props.contains("view-distance=6\n"))
        assertTrue(props.contains("max-players=12\n"))
        assertTrue(props.contains("online-mode=false\n"))
        assertTrue(props.contains("motd=A12 world\n"))
        assertFalse(props.contains("A Minecraft Server"))
    }

    @Test fun preEulaApplySeedsPhoneSafeServerPropertiesDefaults() {
        val root = root()
        MinecraftCore.apply(root, motd = "Phone World")
        val props = File(MinecraftCore.dir(root), "server.properties").readText()
        assertTrue(props.contains("online-mode=true\n"))
        assertTrue(props.contains("enable-rcon=false\n"))
        assertTrue(props.contains("max-players=5\n"))
        assertTrue(props.contains("view-distance=6\n"))
        assertTrue(props.contains("simulation-distance=4\n"))
        assertTrue(props.contains("motd=Phone World\n"))
    }

    @Test fun customStorageDirStoresWorldAndSettingsWhileVersionStaysInAlpine() {
        val root = root()
        val external = tmp.newFolder("sd-minecraft").path
        File(root, "opt/homedroid-paper").apply { mkdirs() }.let { File(it, ".version").writeText("26.3-273") }

        val state = MinecraftCore.apply(root, storageDir = external, acceptEula = true, memoryMb = 1536, players = 8)
        assertTrue(state.eula)
        assertEquals("26.3-273", state.version)
        assertEquals(1536, state.memoryMb)
        assertEquals(8, state.players)
        assertTrue(MinecraftCore.isEulaAccepted(root, external))
        assertFalse(MinecraftCore.isEulaAccepted(root))
        assertTrue(File(external, "eula.txt").isFile)
        assertTrue(File(external, "homedroid.txt").isFile)
        assertTrue(File(external, "server.properties").isFile)
        assertFalse(File(MinecraftCore.dir(root), "eula.txt").exists())
    }

    @Test fun aBlankMotdRemovesTheKeyAndMemoryLandsInHomedroidTxt() {
        val root = root()
        val dir = MinecraftCore.dir(root).apply { mkdirs() }
        File(dir, "server.properties").writeText("motd=old\nmax-players=5\n")
        val state = MinecraftCore.apply(root, motd = "   ", memoryMb = 1536)
        assertNull(state.motd)
        assertFalse(File(dir, "server.properties").readText().contains("motd="))
        assertEquals(1536, state.memoryMb)
        assertEquals("xmx-mb=1536\n", File(dir, "homedroid.txt").readText())
    }

    @Test fun outOfRangeValuesAreRejectedBeforeAnythingIsWritten() {
        val root = root()
        assertThrows(IllegalArgumentException::class.java) { MinecraftCore.apply(root, memoryMb = 4096) }
        assertThrows(IllegalArgumentException::class.java) { MinecraftCore.apply(root, memoryMb = 256) }
        assertThrows(IllegalArgumentException::class.java) { MinecraftCore.apply(root, players = 0) }
        assertThrows(IllegalArgumentException::class.java) { MinecraftCore.apply(root, players = 101) }
        assertThrows(IllegalArgumentException::class.java) { MinecraftCore.apply(root, motd = "x".repeat(60)) }
        val state = MinecraftCore.state(root)
        assertEquals(MinecraftCore.DEFAULT_MEMORY_MB, state.memoryMb)
        assertEquals(MinecraftCore.DEFAULT_PLAYERS, state.players)
    }

    @Test fun parsePatchValidatesTypesAndTracksSettingsChanges() {
        val eulaOnly = MinecraftCore.parsePatch(JSONObject().put("acceptEula", true))
        assertEquals(true, eulaOnly.acceptEula)
        assertFalse(eulaOnly.hasSettingsChange)

        val full = MinecraftCore.parsePatch(
            JSONObject()
                .put("memoryMb", 1536)
                .put("players", 10)
                .put("onlineMode", false)
                .put("motd", JSONObject.NULL),
        )
        assertEquals(1536, full.memoryMb)
        assertEquals(10, full.players)
        assertEquals(false, full.onlineMode)
        assertEquals("", full.motd)
        assertTrue(full.hasSettingsChange)

        assertThrows(IllegalArgumentException::class.java) {
            MinecraftCore.parsePatch(JSONObject().put("memoryMb", "1024"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MinecraftCore.parsePatch(JSONObject().put("players", 5.5))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MinecraftCore.parsePatch(JSONObject().put("acceptEula", "yes"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MinecraftCore.parsePatch(JSONObject().put("onlineMode", 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MinecraftCore.parsePatch(JSONObject().put("motd", 123))
        }
    }

    @Test fun lineBreaksInTheMotdBecomeSpacesInsteadOfBreakingTheFile() {
        val root = root()
        val state = MinecraftCore.apply(root, motd = "two" + System.lineSeparator() + "lines")
        assertEquals("two lines", state.motd)
        assertFalse(File(MinecraftCore.dir(root), "server.properties").readText().contains(System.lineSeparator() + "lines"))
    }

    @Test fun aGarbageHeapFileFallsBackInsteadOfBreakingTheServer() {
        val root = root()
        val dir = MinecraftCore.dir(root).apply { mkdirs() }
        File(dir, "homedroid.txt").writeText("xmx-mb=banana\n")
        assertEquals(MinecraftCore.DEFAULT_MEMORY_MB, MinecraftCore.state(root).memoryMb)
        File(dir, "homedroid.txt").writeText("xmx-mb=999999\n")
        assertEquals(MinecraftCore.MEMORY_MAX_MB, MinecraftCore.state(root).memoryMb)
    }
}
