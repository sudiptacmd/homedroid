package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisclosureCoreTest {
    @Test fun onlyWhileNotGranted() {
        assertTrue(DisclosureCore.needed(false))
        assertFalse(DisclosureCore.needed(true))
    }

    @Test fun installingUpdatesHasItsOwnDisclosure() {
        assertEquals(DisclosureCore.Kind.INSTALL_UPDATES, DisclosureCore.forInstallPackages())
    }

    @Test fun everyKindHasUniqueResourceKeys() {
        val keys = DisclosureCore.Kind.values().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
