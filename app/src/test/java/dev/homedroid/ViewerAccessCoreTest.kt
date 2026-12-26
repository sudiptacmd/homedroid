package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ViewerAccessCoreTest {
    private fun ok(method: String, path: String, query: Map<String, String> = emptyMap()) =
        ViewerAccessCore.allowed(method, path, query)

    @Test fun readOnlyGetsAreAllowed() {
        listOf("status", "overview", "modules", "job", "services", "deploys", "settings", "update", "session").forEach {
            assertTrue(it, ok("GET", "/api/$it"))
        }
        assertTrue("a viewer can sign out", ok("POST", "/api/logout"))
    }

    @Test fun portForwardingIsInvisibleToViewers() {
        for (m in listOf("GET", "POST", "DELETE")) {
            assertFalse(m, ok(m, "/api/port-forwards"))
            assertFalse(m, ok(m, "/api/port-forwards/ab12cd34"))
        }
    }

    @Test fun everyOtherMethodIsDenied() {
        for (m in listOf("POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "get")) {
            listOf("status", "overview", "modules", "settings", "deploys").forEach { assertFalse("$m $it", ok(m, "/api/$it")) }
        }
        assertFalse(ok("GET", "/api/logout"))
        assertFalse(ok("PUT", "/api/logout"))
    }

    @Test fun stateChangingAndPrivateEndpointsAreDenied() {
        val paths = listOf(
            "settings/viewer-password", "modules/check-updates", "modules/update-all", "modules/jellyfin/install", "modules/jellyfin/connection",
            "modules/jellyfin/export", "modules/minecraft/server", "modules/minecraft/versions", "services/web/logs", "services/web/restart",
            "server/restart", "terminal", "files", "files/storage/a.txt", "ssh/keys", "ssh/sessions", "tailscale", "tailscale/login",
            "ai", "ai/keys", "ai/routines", "mcp", "mcp/token", "mcp/settings", "db", "docs", "mail", "mail/accounts", "domains", "ddns",
            "firewall", "network", "wol", "battery-guard", "repeater", "camera", "cluster", "cluster/pair", "cluster/leave",
            "nodes/abc/status", "nodes/abc/terminal", "nodes/abc/files", "deploys/x/config", "deploys/x/deploy", "diagnostics",
            "ui/prefs", "desktop/computers", "macropads", "login", "unknown", "",
            "ir", "ir/transmit", "ir/settings", "modules/ir/enable", "modules/ir/disable", "modules/tailscale/disable",
        )
        paths.forEach { p ->
            assertFalse("GET $p", ok("GET", "/api/$p"))
            assertFalse("POST $p", ok("POST", "/api/$p"))
            assertFalse("DELETE $p", ok("DELETE", "/api/$p"))
        }
    }

    @Test fun getsThatStartWorkAreDenied() {
        assertFalse(ok("GET", "/api/modules", mapOf("check" to "1")))
        assertFalse(ok("GET", "/api/modules", mapOf("check" to "")))
        assertFalse(ok("GET", "/api/update", mapOf("refresh" to "1")))
        assertTrue(ok("GET", "/api/modules", mapOf("other" to "1")))
    }

    @Test fun lookalikePathsAreDenied() {
        listOf("/api/status/", "/api//status", "/api/status/x", "/api/Status", "/api/modules/", "/api/./status",
            "/api/%73tatus", "/status", "/api", "/api/", "/mcp", "/hooks/deploy/x", "/desktop/v1/x").forEach {
            assertFalse(it, ok("GET", it))
        }
    }

    private fun redacted(path: String, json: String) = String(ViewerAccessCore.redact(path, json.toByteArray())!!)

    @Test fun modulesLoseGeneratedLoginsAndTailscaleSecrets() {
        val body = JSONObject()
            .put("core", JSONArray().put(JSONObject().put("id", "tailscale").put("name", "Tailscale")
                .put("tailscale", JSONObject().put("hasAuthKey", true).put("status", JSONObject().put("authUrl", "https://login.tailscale.com/a/secret")
                    .put("vpnConflict", JSONObject().put("address", "100.90.80.70").put("key", "conflictLoggedIn"))))))
            .put("apps", JSONArray().put(JSONObject().put("id", "vaultwarden").put("name", "Vaultwarden")
                .put("notice", "Admin token: abcd").put("setupNotice", "Password: hunter2hunter2").put("loginSetup", JSONObject().put("pending", true))
                .put("hasConnection", true).put("state", "running")))
            .put("job", JSONObject().put("title", "Installing").put("running", true).put("log", JSONArray().put("password=abc")))
        val out = JSONObject(redacted("/api/modules", body.toString()))
        val tailscale = out.getJSONArray("core").getJSONObject(0)
        assertFalse(tailscale.has("tailscale"))
        assertFalse("vpnConflict lives inside the stripped object", out.toString().contains("vpnConflict"))
        val app = out.getJSONArray("apps").getJSONObject(0)
        listOf("notice", "setupNotice", "loginSetup").forEach { assertFalse(it, app.has(it)) }
        assertTrue(app.getBoolean("hasConnection"))
        assertEquals("running", app.getString("state"))
        assertEquals(0, out.getJSONObject("job").getJSONArray("log").length())
        assertTrue(out.getJSONObject("job").getBoolean("running"))
        assertFalse(String(out.toString().toByteArray()).contains("hunter2"))
    }

    @Test fun overviewIsRedactedInEverySection() {
        val body = JSONObject()
            .put("status", JSONObject().put("model", "Pixel").put("role", "admin"))
            .put("modules", JSONObject().put("core", JSONArray()).put("apps", JSONArray().put(JSONObject().put("id", "a").put("notice", "pw: x"))))
            .put("deploys", JSONArray().put(JSONObject().put("id", "d").put("name", "site").put("env", JSONObject().put("API_KEY", "***"))
                .put("repo", "https://github.com/a/b").put("build", "npm i").put("start", "node x").put("hooks", JSONObject().put("deploy", "/hooks/deploy/d"))
                .put("state", "running")))
            .put("services", JSONArray())
        val out = JSONObject(redacted("/api/overview", body.toString()))
        assertEquals("viewer", out.getJSONObject("status").getString("role"))
        assertFalse(out.getJSONObject("modules").getJSONArray("apps").getJSONObject(0).has("notice"))
        val deploy = out.getJSONArray("deploys").getJSONObject(0)
        listOf("env", "repo", "build", "start", "hooks").forEach { assertFalse(it, deploy.has(it)) }
        assertEquals("running", deploy.getString("state"))
        assertEquals("site", deploy.getString("name"))
    }

    @Test fun deploysAndSettingsAreRedacted() {
        val deploys = redacted("/api/deploys", """[{"id":"d","env":{"A":"***"},"hasToken":true,"hasWebhookSecret":true,"pipeline":{"steps":[]},"error":"x","port":3000}]""")
        val d = JSONArray(deploys).getJSONObject(0)
        listOf("env", "hasToken", "hasWebhookSecret", "pipeline", "error").forEach { assertFalse(it, d.has(it)) }
        assertEquals(3000, d.getInt("port"))
        val settings = JSONObject(redacted("/api/settings", """{"sshPort":8022,"viewerPasswordSet":true,"dashboardPort":8800}"""))
        assertFalse(settings.has("viewerPasswordSet"))
        assertEquals(8022, settings.getInt("sshPort"))
    }

    @Test fun secretLookingKeysAreDroppedEverywhereAsLastResort() {
        val out = JSONObject(redacted("/api/services", """{"a":[{"apiKey":"k","dashboard_password":"p","clientSecret":"s","authKey":"a","token":"t","privateKey":"x","nested":{"ok":1,"mcpToken":"m"},"name":"web"}]}"""))
        val item = out.getJSONArray("a").getJSONObject(0)
        assertEquals(setOf("nested", "name"), item.keys().asSequence().toSet())
        assertEquals(setOf("ok"), item.getJSONObject("nested").keys().asSequence().toSet())
    }

    @Test fun nonJsonAnswersAreRefused() {
        assertNull(ViewerAccessCore.redact("/api/status", "plain text password".toByteArray()))
        assertNull(ViewerAccessCore.redact("/api/status", ByteArray(0)))
    }

    @Test fun passwordIsHashedSaltedAndVerified() {
        val hash = ViewerAccessCore.hashPassword("correct horse battery")
        assertFalse(hash.contains("correct horse"))
        assertTrue(hash.startsWith("pbkdf2-sha256\$"))
        assertTrue(ViewerAccessCore.verifyPassword("correct horse battery", hash))
        assertFalse(ViewerAccessCore.verifyPassword("correct horse batterY", hash))
        assertNotEquals("each hash has its own salt", hash, ViewerAccessCore.hashPassword("correct horse battery"))
        assertTrue(ViewerAccessCore.verifyPassword("abc", ViewerAccessCore.hashPassword("abc", ByteArray(16) { 1 })))
    }

    @Test fun malformedHashesMatchNothing() {
        listOf("", "x", "pbkdf2-sha256\$1\$zz\$zz", "pbkdf2-sha256\$0\$00\$00", "pbkdf2-sha256\$99999999\$00\$00", "plain\$1\$00\$00", "a\$b\$c")
            .forEach { assertFalse(it, ViewerAccessCore.verifyPassword("", it)) }
    }

    @Test fun viewerPasswordFollowsTheSameRulesAsAdminAndMustDiffer() {
        assertNull(ViewerAccessCore.passwordError("a-long-enough-pw", "admin-password-1"))
        assertNotNull("too short", ViewerAccessCore.passwordError("short", "admin-password-1"))
        assertNotNull("too long", ViewerAccessCore.passwordError("x".repeat(129), "admin-password-1"))
        assertNull(ViewerAccessCore.passwordError("x".repeat(128), "admin-password-1"))
        assertNotNull("control characters", ViewerAccessCore.passwordError("abcdefghijkl\n", "admin-password-1"))
        assertNotNull("same as admin", ViewerAccessCore.passwordError("admin-password-1", "admin-password-1"))
    }

    @Test fun adminPasswordCannotEqualViewerPassword() {
        val hash = ViewerAccessCore.hashPassword("viewer-password-1")
        assertTrue(ViewerAccessCore.clashesWithViewer("viewer-password-1", hash))
        assertFalse(ViewerAccessCore.clashesWithViewer("admin-password-1", hash))
        assertFalse("no viewer password means no clash", ViewerAccessCore.clashesWithViewer("anything-at-all", ""))
    }

    @Test fun pairingCodesOfModulesNeverReachAViewerOrAReadOnlyToken() {
        val later = System.currentTimeMillis() + 60_000L
        val omb = OpenMausBotCore.Status(pairedCount = 0, code = "PAIR-9999", url = "https://phone.ts.net:8799/pair#code=PAIR-9999", expiresAt = later)
        val t3 = T3CodeCore.Status(publishAuthCode = "DEV-CODE", requestCode = "REQ-CODE", pairToken = "PAIR-TOK",
            pairUrl = "https://phone.ts.net:3773/pair#token=PAIR-TOK", pairExpiresAt = later)
        val modules = JSONObject().put("core", JSONArray()).put("apps", JSONArray()
            .put(JSONObject().put("id", "openmausbot").put("openmausbot", omb.toJson()))
            .put(JSONObject().put("id", "t3code").put("t3code", t3.toJson())))
        val overview = JSONObject().put("status", JSONObject()).put("modules", JSONObject(modules.toString())).put("deploys", JSONArray())
        for ((path, body) in listOf("/api/modules" to modules, "/api/overview" to overview)) {
            assertTrue("the admin's answer has it", body.toString().contains("PAIR-9999"))
            val out = String(ViewerAccessCore.redact(path, body.toString().toByteArray())!!)
            for (code in listOf("PAIR-9999", "PAIR-TOK", "DEV-CODE", "REQ-CODE")) assertFalse("$path $code", out.contains(code))
        }
        val token = ApiTokensCore.Token("1", "ro", "read", "a".repeat(64), 1L, 0L)
        for (route in listOf("openmausbot/pair", "t3code/connect", "t3code/pair", "t3code/publish-only", "gentle-shell/server")) {
            assertFalse(route, ApiTokensCore.allows(token, "POST", "/api/modules/$route"))
        }
    }
}
