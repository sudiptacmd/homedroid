package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDeleteCoreTest {
    @Test fun acceptsTheWordIgnoringCaseAndSpaces() {
        assertTrue(LibraryDeleteCore.confirmed("delete"))
        assertTrue(LibraryDeleteCore.confirmed("  DELETE "))
        assertTrue(LibraryDeleteCore.confirmed("Delete"))
    }

    @Test fun rejectsAnythingElse() {
        assertFalse(LibraryDeleteCore.confirmed(null))
        assertFalse(LibraryDeleteCore.confirmed(""))
        assertFalse(LibraryDeleteCore.confirmed("   "))
        assertFalse(LibraryDeleteCore.confirmed("yes"))
        assertFalse(LibraryDeleteCore.confirmed("delet"))
        assertFalse(LibraryDeleteCore.confirmed("delete everything"))
        assertFalse(LibraryDeleteCore.confirmed("true"))
    }

    @Test fun warningNamesTheFolderAndEveryAppSharingIt() {
        assertEquals(
            "Every file in the media library is deleted: /storage/emulated/0/Homedroid/Media. " +
                "qBittorrent, Radarr and Sonarr use it too and will lose it as well. This can't be undone.",
            LibraryDeleteCore.warning("Media library", "/storage/emulated/0/Homedroid/Media", listOf("qBittorrent", "Radarr", "Sonarr")),
        )
        assertEquals(
            "Every file in the media library is deleted: inside the app. Jellyfin uses it too and will lose it as well. This can't be undone.",
            LibraryDeleteCore.warning("Media library", null, listOf("Jellyfin")),
        )
        assertEquals(
            "Every file in the photo library is deleted: /sdcard/Photos. This can't be undone.",
            LibraryDeleteCore.warning("Photo library", "/sdcard/Photos", emptyList()),
        )
    }
}
