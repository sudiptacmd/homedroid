package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class CaddyConfigCoreTest {
    private val sock = "/data/user/0/dev.homedroid/files/run/caddy-admin.sock"

    @Test fun defaultAdminIsUnixSocketNotTcp() {
        val cfg = CaddyConfigCore.default(sock)
        assertTrue(cfg.contains("admin unix/$sock|0600"))
        assertFalse(cfg.contains("2019"))
        assertFalse(Regex("""admin\s+(\S*:\d+|localhost|127\.)""").containsMatchIn(cfg))
    }

    @Test fun envAndCliUseSocket() {
        assertEquals(mapOf("CADDY_ADMIN" to "unix/$sock|0600"), CaddyConfigCore.env(sock))
        assertEquals("unix/$sock", CaddyConfigCore.cliAddress(sock))
    }

    @Test fun launchPreparesSocketDirAndRemovesStaleSocket() {
        val cmd = CaddyConfigCore.launch(sock, listOf("caddy", "run"))
        assertEquals(listOf("/system/bin/sh", "-c"), cmd.take(2))
        assertTrue(cmd[2].contains("mkdir -p") && cmd[2].contains("rm -f") && cmd[2].contains("chmod 700"))
        assertEquals(listOf("sh", sock, "caddy", "run"), cmd.drop(3))
    }

    @Test fun migratesLegacyTcpAdminLine() {
        val old = "{\n\tadmin 127.0.0.1:2019\n\tauto_https off\n}\n:8080 {\n}\n"
        val new = CaddyConfigCore.migrate(old, sock)!!
        assertTrue(new.contains("\tadmin unix/$sock|0600\n"))
        assertFalse(new.contains("2019"))
        assertTrue(new.contains("auto_https off"))
        assertTrue(CaddyConfigCore.migrate("{\n\tadmin localhost:2019\n}\n", sock)!!.contains("unix/"))
    }

    @Test fun migrateLeavesOtherConfigsAlone() {
        assertNull(CaddyConfigCore.migrate(CaddyConfigCore.default(sock), sock))
        assertNull(CaddyConfigCore.migrate("{\n\tadmin off\n}\n", sock))
        assertNull(CaddyConfigCore.migrate(":8080 {\n}\n", sock))
    }
}
