package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Git access of a deployment: parsing, masking, exports — pure logic, tested off the phone. */
class GitAuthCoreTest {

    // --- parse -------------------------------------------------------------------------------

    @Test fun parseDefaultsToNoAuth() {
        val a = GitAuthCore.parse(JSONObject(), "https://github.com/you/repo")
        assertEquals("none", a.kind)
        assertEquals("", a.user)
        assertEquals("", a.secret)
        assertEquals("", a.key)
        assertEquals(GitAuthCore.Auth(), a)
    }

    @Test fun parseTokenNeedsHttpsAndSecret() {
        val ok = GitAuthCore.parse(JSONObject().put("kind", "token").put("secret", "ghp_x"), "https://github.com/you/repo")
        assertEquals("token", ok.kind)
        // An ssh URL cannot carry a token; an empty secret is useless.
        assertFails("token access needs an https:// repository URL") {
            GitAuthCore.parse(JSONObject().put("kind", "token").put("secret", "t"), "git@github.com:you/repo.git")
        }
        assertFails("enter the access token") {
            GitAuthCore.parse(JSONObject().put("kind", "token"), "https://github.com/you/repo")
        }
    }

    @Test fun parsePasswordNeedsUserAndSecret() {
        val ok = GitAuthCore.parse(JSONObject().put("kind", "password").put("user", "sam").put("secret", "pw"), "https://git.example.com/sam/repo")
        assertEquals("sam", ok.user)
        assertFails("enter the username") { GitAuthCore.parse(JSONObject().put("kind", "password").put("secret", "pw"), "https://git.example.com/r") }
        assertFails("enter the password") { GitAuthCore.parse(JSONObject().put("kind", "password").put("user", "sam"), "https://git.example.com/r") }
    }

    @Test fun parseSshNeedsKeyMatchingTheUrl() {
        val key = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\ndef\n-----END OPENSSH PRIVATE KEY-----"
        val ok = GitAuthCore.parse(JSONObject().put("kind", "ssh").put("key", key), "git@github.com:you/repo.git")
        assertEquals(key.trim(), ok.key)
        assertEquals("", ok.user)
        assertFails("SSH access needs a git@ or ssh:// repository URL") {
            GitAuthCore.parse(JSONObject().put("kind", "ssh").put("key", key), "https://github.com/you/repo")
        }
        assertFails("paste an OpenSSH private key") {
            GitAuthCore.parse(JSONObject().put("kind", "ssh").put("key", "not a key"), "git@github.com:you/repo.git")
        }
    }

    @Test fun parseRejectsUnknownKinds() {
        assertFails("unknown Git access kind magic") {
            GitAuthCore.parse(JSONObject().put("kind", "magic"), "https://github.com/you/repo")
        }
    }

    // --- credentials in URLs ------------------------------------------------------------------

    @Test fun detectsAndStripsEmbeddedCredentials() {
        assertTrue(GitAuthCore.hasEmbeddedCredentials("https://user:ghp_x@github.com/you/repo"))
        assertTrue(GitAuthCore.hasEmbeddedCredentials("https://ghp_x@github.com/you/repo"))
        assertFalse(GitAuthCore.hasEmbeddedCredentials("https://github.com/you/repo"))
        assertFalse(GitAuthCore.hasEmbeddedCredentials("git@github.com:you/repo.git"))
        assertEquals("https://github.com/you/repo", GitAuthCore.sanitize("https://user:ghp_x@github.com/you/repo"))
        assertEquals("https://github.com/you/repo", GitAuthCore.sanitize("https://ghp_x@github.com/you/repo"))
    }

    @Test fun authUrlEncodesCredentials() {
        assertEquals("https://sam:pw@github.com/you/repo",
            GitAuthCore.authUrl("sam", "pw", "https://github.com/you/repo"))
        // Spaces and special characters must not break the URL apart.
        assertEquals("https://sam:pa%20ss%2Fwo%2Brd@github.com/you/repo",
            GitAuthCore.authUrl("sam", "pa ss/wo+rd", "https://github.com/you/repo"))
        assertEquals("https://tok@github.com/you/repo",
            GitAuthCore.authUrl("", "tok", "https://github.com/you/repo"))
    }

    // --- build environment --------------------------------------------------------------------

    @Test fun envCarriesCredentialsOutsideTheScriptText() {
        val repo = GitAuthCore.env(GitAuthCore.Auth("token", "", "ghp_x"), "https://github.com/you/repo")
        assertEquals("https://ghp_x@github.com/you/repo", repo["REPO_AUTH"])
        assertTrue("no secret is passed for kind none", GitAuthCore.env(GitAuthCore.Auth(), "https://github.com/you/repo").isEmpty())
        val key = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----"
        assertEquals(key, GitAuthCore.env(GitAuthCore.Auth("ssh", key = key), "git@github.com:you/repo.git")["GIT_SSH_KEY"])
    }

    @Test fun envRebuildsALegacyUrlAroundItsCleanForm() {
        // A repo that still carries the old token in the URL: the authenticated URL gets the
        // new secret, not the old one, and the clean URL stays what the remote is set to.
        val env = GitAuthCore.env(GitAuthCore.Auth("token", "sam", "new"), "https://old:tok@github.com/you/repo")
        assertEquals("https://sam:new@github.com/you/repo", env["REPO_AUTH"])
    }

