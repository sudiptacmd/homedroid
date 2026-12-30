package dev.homedroid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatePolicyCoreTest {
    @Test fun jdownloaderIsAlwaysUnauthenticated() {
        assertFalse(GatePolicyCore.enabled("jdownloader2", emptySet()))
        assertFalse(GatePolicyCore.enabled("jdownloader2", setOf("syncthing")))
        assertFalse(GatePolicyCore.canEnable("jdownloader2"))
    }

    @Test fun otherModulesStillRespectTheirLoginSetting() {
        assertTrue(GatePolicyCore.enabled("syncthing", emptySet()))
        assertFalse(GatePolicyCore.enabled("syncthing", setOf("syncthing")))
        assertTrue(GatePolicyCore.canEnable("syncthing"))
    }
}
