package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SetupNoticeCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun showsUntilDismissedAndStaysDismissed() {
        val dir = File(tmp.root, "appdata/immich")
        assertTrue(SetupNoticeCore.visible(declared = true, installed = true, dataDir = dir))
        SetupNoticeCore.dismiss(dir)
        assertTrue(SetupNoticeCore.isDismissed(dir))
        assertFalse(SetupNoticeCore.visible(declared = true, installed = true, dataDir = dir))
        // Dismissing twice is harmless.
        SetupNoticeCore.dismiss(dir)
        assertFalse(SetupNoticeCore.visible(true, true, dir))
    }

    @Test fun neverShowsForUndeclaredOrUninstalledApps() {
        val dir = tmp.newFolder("app")
        assertFalse(SetupNoticeCore.visible(declared = false, installed = true, dataDir = dir))
        assertFalse(SetupNoticeCore.visible(declared = true, installed = false, dataDir = dir))
    }

    @Test fun clearingDataBringsTheNoticeBack() {
        val dir = tmp.newFolder("wiped")
        SetupNoticeCore.dismiss(dir)
        File(dir, SetupNoticeCore.MARKER).delete()
        assertTrue(SetupNoticeCore.visible(true, true, dir))
    }

    @Test fun catalogDeclaresTheNoticeForFirstVisitorWizards() {
        val file = listOf(File("src/main/assets/apps.json"), File("app/src/main/assets/apps.json")).first(File::isFile)
        val flagged = Apps.parse(file.readText()).filter { it.setupNotice }.map { it.id }.toSet()
        assertEquals(setOf("holyarrs", "homeassistant", "immich", "isponsorblocktv", "jellyfin", "navidrome", "romm", "seerr", "ytptube"), flagged)
    }
}