    @Test fun sshSetupInstallsTheKeyAndStaysOutOfTheWayWithoutOne() {
        val s = GitAuthCore.SSH_SETUP
        assertTrue(s.contains("GIT_SSH_KEY"))
        assertTrue(s.contains("chmod 600"))
        assertTrue(s.contains("StrictHostKeyChecking=accept-new"))
        assertTrue(GitAuthCore.AUTH_URL_SHELL.contains("REPO_AUTH"))
    }

    // --- export -------------------------------------------------------------------------------

    @Test fun exportKeepsSettingsButNeverSecrets() {
        val key = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----"
        val d = Deploy(
            id = "site", name = "Site", repo = "https://user:ghp_x@github.com/you/repo", branch = "main", port = 3000,
            runtime = "node", build = "npm run build", start = "npm start",
            env = mapOf("API_URL" to "https://api", "SECRET_KEY" to "hunter2"),
            authKind = "token", authUser = "user", authSecret = "ghp_x",
            autoDeploy = true, pipeline = listOf(PipelineStep("test", "npm test")),
        )
        val e = GitAuthCore.exportJson(d)
        assertEquals("homedroid-deploy-settings", e.getString("kind"))
        assertEquals(1, e.getInt("version"))
        assertEquals("Site", e.getString("name"))
        assertEquals("https://github.com/you/repo", e.getString("repo"))
        assertEquals("main", e.getString("branch"))
        assertEquals(3000, e.getInt("port"))
        assertEquals("node", e.getString("runtime"))
        assertEquals(true, e.getBoolean("autoDeploy"))
        assertEquals(listOf("API_URL", "SECRET_KEY"), e.getJSONArray("envKeys").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("token", e.getJSONObject("auth").getString("kind"))
        assertEquals("user", e.getJSONObject("auth").getString("user"))
        // Every secret stays out of the file.
        val text = e.toString()
        for (secret in listOf("ghp_x", "hunter2", "https://api", "PRIVATE KEY", "tokenHash", "webhookSecret")) {
            assertFalse("export leaked $secret", text.contains(secret))
        }
        assertFalse(e.has("hooks"))
        assertTrue(e.getJSONArray("pipeline").length() == 1)
    }

    @Test fun exportOfAnUploadHasNoRepo() {
        val d = Deploy(id = "up", name = "Up", repo = "", branch = "main", port = 3000, runtime = "auto",
            build = "", start = "", env = emptyMap(), autoDeploy = false, source = "upload")
        val e = GitAuthCore.exportJson(d)
        assertEquals("", e.getString("repo"))
        assertEquals("upload", e.getString("source"))
        assertEquals("none", e.getJSONObject("auth").getString("kind"))
    }

    // --- round trip through stored JSON ---------------------------------------------------------

    @Test fun storedJsonCarriesAuthAndSurvivesLegacyFiles() {
        // A stored deploy from before auth existed still parses, with no auth.
        val legacy = JSONObject()
            .put("id", "old").put("name", "Old").put("repo", "https://tok@github.com/you/repo").put("branch", "main")
            .put("port", 3000).put("runtime", "node").put("build", "").put("start", "").put("env", JSONObject())
            .put("autoDeploy", false).put("source", "git").put("replicated", false).put("replica", false)
        val d = toStoredJson(legacy)
        assertEquals("none", d.authKind)
        assertEquals("", d.authSecret)
        assertEquals("https://tok@github.com/you/repo", d.repo)
        assertEquals(GitAuthCore.Auth(), d.auth)
        // A stored deploy with auth keeps it across the round trip.
        val full = legacy.put("auth", JSONObject().put("kind", "password").put("user", "sam").put("secret", "pw").put("key", ""))
        val withAuth = toStoredJson(full)
        assertEquals(GitAuthCore.Auth("password", "sam", "pw", ""), withAuth.auth)
    }

    /** Builds a Deploy the way [Deploys.parse] does, without the Android Context it also needs. */
    private fun toStoredJson(o: JSONObject): Deploy = Deploy(
        id = o.getString("id"), name = o.getString("name"), repo = o.optString("repo"), branch = o.getString("branch"),
        port = o.getInt("port"), runtime = o.optString("runtime", "auto"), build = o.optString("build"),
        start = o.optString("start"),
        env = o.optJSONObject("env")?.let { e -> e.keys().asSequence().associateWith { e.getString(it) } }.orEmpty(),
        authKind = o.optJSONObject("auth")?.optString("kind")?.ifEmpty { "none" } ?: "none",
        authUser = o.optJSONObject("auth")?.optString("user")?.trim().orEmpty(),
        authSecret = o.optJSONObject("auth")?.optString("secret").orEmpty(),
        sshKey = o.optJSONObject("auth")?.optString("key").orEmpty(),
        autoDeploy = o.optBoolean("autoDeploy"), source = o.optString("source", "git").ifEmpty { "git" },
        replicated = o.optBoolean("replicated"), replica = o.optBoolean("replica"),
        pipeline = Pipelines.parse(o.opt("pipeline")),
    )

    private fun assertFails(message: String, block: () -> Unit) {
        val e = try { block(); null } catch (x: IllegalArgumentException) { x }
        assertTrue("expected failure: $message", e != null && e.message?.contains(message) == true)
    }
}
