package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DirectLinksCoreTest {
    // The nav's data-tab values in dashboard.html, minus "mcp".
    private val navTabs = setOf(
        "overview", "modules", "deploys", "mail", "files", "databases", "documents", "network",
        "wol", "ir", "domains", "request-logs", "ddns", "firewall", "port-forwarding", "repeater", "camera", "cameras",
        "cluster", "desktop", "battery", "backups", "ai", "ssh", "root", "settings",
    )

    @Test fun everyDashboardMenuHasAPath() {
        assertEquals(navTabs, DirectLinksCore.TABS)
    }

    @Test fun mcpIsNotADirectLink() {
        assertFalse("mcp" in DirectLinksCore.TABS)
        assertNull(DirectLinksCore.tabForPath("/mcp"))
        assertNull(DirectLinksCore.tabForPath("/mcp/"))
    }

    @Test fun pathsMapBackToTheirMenu() {
        for (tab in navTabs) assertEquals(tab, DirectLinksCore.tabForPath("/$tab"))
        assertEquals("ai", DirectLinksCore.tabForPath("/ai"))
        assertEquals("files", DirectLinksCore.tabForPath("/files"))
        assertEquals("request-logs", DirectLinksCore.tabForPath("/request-logs"))
        assertEquals("overview", DirectLinksCore.tabForPath("/overview"))
    }

    @Test fun oneTrailingSlashIsTolerated() {
        for (tab in navTabs) assertEquals(tab, DirectLinksCore.tabForPath("/$tab/"))
        assertEquals("ai", DirectLinksCore.tabForPath("/ai/"))
        assertNull(DirectLinksCore.tabForPath("/ai//"))
        assertNull(DirectLinksCore.tabForPath("//ai"))
    }

    @Test fun otherPathsOpenNothing() {
        for (path in listOf("", "/", "//", "/index.html", "/dashboard.html", "/ai/messages", "/nope", "/share",
            "/API", "/AI", "/ai%20", "/api/status", "/desktop/v1/session", "/hooks/deploy")) {
            assertNull(path, DirectLinksCore.tabForPath(path))
        }
    }
}
