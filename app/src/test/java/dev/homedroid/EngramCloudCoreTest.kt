package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class EngramCloudCoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `missing secrets file is created once, with no temporary file left`() {
        val file = File(tmp.root, "data/cloud-secrets.json")
        assertEquals(EngramCloudCore.SecretsFile.Missing, EngramCloudCore.readSecretsFile(file))

        val created = EngramCloudCore.loadOrCreateSecrets(file)

        assertEquals(created, EngramCloudCore.Secrets.fromJson(file.readText()))
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test
    fun `secrets file is readable only by its owner`() {
        assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews())
        val file = File(tmp.root, "cloud-secrets.json")
        EngramCloudCore.loadOrCreateSecrets(file)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
    }

    @Test
    fun `valid secrets file is returned without being rewritten`() {
        val file = tmp.newFile("cloud-secrets.json")
        val saved = EngramCloudCore.Secrets.generate()
        val original = saved.toJson().toString().toByteArray()
        file.writeBytes(original)

        val loaded = EngramCloudCore.loadOrCreateSecrets(file) { throw AssertionError("must not generate") }

        assertEquals(saved, loaded)
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `corrupt secrets file fails closed and keeps its bytes`() {
        val valid = EngramCloudCore.Secrets.generate().toJson().toString()
        val file = tmp.newFile("cloud-secrets.json")
        for (raw in listOf("", "not json", "{}", valid.dropLast(20))) {
            file.writeText(raw)
            assertTrue(EngramCloudCore.readSecretsFile(file) is EngramCloudCore.SecretsFile.Corrupt)
            assertThrows(IOException::class.java) {
                EngramCloudCore.loadOrCreateSecrets(file) { throw AssertionError("must not generate") }
            }
            assertEquals(raw, file.readText())
        }
    }

    @Test
    fun `unreadable secrets path fails closed`() {
        val path = tmp.newFolder("cloud-secrets.json")
        assertThrows(IOException::class.java) { EngramCloudCore.loadOrCreateSecrets(path) }
        assertTrue(path.isDirectory)
    }

    @Test
    fun `activeServiceNames switches between local-only and cloud daemons`() {
        assertEquals(listOf("gentle-engram"), EngramCloudCore.activeServiceNames(false))
        assertEquals(
            listOf("gentle-engram", "gentle-engram-postgres", "gentle-engram-cloud"),
            EngramCloudCore.activeServiceNames(true),
        )
        assertTrue(EngramCloudCore.needsSysvipc("gentle-engram-postgres"))
        assertFalse(EngramCloudCore.needsSysvipc("gentle-engram"))
        assertFalse(EngramCloudCore.needsSysvipc("gentle-engram-cloud"))
    }

    @Test
    fun `secrets generate distinct strong tokens and round-trip through JSON`() {
        val s = EngramCloudCore.Secrets.generate()
        assertEquals(48, s.pgPassword.length)
        assertEquals(64, s.cloudToken.length)
        assertEquals(64, s.jwtSecret.length)
        assertEquals(64, s.adminToken.length)
        assertEquals(64, s.tokenPepper.length)
        assertNotEquals(s.jwtSecret, s.tokenPepper)
        assertNotEquals(s.cloudToken, s.adminToken)

        val parsed = EngramCloudCore.Secrets.fromJson(s.toJson().toString())
        assertEquals(s, parsed)
    }

    @Test
    fun `secrets reject short or colliding jwt and pepper values`() {
        val s = EngramCloudCore.Secrets.generate()
        assertNull(EngramCloudCore.Secrets.fromJson("not json"))
        assertNull(EngramCloudCore.Secrets.fromJson(s.copy(tokenPepper = s.jwtSecret).toJson().toString()))
        assertNull(EngramCloudCore.Secrets.fromJson(s.copy(cloudToken = "short").toJson().toString()))
    }

    @Test
    fun `normalizeAllowedProjects accepts wildcard and deduplicated project slugs`() {
        assertEquals("*", EngramCloudCore.normalizeAllowedProjects("*"))
        assertEquals("*", EngramCloudCore.normalizeAllowedProjects("  *  "))
        assertEquals("test-sync", EngramCloudCore.normalizeAllowedProjects("test-sync"))
        assertEquals(
            "homedroid,kanvas,org/app:1",
            EngramCloudCore.normalizeAllowedProjects(" homedroid, kanvas\nhomedroid  org/app:1 "),
        )
        assertNull(EngramCloudCore.normalizeAllowedProjects(""))
        assertNull(EngramCloudCore.normalizeAllowedProjects("   "))
        assertNull(EngramCloudCore.normalizeAllowedProjects("*,homedroid"))
        assertNull(EngramCloudCore.normalizeAllowedProjects("-leading-dash"))
        assertNull(EngramCloudCore.normalizeAllowedProjects("bad;rm -rf /"))
        assertNull(EngramCloudCore.normalizeAllowedProjects("a".repeat(EngramCloudCore.MAX_PROJECTS_LEN + 1)))
    }

    @Test
    fun `normalizeProject rejects wildcard and unsafe names`() {
        assertEquals("test-sync", EngramCloudCore.normalizeProject(" test-sync "))
        assertNull(EngramCloudCore.normalizeProject("*"))
        assertNull(EngramCloudCore.normalizeProject(""))
        assertNull(EngramCloudCore.normalizeProject("-flag"))
        assertNull(EngramCloudCore.normalizeProject("two words"))
        assertNull(EngramCloudCore.normalizeProject("a;b"))
    }

    @Test
    fun `parseSettings validates types and forces tailscale and autosync off when cloud is disabled`() {
        val current = EngramCloudCore.Settings(
            enabled = true,
            tailscaleOn = true,
            allowedProjects = "homedroid",
            localAutosync = true,
        )
        val disabled = EngramCloudCore.parseSettings("""{"enabled":false}""", current)
        assertFalse(disabled.enabled)
        assertFalse(disabled.tailscaleOn)
        assertFalse(disabled.localAutosync)
        assertEquals("homedroid", disabled.allowedProjects)

        val updated = EngramCloudCore.parseSettings(
            """{"enabled":true,"tailscaleOn":true,"allowedProjects":"test-sync, homedroid","localAutosync":false}""",
            EngramCloudCore.Settings(),
        )
        assertTrue(updated.enabled)
        assertTrue(updated.tailscaleOn)
        assertEquals("test-sync,homedroid", updated.allowedProjects)
        assertFalse(updated.localAutosync)

        assertThrows(IllegalArgumentException::class.java) {
            EngramCloudCore.parseSettings("""{"enabled":true,"tailscaleOn":false,"localAutosync":true}""", EngramCloudCore.Settings())
        }
        assertThrows(IllegalArgumentException::class.java) {
            EngramCloudCore.parseSettings("""{"enabled":"yes"}""", current)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EngramCloudCore.parseSettings("""{"allowedProjects":"bad;cmd"}""", current)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EngramCloudCore.parseSettings("not-json", current)
        }
    }

    @Test
    fun `tailnet route helper adds and removes only gentle-engram-cloud`() {
        val base = TailscaleServeCore.routesJson(listOf(T3CodeCore.ROUTE))
        assertFalse(EngramCloudCore.tailnetOn(base))
        val withCloud = EngramCloudCore.withTailnetRoute(base, true)
        assertTrue(EngramCloudCore.tailnetOn(withCloud))
        assertTrue(T3CodeCore.tailnetOn(withCloud))

        val withoutCloud = EngramCloudCore.withTailnetRoute(withCloud, false)
        assertFalse(EngramCloudCore.tailnetOn(withoutCloud))
        assertTrue(T3CodeCore.tailnetOn(withoutCloud))
    }

    @Test
    fun `cloudServeEnv wires Postgres DSN, auth tokens, pepper, and allowlist deterministically`() {
        val s = EngramCloudCore.Secrets.generate()
        val env = EngramCloudCore.cloudServeEnv(s, "homedroid, test-sync")
        assertEquals("postgres://engram:${s.pgPassword}@127.0.0.1:5434/engram_cloud?sslmode=disable", env["ENGRAM_DATABASE_URL"])
        assertEquals("127.0.0.1", env["ENGRAM_CLOUD_HOST"])
        assertEquals("18080", env["ENGRAM_PORT"])
        assertEquals(s.cloudToken, env["ENGRAM_CLOUD_TOKEN"])
        assertEquals(s.jwtSecret, env["ENGRAM_JWT_SECRET"])
        assertEquals(s.adminToken, env["ENGRAM_CLOUD_ADMIN"])
        assertEquals(s.tokenPepper, env["ENGRAM_CLOUD_TOKEN_PEPPER"])
        assertEquals("homedroid,test-sync", env["ENGRAM_CLOUD_ALLOWED_PROJECTS"])
    }

    @Test
    fun `postgresMode keeps existing data dedicated and otherwise reuses the shared module`() {
        // A layout no marker, the module installed and on: share it.
        assertEquals(
            EngramCloudCore.PostgresMode.SHARED,
            EngramCloudCore.postgresMode(sharedModuleInstalled = true, sharedModuleEnabled = true, sharedMarkerExists = false, legacyDataExists = false),
        )
        // The marker is sticky while the module is paused, so projects never split into two databases.
        assertEquals(
            EngramCloudCore.PostgresMode.SHARED,
            EngramCloudCore.postgresMode(sharedModuleInstalled = false, sharedModuleEnabled = false, sharedMarkerExists = true, legacyDataExists = false),
        )
        // Engram Cloud's own PGDATA always wins.
        assertEquals(
            EngramCloudCore.PostgresMode.DEDICATED,
            EngramCloudCore.postgresMode(sharedModuleInstalled = true, sharedModuleEnabled = true, sharedMarkerExists = true, legacyDataExists = true),
        )
        assertEquals(
            EngramCloudCore.PostgresMode.DEDICATED,
            EngramCloudCore.postgresMode(sharedModuleInstalled = false, sharedModuleEnabled = true, sharedMarkerExists = false, legacyDataExists = false),
        )
        assertEquals(
            EngramCloudCore.PostgresMode.DEDICATED,
            EngramCloudCore.postgresMode(sharedModuleInstalled = true, sharedModuleEnabled = false, sharedMarkerExists = false, legacyDataExists = false),
        )
    }

    @Test
    fun `activeServiceNames drops Engram's own PostgreSQL daemon when it shares the module`() {
        assertEquals(
            listOf("gentle-engram", "gentle-engram-cloud"),
            EngramCloudCore.activeServiceNames(cloudEnabled = true, sharedPostgres = true),
        )
        assertEquals(EngramCloudCore.ALL_SERVICE_NAMES, EngramCloudCore.activeServiceNames(cloudEnabled = true))
        assertEquals(listOf("gentle-engram"), EngramCloudCore.activeServiceNames(cloudEnabled = false, sharedPostgres = true))
    }

    @Test
    fun `activeServiceNames stops tracking the Cloud daemon while the shared module is away`() {
        // Services.enabled leaves the Cloud daemon out while `postgresql` is paused or uninstalled,
        // so the local engram serve on :7437 is the only daemon left to report.
        assertEquals(
            listOf("gentle-engram"),
            EngramCloudCore.activeServiceNames(
                cloudEnabled = true,
                sharedPostgres = true,
                sharedPostgresReady = false,
            ),
        )
        // The readiness flag only matters for the shared layout.
        assertEquals(
            EngramCloudCore.ALL_SERVICE_NAMES,
            EngramCloudCore.activeServiceNames(cloudEnabled = true, sharedPostgres = false, sharedPostgresReady = false),
        )
    }

    @Test
    fun `databaseUrl takes the shared module port`() {
        val s = EngramCloudCore.Secrets.generate()
        assertEquals(
            "postgres://engram:${s.pgPassword}@127.0.0.1:5434/engram_cloud?sslmode=disable",
            EngramCloudCore.databaseUrl(s.pgPassword),
        )
        assertEquals(
            "postgres://engram:${s.pgPassword}@127.0.0.1:5432/engram_cloud?sslmode=disable",
            EngramCloudCore.databaseUrl(s.pgPassword, EngramCloudCore.SHARED_POSTGRES_PORT),
        )
    }

    @Test
    fun `shared cloud serve provisions the module on 5432 without putting a password in argv`() {
        val shared = EngramCloudCore.cloudServeCommand(EngramCloudCore.SHARED_POSTGRES_PORT, sharedPostgres = true).joinToString("\n")
        assertTrue(shared.contains("pg_isready -h 127.0.0.1 -p 5432 -U postgres"))
        assertFalse(shared.contains("5434"))
        assertTrue(shared.contains("psql -h 127.0.0.1 -p 5432 -U postgres -d postgres -v ON_ERROR_STOP=1"))
        assertTrue(shared.contains("SELECT 1 FROM pg_roles WHERE rolname='engram'"))
        assertTrue(shared.contains("CREATE ROLE engram LOGIN"))
        // The admin password comes from its bound file, not from an `env -i` argument.
        assertTrue(shared.contains("tr -d '\\r\\n' < ${EngramCloudCore.SHARED_POSTGRES_SECRET_GUEST}"))
        assertFalse(shared.contains("ENGRAM_PG_ADMIN_PASSWORD"))
        // Engram's own password is read out of the DSN, escaped, and only ever given to psql in a file.
        assertTrue(shared.contains("sed -n 's|^postgres://[^:]*:\\([^@]*\\)@.*|\\1|p'"))
        assertTrue(shared.contains("pw_sql=\$(printf '%s' \"\$engram_pw\" | sed \"s/'/''/g\")"))
        assertTrue(shared.contains("cloud_sql -f \"\$sqlf\""))
        assertTrue(shared.contains("trap 'rm -f \"\$sqlf\"' EXIT"))
        assertTrue(shared.contains("ALTER ROLE engram WITH LOGIN PASSWORD '%s';"))
        assertFalse("psql must never carry a password in argv", shared.contains("-v pw="))
        assertFalse("psql must never receive the password inline", shared.contains("PASSWORD '\$engram_pw'"))
        assertTrue(shared.contains("CREATE DATABASE engram_cloud OWNER engram"))
        // Provisioning must fail loudly instead of starting Engram against a database it cannot reach.
        val provisioning = shared.substringAfter("cloud_sql() {")
        assertFalse("no swallowed psql failure", provisioning.contains("|| true"))
        assertFalse(shared.contains("ENGRAM_PG_PASSWORD"))
        // Engram starts without the module's admin password.
        assertTrue(shared.contains("unset admin_pw engram_pw pw_sql PGPASSWORD"))
        assertTrue(shared.indexOf("unset admin_pw") < shared.indexOf("exec \"\$bin\" cloud serve"))
        assertTrue(shared.contains("cloud serve"))

        // Dedicated mode keeps its own port and never touches the module's role or database.
        val dedicated = EngramCloudCore.cloudServeCommand().joinToString("\n")
        assertTrue(dedicated.contains("pg_isready -h 127.0.0.1 -p 5434 -U engram -d engram_cloud"))
        assertFalse(dedicated.contains("CREATE ROLE"))
        assertFalse(dedicated.contains("ENGRAM_PG_ADMIN_PASSWORD"))
        assertFalse(dedicated.contains(EngramCloudCore.SHARED_POSTGRES_SECRET_GUEST))
    }

    @Test
    fun `cloudServeEnv points at the shared module and carries no password outside the DSN`() {
        val s = EngramCloudCore.Secrets.generate()
        val shared = EngramCloudCore.cloudServeEnv(s, "test-sync", sharedPostgres = true)
        assertEquals("postgres://engram:${s.pgPassword}@127.0.0.1:5432/engram_cloud?sslmode=disable", shared["ENGRAM_DATABASE_URL"])
        assertEquals(s.cloudToken, shared["ENGRAM_CLOUD_TOKEN"])
        // `env -i` values land in proot's command line, so neither password may be shipped as one.
        assertNull(shared["ENGRAM_PG_ADMIN_PASSWORD"])
        assertNull(shared["ENGRAM_PG_PASSWORD"])
        assertTrue(shared.keys.none { it.startsWith("ENGRAM_PG_") })

        val dedicated = EngramCloudCore.cloudServeEnv(s, "test-sync")
        assertEquals("postgres://engram:${s.pgPassword}@127.0.0.1:5434/engram_cloud?sslmode=disable", dedicated["ENGRAM_DATABASE_URL"])
        assertNull(dedicated["ENGRAM_PG_ADMIN_PASSWORD"])
        assertNull(dedicated["ENGRAM_PG_PASSWORD"])
    }

    @Test
    fun `status JSON reports whether PostgreSQL is shared, still without secrets`() {
        val shared = EngramCloudCore.Status(enabled = true, postgresState = "running", sharedPostgres = true).toJson()
        assertTrue(shared.getBoolean("sharedPostgres"))
        assertEquals("running", shared.getString("postgresState"))
        assertFalse(EngramCloudCore.Status().toJson().getBoolean("sharedPostgres"))
        assertFalse(shared.has("pgPassword"))
        assertFalse(shared.has("ENGRAM_PG_ADMIN_PASSWORD"))
    }

    @Test
    fun `localEngramEnv and localEngramCommand use HTTPS Tailscale URL and proxy when phone autosync is on`() {
        val base = mapOf("HOME" to "/root", "ENGRAM_PORT" to "7437")
        val s = EngramCloudCore.Secrets.generate()
        assertEquals(base, EngramCloudCore.localEngramEnv(base, cloudEnabled = false, localAutosync = true, secrets = s))
        assertEquals(base, EngramCloudCore.localEngramEnv(base, cloudEnabled = true, localAutosync = false, secrets = s))

        val synced = EngramCloudCore.localEngramEnv(base, cloudEnabled = true, localAutosync = true, secrets = s)
        assertEquals(s.cloudToken, synced["ENGRAM_CLOUD_TOKEN"])
        assertNull(synced["ENGRAM_CLOUD_SERVER"])

        val cmd = EngramCloudCore.localEngramCommand(cloudEnabled = true, localAutosync = true).joinToString("\n")
        assertTrue(cmd.contains("ENGRAM_CLOUD_SERVER=\"https://\${ts_host}:18080\""))
        assertTrue(cmd.contains("ENGRAM_CLOUD_AUTOSYNC=1"))
        assertTrue(cmd.contains("HTTPS_PROXY=\"http://127.0.0.1:1055\""))
        assertTrue(cmd.contains("NO_PROXY=\"127.0.0.1,localhost\""))

        val offCmd = EngramCloudCore.localEngramCommand(cloudEnabled = true, localAutosync = false).joinToString("\n")
        assertFalse(offCmd.contains("ENGRAM_CLOUD_AUTOSYNC=1"))
    }

    @Test
    fun `autosync enrolls again the projects already enrolled, so a loopback url is repaired`() {
        val lines = EngramCloudCore.enrollAgainLines(listOf("homedroid", "homedroid", "my project", "x;rm -rf /", "../etc"))
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("cloud enroll -- 'homedroid'"))

        val cmd = EngramCloudCore.localEngramCommand(
            cloudEnabled = true, localAutosync = true, enrolled = listOf("homedroid", "explorer"),
        ).last()
        assertTrue(cmd.contains("cloud config --server"))
        assertTrue(cmd.indexOf("cloud config --server") < cmd.indexOf("cloud enroll -- 'homedroid'"))
        assertTrue(cmd.contains("cloud enroll -- 'explorer'"))
        // Names that aren't project names never reach the shell.
        assertFalse(cmd.contains("rm -rf"))

        val none = EngramCloudCore.localEngramCommand(cloudEnabled = true, localAutosync = true).last()
        assertFalse(none.contains("cloud enroll"))
    }

    @Test
    fun `local engram starts without MagicDNS and is restarted once it resolves`() {
        assumeTrue(File("/bin/sh").canExecute())
        val dir = tmp.newFolder("autosync")
        fun tool(name: String, body: String) = File(dir, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        tool("tailscale", "[ ! -e '${dir.path}/ready' ] || echo '\"DNSName\": \"phone.example.ts.net.\"'")
        tool("engram", "[ \"\$1\" != serve ] || { echo serving; exec sleep 30; }")
        val script = EngramCloudCore.localEngramCommand(true, true, hostTries = 1, hostRetrySeconds = 1).last()
            .replace(GentleShellCore.TAILSCALE_BIN_GUEST, dir.path)
            .replace(GentleShellCore.TAILSCALE_DIR_GUEST, dir.path)
            .replace("/root/.engram", "${dir.path}/data")
            .replace("-S \"\$ts_sock\"", "-e \"\$ts_sock\"")
        val out = File(dir, "out")
        val builder = ProcessBuilder("/bin/sh", "-ec", script).redirectErrorStream(true).redirectOutput(out)
        builder.environment()["PATH"] = dir.path + ":" + builder.environment()["PATH"]
        val process = builder.start()
        try {
            assertFalse("must keep serving without MagicDNS", process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(out.readText(), out.readText().contains("serving"))
            File(dir, "tailscaled.sock").createNewFile()
            File(dir, "ready").createNewFile()
            assertTrue(out.readText(), process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS))
            assertNotEquals(0, process.exitValue())
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `status JSON never leaks secrets and ViewerAccessCore strips engramCloud`() {
        val st = EngramCloudCore.Status(
            enabled = true,
            tailscaleOn = true,
            tailscaleUrl = "https://homedroid.tail1234.ts.net:18080",
            dashboardUrl = "https://homedroid.tail1234.ts.net:18080/dashboard",
            allowedProjects = "test-sync",
            localAutosync = false,
            postgresState = "running",
            cloudState = "running",
            hasCredentials = true,
        ).toJson()
        assertFalse(st.has("cloudToken"))
        assertFalse(st.has("adminToken"))
        assertFalse(st.has("jwtSecret"))
        assertFalse(st.has("pgPassword"))

        val modulesBody = JSONObject()
            .put("core", org.json.JSONArray())
            .put("apps", org.json.JSONArray().put(JSONObject().put("id", "gentle-engram").put("engramCloud", st)))
            .toString()
            .toByteArray()
        val redacted = ViewerAccessCore.redact("/api/modules", modulesBody)
        assertNotNull(redacted)
        val parsed = JSONObject(String(redacted!!))
        assertFalse(parsed.getJSONArray("apps").getJSONObject(0).has("engramCloud"))
        assertFalse(ViewerAccessCore.allowed("GET", "/api/modules/gentle-engram/cloud/credentials", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("POST", "/api/modules/gentle-engram/cloud", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("POST", "/api/modules/gentle-engram/cloud/rotate", emptyMap()))
    }

    @Test
    fun `buildCredentials formats Tailscale URL, CLI setup, and MCP env snippet`() {
        val s = EngramCloudCore.Secrets.generate()
        val creds = EngramCloudCore.buildCredentials(s, "homedroid,test-sync", "homedroid.tail1234.ts.net.")
        assertEquals("https://homedroid.tail1234.ts.net:18080", creds.serverUrl)
        assertEquals("https://homedroid.tail1234.ts.net:18080/dashboard", creds.dashboardUrl)
        assertEquals("homedroid", creds.sampleProject)
        assertTrue(creds.cliSetup.contains("engram cloud config --server 'https://homedroid.tail1234.ts.net:18080'"))
        assertTrue(creds.cliSetup.contains("engram cloud enroll 'homedroid'"))
        assertTrue(creds.cliSetup.contains(s.cloudToken))
        val mcp = JSONObject(creds.mcpEnvSnippet)
        assertEquals("https://homedroid.tail1234.ts.net:18080", mcp.getString("ENGRAM_CLOUD_SERVER"))
        assertEquals(s.cloudToken, mcp.getString("ENGRAM_CLOUD_TOKEN"))
        assertEquals("1", mcp.getString("ENGRAM_CLOUD_AUTOSYNC"))
    }

    @Test
    fun `postgres, cloud serve, and enroll commands include proot mmap and safe args`() {
        val pg = EngramCloudCore.postgresCommand().joinToString("\n")
        assertTrue(pg.contains("dynamic_shared_memory_type=mmap"))
        assertTrue(pg.contains("scram-sha-256"))
        assertTrue(pg.contains("port=5434"))
        assertTrue(pg.contains("apk add --no-cache postgresql su-exec"))

        val serve = EngramCloudCore.cloudServeCommand().joinToString("\n")
        assertTrue(serve.contains("cloud serve"))
        assertTrue(serve.contains("pg_isready"))

        val enroll = EngramCloudCore.enrollLocalCommand("test-sync", "https://homedroid.tail1234.ts.net:18080")
        assertEquals("https://homedroid.tail1234.ts.net:18080", enroll[enroll.size - 2])
        assertEquals("test-sync", enroll.last())
        assertThrows(IllegalArgumentException::class.java) {
            EngramCloudCore.enrollLocalCommand("*")
        }
    }

    // ---- TEMPORARY: automatic migration from the dedicated PostgreSQL to the shared module. ----

    private fun shouldAutoMigrate(
        cloudEnabled: Boolean = true,
        engramInstalled: Boolean = true,
        engramEnabled: Boolean = true,
        sharedPgInstalled: Boolean = true,
        sharedPgEnabled: Boolean = true,
        legacyDataExists: Boolean = true,
        sharedMarkerExists: Boolean = false,
    ) = EngramCloudCore.shouldAutoMigrateToSharedPostgres(
        cloudEnabled,
        engramInstalled,
        engramEnabled,
        sharedPgInstalled,
        sharedPgEnabled,
        legacyDataExists,
        sharedMarkerExists,
    )

    @Test
    fun `auto migration runs only when the legacy database and the shared module meet`() {
        assertTrue(shouldAutoMigrate())
        assertFalse("Cloud hosting off", shouldAutoMigrate(cloudEnabled = false))
        assertFalse("Gentle Engram missing", shouldAutoMigrate(engramInstalled = false))
        assertFalse("Gentle Engram paused", shouldAutoMigrate(engramEnabled = false))
        assertFalse("postgresql missing", shouldAutoMigrate(sharedPgInstalled = false))
        assertFalse("postgresql paused", shouldAutoMigrate(sharedPgEnabled = false))
        assertFalse("no legacy database", shouldAutoMigrate(legacyDataExists = false))
    }

    @Test
    fun `auto migration never runs twice or without every condition`() {
        // Already on the shared server, so there is nothing to move.
        assertFalse(shouldAutoMigrate(sharedMarkerExists = true))
        assertFalse(shouldAutoMigrate(legacyDataExists = false, sharedMarkerExists = true))
        // Each condition alone is enough to hold it back, together with the marker.
        val conditions = listOf(
            "cloud" to shouldAutoMigrate(cloudEnabled = false),
            "installed" to shouldAutoMigrate(engramInstalled = false),
            "enabled" to shouldAutoMigrate(engramEnabled = false),
            "shared installed" to shouldAutoMigrate(sharedPgInstalled = false),
            "shared enabled" to shouldAutoMigrate(sharedPgEnabled = false),
            "legacy" to shouldAutoMigrate(legacyDataExists = false),
        )
        for ((name, value) in conditions) assertFalse(name, value)
    }

    @Test
    fun `migrated backup dir is named by epoch seconds`() {
        assertEquals("postgres.migrated-1700000000", EngramCloudCore.migratedBackupDirName(1_700_000_000L))
        assertEquals("postgres.migrated-0", EngramCloudCore.migratedBackupDirName(0L))
    }

    @Test
    fun `migration reads both passwords from bound files and never from argv`() {
        val cmd = EngramCloudCore.migrateToSharedPostgresCommand()
        assertEquals("/bin/sh", cmd[0])
        assertEquals("-ec", cmd[1])
        val script = cmd.joinToString("\n")
        assertTrue(script.contains("/run/engram-cloud-pg-admin-secret"))
        assertTrue(script.contains(EngramCloudCore.MIGRATION_USER_SECRET_GUEST))
        assertTrue(script.contains("admin_pw=\$(tr -d '\\r\\n' < ${EngramCloudCore.SHARED_POSTGRES_SECRET_GUEST})"))
        assertTrue(script.contains("engram_pw=\$(tr -d '\\r\\n' < ${EngramCloudCore.MIGRATION_USER_SECRET_GUEST})"))
        // The Engram role's password reaches psql only through a 0600 file, never as an argument.
        assertTrue(script.contains("-f \"\$TMP_SQL\""))
        assertTrue(script.contains("> \"\$TMP_SQL\""))
        assertTrue(script.contains("chmod 600 \"\$TMP_HBA\" \"\$TMP_SQL\""))
        assertFalse(script.contains("PASSWORD '%s';\" \"\$pw_sql\" \"\$engram_pw\""))
        assertFalse(script.contains("-c \"ALTER ROLE"))
    }

    @Test
    fun `migration starts the legacy server on a private socket with a trust hba`() {
        val script = EngramCloudCore.migrateToSharedPostgresCommand().joinToString("\n")
        assertTrue(script.contains("SOCK=${EngramCloudCore.MIGRATION_SOCKET_DIR}"))
        assertTrue(script.contains("printf 'local all engram trust\\n' > \"\$TMP_HBA\""))
        assertTrue(script.contains("chown postgres:postgres \"\$TMP_HBA\""))
        assertTrue(script.contains("-c listen_addresses=''"))
        assertTrue(script.contains("-c unix_socket_directories=\$SOCK"))
        assertTrue(script.contains("-c hba_file=\$TMP_HBA"))
        assertTrue(script.contains("-c dynamic_shared_memory_type=mmap"))
        assertTrue(script.contains("pg_isready -h 127.0.0.1 -p 5432"))
        // It needs the module's own binaries, and says so instead of failing obscurely.
        for (tool in listOf("postgres", "pg_ctl", "pg_dump", "pg_restore", "pg_isready", "psql", "su-exec")) {
            assertTrue("missing check for $tool", script.contains("command -v \"\$c\""))
            assertTrue(tool, tool in script)
        }
    }

    @Test
    fun `migration refuses to overwrite a target database that already has data`() {
        val script = EngramCloudCore.migrateToSharedPostgresCommand().joinToString("\n")
        assertTrue(script.contains("SELECT 1 FROM pg_database WHERE datname='engram_cloud'"))
        assertTrue(script.contains("-d engram_cloud -v ON_ERROR_STOP=1 -tAc \"SELECT count(*) FROM information_schema.tables"))
        assertTrue(script.contains("Engram Cloud migration skipped: engram_cloud on shared PostgreSQL already contains data"))
    }

    @Test
    fun `migration dumps, restores, and verifies the table count`() {
        val script = EngramCloudCore.migrateToSharedPostgresCommand().joinToString("\n")
        assertTrue(script.contains("pg_dump -h \"\$SOCK\" -U engram -Fc --no-owner --no-privileges -f \"\$DUMP\" engram_cloud"))
        assertTrue(script.contains("pg_restore -h 127.0.0.1 -p 5432 -U engram -d engram_cloud --no-owner --no-privileges --exit-on-error \"\$DUMP\""))
        assertTrue(script.contains("legacy_tables=\$("))
        assertTrue(script.contains("target_tables=\$("))
        assertTrue(script.contains("[ \"\$target_tables\" = \"\$legacy_tables\" ]"))
        assertTrue(script.contains("Engram Cloud migration verification failed: expected \$legacy_tables tables, found \$target_tables"))
        assertTrue(script.contains("Engram Cloud migrated \$target_tables tables to shared PostgreSQL"))
        assertTrue(script.contains("CREATE DATABASE engram_cloud OWNER engram"))
        assertTrue(script.contains("ALTER DATABASE engram_cloud OWNER TO engram"))
    }

    @Test
    fun `migration rolls back a partially created database and always cleans up`() {
        val script = EngramCloudCore.migrateToSharedPostgresCommand().joinToString("\n")
        assertTrue(script.contains("trap cleanup EXIT"))
        assertTrue(script.contains("created_db=1"))
        assertTrue(script.contains("DROP DATABASE IF EXISTS engram_cloud"))
        assertTrue(script.contains("rm -rf \"\$SOCK\" \"\$DUMP\" \"\$TMP_HBA\" \"\$TMP_SQL\""))
        assertTrue(script.contains("su-exec postgres pg_ctl -D \"\$LEGACY\" -m fast -w stop >/dev/null 2>&1 || true"))
        // The legacy folder is only renamed away by the caller, never deleted here.
        assertFalse(script.contains("rm -rf \"\$LEGACY\""))
    }

    @Test
    fun `migration targets the shared port by default and honours an override`() {
        val default = EngramCloudCore.migrateToSharedPostgresCommand().joinToString("\n")
        assertTrue(default.contains("-p 5432"))
        val other = EngramCloudCore.migrateToSharedPostgresCommand(5433).joinToString("\n")
        assertTrue(other.contains("-p 5433"))
        assertFalse(other.contains("-p 5432"))
    }
}
