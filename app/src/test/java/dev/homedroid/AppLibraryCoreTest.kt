package dev.homedroid

import dev.homedroid.AppLibraryCore.Entry
import dev.homedroid.AppLibraryCore.Filter
import dev.homedroid.AppLibraryCore.Stage
import org.junit.Assert.*
import org.junit.Test

class AppLibraryCoreTest {
    @Test fun searchByNameOrId() {
        fun matches(query: String) = AppLibraryCore.matches("Home Assistant", "homeassistant", query)

        assertTrue(matches(""))
        assertTrue(matches("ME ASS"))
        assertTrue(matches("HOMEASS"))
        assertFalse(matches("server"))
    }

    @Test fun stageFollowsInstallSwitchAndState() {
        assertEquals(Stage.AVAILABLE, AppLibraryCore.stage(false, false, "stopped"))
        for (state in listOf("running", "starting", "backoff", "stopping")) {
            assertEquals(state, Stage.RUNNING, AppLibraryCore.stage(true, false, state))
        }
        assertEquals(Stage.INSTALLED, AppLibraryCore.stage(true, false, "stopped"))
        assertEquals(Stage.INSTALLED, AppLibraryCore.stage(true, true, "running"))
    }

    @Test fun savedFilterFallsBackToAll() {
        for (f in Filter.values()) assertEquals(f, Filter.of(f.key))
        assertEquals(Filter.ALL, Filter.of(null))
        assertEquals(Filter.ALL, Filter.of("available"))
    }

    private val entries = listOf(
        Entry("aria2", "aria2", Stage.AVAILABLE),
        Entry("filex", "filex", Stage.INSTALLED),
        Entry("jellyfin", "Jellyfin", Stage.RUNNING),
        Entry("n8n", "n8n", Stage.RUNNING),
        Entry("adguard", "AdGuard Home", Stage.AVAILABLE),
    )

    @Test fun runningThenInstalledThenTheRestByName() {
        assertEquals(listOf("jellyfin", "n8n", "filex", "adguard", "aria2"),
            AppLibraryCore.arrange(emptyList(), entries, Filter.ALL))
        assertEquals(listOf("jellyfin", "n8n"), AppLibraryCore.arrange(emptyList(), entries, Filter.RUNNING))
        assertEquals(listOf("jellyfin", "n8n", "filex"), AppLibraryCore.arrange(emptyList(), entries, Filter.INSTALLED))
    }

    @Test fun refreshKeepsWhatIsOnScreenAndAppendsNewMatches() {
        val held = AppLibraryCore.arrange(emptyList(), entries, Filter.RUNNING)
        val later = entries.map {
            when (it.id) {
                "jellyfin" -> it.copy(stage = Stage.INSTALLED) // turned off under the finger
                "filex" -> it.copy(stage = Stage.RUNNING)
                else -> it
            }
        }
        assertEquals(listOf("jellyfin", "n8n", "filex"), AppLibraryCore.arrange(held, later, Filter.RUNNING))
        assertEquals(listOf("filex", "n8n"), AppLibraryCore.arrange(emptyList(), later, Filter.RUNNING))
        assertEquals(listOf("n8n"), AppLibraryCore.arrange(held, later.filter { it.id == "n8n" }, Filter.RUNNING))
    }
}
