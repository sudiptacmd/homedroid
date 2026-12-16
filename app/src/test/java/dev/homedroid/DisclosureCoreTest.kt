package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisclosureCoreTest {
    @Test fun cameraAndMicrophoneTogether() {
        assertEquals(DisclosureCore.Kind.CAMERA_MIC,
            DisclosureCore.forPermissions(listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO")))
    }

    @Test fun cameraAlone() {
        assertEquals(DisclosureCore.Kind.CAMERA, DisclosureCore.forPermissions(listOf("android.permission.CAMERA")))
    }

    @Test fun nearbyWifiAndLocation() {
        assertEquals(DisclosureCore.Kind.NEARBY_WIFI, DisclosureCore.forPermissions(listOf("android.permission.NEARBY_WIFI_DEVICES")))
        assertEquals(DisclosureCore.Kind.NEARBY_WIFI, DisclosureCore.forPermissions(listOf("android.permission.ACCESS_FINE_LOCATION")))
    }

    @Test fun storage() {
        assertEquals(DisclosureCore.Kind.STORAGE,
            DisclosureCore.forPermissions(listOf("android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE")))
    }

    @Test fun notificationsNeedNoDisclosure() {
        assertNull(DisclosureCore.forPermissions(listOf("android.permission.POST_NOTIFICATIONS")))
        assertNull(DisclosureCore.forPermissions(emptyList()))
    }

    @Test fun onlyWhileNotGranted() {
        assertTrue(DisclosureCore.needed(false))
        assertFalse(DisclosureCore.needed(true))
    }

    @Test fun resourceKeysAreStable() {
        assertEquals("disclosure_camera_mic_title", DisclosureCore.titleKey(DisclosureCore.Kind.CAMERA_MIC))
        assertEquals("disclosure_full_screen_body", DisclosureCore.bodyKey(DisclosureCore.Kind.FULL_SCREEN))
    }

    @Test fun installingUpdatesHasItsOwnDisclosure() {
        assertEquals(DisclosureCore.Kind.INSTALL_UPDATES, DisclosureCore.forInstallPackages())
        assertEquals("disclosure_install_updates_title", DisclosureCore.titleKey(DisclosureCore.Kind.INSTALL_UPDATES))
        assertEquals("disclosure_install_updates_body", DisclosureCore.bodyKey(DisclosureCore.Kind.INSTALL_UPDATES))
        // Runtime-permission lookups never map to it: it is special access, not a runtime permission.
        assertNull(DisclosureCore.forPermissions(listOf("android.permission.REQUEST_INSTALL_PACKAGES")))
    }

    @Test fun everyKindHasUniqueResourceKeys() {
        val keys = DisclosureCore.Kind.values().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
