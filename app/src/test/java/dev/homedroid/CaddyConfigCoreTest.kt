package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class CaddyConfigCoreTest {
    @Test fun defaultAdminAddressUsesNumericLoopback() {
        assertTrue(CaddyConfigCore.DEFAULT.contains("admin 127.0.0.1:2019"))
        assertFalse(CaddyConfigCore.DEFAULT.contains("admin localhost:2019"))
    }

    @Test fun caddyProcessDefaultsToNumericLoopback() {
        assertEquals(mapOf("CADDY_ADMIN" to "127.0.0.1:2019"), CaddyConfigCore.ENV)
    }
}
