package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class CaddyConfigCoreTest {
    @Test fun defaultAdminAddressUsesNumericLoopback() {
        assertTrue(CaddyConfigCore.DEFAULT.contains("admin 127.0.0.1:2019"))
        assertFalse(CaddyConfigCore.DEFAULT.contains("admin localhost:2019"))
    }

    @Test fun exactLegacyDefaultIsMigrated() {
        val oldDefault = """
            {
            	# Ports < 1024 need root and public TLS is terminated by the Cloudflare tunnel.
            	auto_https off
            }

            :8080 {
            	root * {${'$'}HOME}/www
            	encode gzip
            	file_server
            }
        """.trimIndent() + "\n"

        assertEquals(CaddyConfigCore.DEFAULT, CaddyConfigCore.upgradeLegacyDefault(oldDefault))
    }

    @Test fun customizedCaddyfileIsNotRewritten() {
        val custom = CaddyConfigCore.DEFAULT.replace("127.0.0.1", "0.0.0.0")
        assertNull(CaddyConfigCore.upgradeLegacyDefault(custom))
        assertNull(CaddyConfigCore.upgradeLegacyDefault(CaddyConfigCore.DEFAULT))
    }
}
