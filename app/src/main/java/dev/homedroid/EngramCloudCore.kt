package dev.homedroid

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.SecureRandom

/**
 * Pure configuration, validation, command, and client-setup helpers for optional
 * Engram Cloud hosting (`engram cloud serve` + Alpine PostgreSQL) inside `gentle-engram`.
 * Kept Android-free so JVM unit tests run directly.
 */
object EngramCloudCore {
    const val APP_ID = "gentle-engram"
    const val POSTGRES_DAEMON = "gentle-engram-postgres"
    const val CLOUD_DAEMON = "gentle-engram-cloud"
    val ALL_SERVICE_NAMES = listOf(APP_ID, POSTGRES_DAEMON, CLOUD_DAEMON)

    const val POSTGRES_PORT = 5434
    const val POSTGRES_DB = "engram_cloud"
    const val POSTGRES_USER = "engram"
    const val POSTGRES_DATA_DIR = "/var/lib/engram-cloud/postgres"
    const val POSTGRES_SOCKET_DIR = "/run/engram-cloud-postgres"

    /**
     * The catalog's own PostgreSQL module, reused for Engram Cloud when it is installed and on.
     * Its service is `postgresql-server` (see [SHARED_POSTGRES_DAEMON]) and its admin login is
     * the module's generated secret.
     */
    const val SHARED_POSTGRES_APP_ID = "postgresql"
    const val SHARED_POSTGRES_DAEMON = "postgresql-server"
    const val SHARED_POSTGRES_PORT = 5432
    const val SHARED_POSTGRES_ADMIN_USER = "postgres"

    /**
     * The module's admin password, bound into the Cloud daemon as a file. It must never travel as an
     * environment variable: `Alpine.command` passes `env -i KEY=VALUE` on proot's command line, so
     * `ps` would read the password out of `/proc/<pid>/cmdline`.
     */
    const val SHARED_POSTGRES_SECRET_GUEST = "/run/engram-cloud-pg-admin-secret"

    /** Marker in Gentle Engram's data folder: Cloud already lives in the shared PostgreSQL. */
    const val SHARED_POSTGRES_MARKER = ".pg-shared"

    /**
     * TEMPORARY one-shot migration of an existing dedicated `PGDATA` into the shared module.
     * Engram's own database password is bound into the migration as a 0600 file here, never as an
     * `env -i` argument (proot exposes those in `/proc/<pid>/cmdline`).
     */
    const val MIGRATION_USER_SECRET_GUEST = "/run/engram-cloud-migrate-user-secret"

    /** Private socket folder of the short-lived legacy server the migration starts to dump from. */
    const val MIGRATION_SOCKET_DIR = "/run/engram-cloud-migrate-pg"

    /** Where Engram Cloud keeps its database: the shared module, or its own daemon. */
    enum class PostgresMode { SHARED, DEDICATED }

    /**
     * Chooses the database Engram Cloud uses. Existing Engram Cloud data always wins (its `PGDATA`
     * keeps running), and once Cloud has moved to the shared server it stays there even while the
     * `postgresql` module is paused, so its projects are not split across two empty databases.
     */
    fun postgresMode(
        sharedModuleInstalled: Boolean,
        sharedModuleEnabled: Boolean,
        sharedMarkerExists: Boolean,
        legacyDataExists: Boolean,
    ): PostgresMode = when {
        legacyDataExists -> PostgresMode.DEDICATED
        sharedMarkerExists -> PostgresMode.SHARED
        sharedModuleInstalled && sharedModuleEnabled -> PostgresMode.SHARED
        else -> PostgresMode.DEDICATED
    }

    /**
     * TEMPORARY: whether an Engram Cloud that still lives in its own `PGDATA` should be moved into
     * the shared `postgresql` module now. Every condition must hold, and a Cloud that is already on
     * the shared server (marker present) is never migrated again, so this is safe to ask repeatedly.
     */
    fun shouldAutoMigrateToSharedPostgres(
        cloudEnabled: Boolean,
        engramInstalled: Boolean,
        engramEnabled: Boolean,
        sharedPgInstalled: Boolean,
        sharedPgEnabled: Boolean,
        legacyDataExists: Boolean,
        sharedMarkerExists: Boolean,
    ): Boolean =
        cloudEnabled && engramInstalled && engramEnabled &&
            sharedPgInstalled && sharedPgEnabled &&
            legacyDataExists && !sharedMarkerExists

    /** Folder the migrated `PGDATA` is kept in: it is moved, never deleted. */
    fun migratedBackupDirName(epochSec: Long): String = "postgres.migrated-$epochSec"

    /**
     * TEMPORARY one-shot migration of the dedicated Engram Cloud database into the shared
     * `postgresql` module on [targetPort], written to be reverted with a single `git revert`.
     *
     * It dumps `engram_cloud` out of the legacy `PGDATA` with a short-lived local-only server and
     * restores it into the shared server as `engram`, which then owns the database. Secrets never
     * travel in argv: both passwords come from bound 0600 files, and the `ALTER ROLE` that sets
     * Engram's password reaches psql through a 0600 `-f` file. An `engram_cloud` that already holds
     * tables on the target stops the migration instead of being overwritten, and a failure before
     * the restore finished drops a database this run created, so a retry starts from the same state.
     * The legacy `PGDATA` is only left untouched; the caller renames it away after a zero exit.
     */
    fun migrateToSharedPostgresCommand(targetPort: Int = SHARED_POSTGRES_PORT): List<String> = listOf(
        "/bin/sh",
        "-ec",
        buildString {
            append("for c in postgres pg_ctl pg_dump pg_restore pg_isready psql su-exec; do\n")
            append("  command -v \"\$c\" >/dev/null 2>&1 || { echo \"Engram Cloud migration is missing the \$c command: reinstall the modules from Modules\"; exit 1; }\n")
            append("done\n")
            append("LEGACY=$POSTGRES_DATA_DIR\n")
            append("SOCK=$MIGRATION_SOCKET_DIR\n")
            append("DUMP=\$(mktemp /tmp/engram-mig-dump.XXXXXX)\n")
            append("TMP_HBA=\$(mktemp /tmp/engram-mig-hba.XXXXXX)\n")
            append("TMP_SQL=\$(mktemp /tmp/engram-mig-sql.XXXXXX)\n")
            append("legacy_started=\n")
            append("created_db=\n")
            append("migrated=\n")
            append("admin_pw=\n")
            append("engram_pw=\n")
            // Every temporary server, socket, dump and SQL file goes away on every exit path.
            append("cleanup() {\n")
            append("  if [ -n \"\$legacy_started\" ]; then\n")
            append("    su-exec postgres pg_ctl -D \"\$LEGACY\" -m fast -w stop >/dev/null 2>&1 || true\n")
            append("  fi\n")
            append("  if [ -z \"\$migrated\" ] && [ -n \"\$created_db\" ] && [ -n \"\${admin_pw:-}\" ]; then\n")
            append("    PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -c \"DROP DATABASE IF EXISTS $POSTGRES_DB\" >/dev/null 2>&1 || true\n")
            append("  fi\n")
            append("  rm -rf \"\$SOCK\" \"\$DUMP\" \"\$TMP_HBA\" \"\$TMP_SQL\"\n")
            append("}\n")
            append("trap cleanup EXIT\n")
            append("chmod 600 \"\$TMP_HBA\" \"\$TMP_SQL\"\n")
            // Bound 0600 files, never `env -i` values: proot hides nothing in /proc/<pid>/cmdline.
            append("[ -r $SHARED_POSTGRES_SECRET_GUEST ] || { echo 'Missing the postgresql module password: reinstall that module'; exit 1; }\n")
            append("admin_pw=\$(tr -d '\\r\\n' < $SHARED_POSTGRES_SECRET_GUEST)\n")
            append("[ -n \"\$admin_pw\" ] || { echo 'The postgresql module password is empty: reinstall that module'; exit 1; }\n")
            append("[ -r $MIGRATION_USER_SECRET_GUEST ] || { echo 'Missing Engram Cloud database password: reinstall Gentle Engram'; exit 1; }\n")
            append("engram_pw=\$(tr -d '\\r\\n' < $MIGRATION_USER_SECRET_GUEST)\n")
            append("[ -n \"\$engram_pw\" ] || { echo 'Engram Cloud database password is empty: reinstall Gentle Engram'; exit 1; }\n")
            // The module may still be initializing its database: wait up to 90 s.
            append("i=0\n")
            append("while [ \"\$i\" -lt 180 ]; do\n")
            append("  if pg_isready -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER >/dev/null 2>&1; then\n")
            append("    break\n")
            append("  fi\n")
            append("  sleep 0.5\n")
            append("  i=\$((i + 1))\n")
            append("done\n")
            append("if [ \"\$i\" -ge 180 ]; then\n")
            append("  echo 'Shared PostgreSQL on 127.0.0.1:$targetPort is not ready: start the postgresql module and try again'\n")
            append("  exit 1\n")
            append("fi\n")
            append("PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -c \"SELECT 1\" >/dev/null || { echo 'Could not sign in to the shared PostgreSQL: check the postgresql module'; exit 1; }\n")
            // Never overwrite data another install already restored into the shared server.
            append("target_db_exists=\$(PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -tAc \"SELECT 1 FROM pg_database WHERE datname='$POSTGRES_DB'\")\n")
            append("if [ \"\$target_db_exists\" = \"1\" ]; then\n")
            append("  target_rows=\$(PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d $POSTGRES_DB -v ON_ERROR_STOP=1 -tAc \"SELECT count(*) FROM information_schema.tables WHERE table_schema NOT IN ('pg_catalog','information_schema')\")\n")
            append("  if [ \"\$target_rows\" != \"0\" ]; then\n")
            append("    echo 'Engram Cloud migration skipped: engram_cloud on shared PostgreSQL already contains data'\n")
            append("    exit 1\n")
            append("  fi\n")
            append("fi\n")
            // Dump the legacy database from a short-lived server that listens on a private socket only.
            append("rm -rf \"\$SOCK\"\n")
            append("mkdir -p \"\$SOCK\"\n")
            append("chown postgres:postgres \"\$SOCK\"\n")
            append("chmod 700 \"\$SOCK\"\n")
            append("chown -R postgres:postgres \"\$LEGACY\"\n")
            append("chmod 700 \"\$LEGACY\"\n")
            // The real pg_hba.conf asks for a password this shell does not have: the temporary one
            // trusts the private socket instead, so no password travels on a command line.
            append("printf 'local all engram trust\\n' > \"\$TMP_HBA\"\n")
            append("chmod 600 \"\$TMP_HBA\"\n")
            append("chown postgres:postgres \"\$TMP_HBA\"\n")
            append("chown postgres:postgres \"\$DUMP\"\n")
            append("su-exec postgres pg_ctl -D \"\$LEGACY\" -o \"-c listen_addresses='' -c unix_socket_directories=\$SOCK -c hba_file=\$TMP_HBA -c dynamic_shared_memory_type=mmap\" -w start\n")
            append("legacy_started=1\n")
            append("legacy_tables=\$(su-exec postgres psql -h \"\$SOCK\" -U $POSTGRES_USER -d $POSTGRES_DB -v ON_ERROR_STOP=1 -tAc \"SELECT count(*) FROM information_schema.tables WHERE table_schema NOT IN ('pg_catalog','information_schema')\")\n")
            append("su-exec postgres pg_dump -h \"\$SOCK\" -U $POSTGRES_USER -Fc --no-owner --no-privileges -f \"\$DUMP\" $POSTGRES_DB\n")
            append("su-exec postgres pg_ctl -D \"\$LEGACY\" -m fast -w stop\n")
            append("legacy_started=\n")
            append("[ -s \"\$DUMP\" ] || { echo 'The dump of the old Engram Cloud database is empty: nothing was changed'; exit 1; }\n")
            // Role and database on the shared server. The password only ever reaches psql through the file.
            append("pw_sql=\$(printf '%s' \"\$engram_pw\" | sed \"s/'/''/g\")\n")
            append("printf \"ALTER ROLE $POSTGRES_USER WITH LOGIN PASSWORD '%s';\\n\" \"\$pw_sql\" > \"\$TMP_SQL\"\n")
            append("role=\$(PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -tAc \"SELECT 1 FROM pg_roles WHERE rolname='$POSTGRES_USER'\")\n")
            append("[ \"\$role\" = \"1\" ] || PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -c \"CREATE ROLE $POSTGRES_USER LOGIN\"\n")
            append("PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -f \"\$TMP_SQL\"\n")
            append("if [ \"\$target_db_exists\" != \"1\" ]; then\n")
            append("  PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -c \"CREATE DATABASE $POSTGRES_DB OWNER $POSTGRES_USER\"\n")
            append("  created_db=1\n")
            append("else\n")
            append("  PGPASSWORD=\"\$admin_pw\" psql -h 127.0.0.1 -p $targetPort -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 -c \"ALTER DATABASE $POSTGRES_DB OWNER TO $POSTGRES_USER\"\n")
            append("fi\n")
            append("PGPASSWORD=\"\$engram_pw\" pg_restore -h 127.0.0.1 -p $targetPort -U $POSTGRES_USER -d $POSTGRES_DB --no-owner --no-privileges --exit-on-error \"\$DUMP\"\n")
            append("target_tables=\$(PGPASSWORD=\"\$engram_pw\" psql -h 127.0.0.1 -p $targetPort -U $POSTGRES_USER -d $POSTGRES_DB -v ON_ERROR_STOP=1 -tAc \"SELECT count(*) FROM information_schema.tables WHERE table_schema NOT IN ('pg_catalog','information_schema')\")\n")
            append("[ \"\$target_tables\" = \"\$legacy_tables\" ] || { echo \"Engram Cloud migration verification failed: expected \$legacy_tables tables, found \$target_tables\"; exit 1; }\n")
            append("migrated=1\n")
            append("echo \"Engram Cloud migrated \$target_tables tables to shared PostgreSQL\"\n")
        },
    )

    const val CLOUD_PORT = 18080
    const val TAILSCALE_PROXY_PORT = 1055
    const val LOCAL_URL = "http://127.0.0.1:$CLOUD_PORT"
    const val DEFAULT_ALLOWED_PROJECTS = "test-sync"
    const val MAX_PROJECTS_LEN = 2048

    val ROUTE = TailscaleServeCore.Route(CLOUD_DAEMON, "tailnet", CLOUD_PORT, CLOUD_PORT)

    private val PROJECT_RE = Regex("^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    data class Secrets(
        val pgPassword: String,
        val cloudToken: String,
        val jwtSecret: String,
        val adminToken: String,
        val tokenPepper: String,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("pgPassword", pgPassword)
            .put("cloudToken", cloudToken)
            .put("jwtSecret", jwtSecret)
            .put("adminToken", adminToken)
            .put("tokenPepper", tokenPepper)

        companion object {
            fun generate(random: SecureRandom = SecureRandom()): Secrets {
                val jwt = randomHex(32, random)
                var pepper = randomHex(32, random)
                while (pepper == jwt) pepper = randomHex(32, random)
                return Secrets(
                    pgPassword = randomHex(24, random),
                    cloudToken = randomHex(32, random),
                    jwtSecret = jwt,
                    adminToken = randomHex(32, random),
                    tokenPepper = pepper,
                )
            }

            fun fromJson(raw: String): Secrets? = try {
                val o = JSONObject(raw)
                val pg = o.optString("pgPassword").trim()
                val token = o.optString("cloudToken").trim()
                val jwt = o.optString("jwtSecret").trim()
                val admin = o.optString("adminToken").trim()
                val pepper = o.optString("tokenPepper").trim()
                if (
                    pg.length < 16 || token.length < 16 || jwt.length < 32 ||
                    admin.length < 16 || pepper.length < 32 || pepper == jwt
                ) null
                else Secrets(pg, token, jwt, admin, pepper)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** What is on disk where the Cloud secrets belong. Only [Missing] may be replaced with new ones. */
    sealed class SecretsFile {
        object Missing : SecretsFile()
        data class Loaded(val secrets: Secrets) : SecretsFile()
        /** Present but unreadable or invalid. [reason] never quotes the file's contents. */
        data class Corrupt(val reason: String) : SecretsFile()
    }

    fun readSecretsFile(file: File): SecretsFile {
        // notExists is false when presence can't be determined, so a stat error is never "missing".
        if (Files.notExists(file.toPath())) return SecretsFile.Missing
        val raw = try {
            file.readText()
        } catch (e: IOException) {
            return SecretsFile.Corrupt("could not be read (${e.javaClass.simpleName})")
        }
        val secrets = Secrets.fromJson(raw) ?: return SecretsFile.Corrupt("is damaged or incomplete")
        return SecretsFile.Loaded(secrets)
    }

    /** Atomically replaces [file] (0600, synced to disk). Throws [IOException], keeping the old file. */
    fun writeSecretsFile(file: File, secrets: Secrets) {
        file.parentFile?.mkdirs()
        // [writeDurably] writes through this file, which keeps the owner-only mode set here.
        val tmp = File(file.path + ".tmp")
        tmp.delete()
        tmp.createNewFile()
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        tmp.setWritable(false, false)
        tmp.setWritable(true, true)
        if (!writeDurably(file, secrets.toJson().toString(2).toByteArray())) {
            tmp.delete()
            throw IOException("Could not save ${file.name}")
        }
    }

    /**
     * Returns the saved secrets, creating them only when [file] does not exist. An existing file that
     * can't be used throws [IOException] and is left as it is: new secrets would not match the
     * Postgres database initialized with the old ones.
     */
    fun loadOrCreateSecrets(file: File, generate: () -> Secrets = { Secrets.generate() }): Secrets =
        when (val saved = readSecretsFile(file)) {
            is SecretsFile.Loaded -> saved.secrets
            is SecretsFile.Corrupt -> throw IOException("${file.name} ${saved.reason}; left unchanged")
            SecretsFile.Missing -> generate().also { writeSecretsFile(file, it) }
        }

    data class Settings(
        val enabled: Boolean = false,
        val tailscaleOn: Boolean = false,
        val allowedProjects: String = DEFAULT_ALLOWED_PROJECTS,
        val localAutosync: Boolean = false,
    )

    /**
     * Non-secret status returned inside polled `GET /api/modules`.
     * Never includes bearer tokens, JWT secrets, or database passwords.
     */
    data class Status(
        val enabled: Boolean = false,
        val tailscaleOn: Boolean = false,
        val tailscaleUrl: String? = null,
        val dashboardUrl: String? = null,
        val localUrl: String = LOCAL_URL,
        val allowedProjects: String = DEFAULT_ALLOWED_PROJECTS,
        val localAutosync: Boolean = false,
        val postgresState: String = "stopped",
        val cloudState: String = "stopped",
        val port: Int = CLOUD_PORT,
        val hasCredentials: Boolean = false,
        /** Engram Cloud runs on the `postgresql` module instead of its own PostgreSQL daemon. */
        val sharedPostgres: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("enabled", enabled)
            .put("tailscaleOn", tailscaleOn)
            .put("localUrl", localUrl)
            .put("allowedProjects", allowedProjects)
            .put("localAutosync", localAutosync)
            .put("postgresState", postgresState)
            .put("cloudState", cloudState)
            .put("port", port)
            .put("hasCredentials", hasCredentials)
            .put("sharedPostgres", sharedPostgres)
            .apply {
                if (!tailscaleUrl.isNullOrBlank()) put("tailscaleUrl", tailscaleUrl)
                if (!dashboardUrl.isNullOrBlank()) put("dashboardUrl", dashboardUrl)
            }
    }

    /** Admin-only on-demand credentials + ready-to-copy client setup snippets (`Cache-Control: no-store`). */
    data class Credentials(
        val serverUrl: String,
        val dashboardUrl: String,
        val localUrl: String,
        val tailscaleUrl: String?,
        val cloudToken: String,
        val adminToken: String,
        val allowedProjects: String,
        val sampleProject: String,
        val cliSetup: String,
        val mcpEnvSnippet: String,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("serverUrl", serverUrl)
            .put("dashboardUrl", dashboardUrl)
            .put("localUrl", localUrl)
            .put("cloudToken", cloudToken)
            .put("adminToken", adminToken)
            .put("allowedProjects", allowedProjects)
            .put("sampleProject", sampleProject)
            .put("cliSetup", cliSetup)
            .put("mcpEnvSnippet", mcpEnvSnippet)
            .apply {
                if (!tailscaleUrl.isNullOrBlank()) put("tailscaleUrl", tailscaleUrl)
            }
    }

    fun randomHex(bytes: Int, random: SecureRandom = SecureRandom()): String {
        val buf = ByteArray(bytes)
        random.nextBytes(buf)
        val out = CharArray(bytes * 2)
        for (i in buf.indices) {
            val v = buf[i].toInt() and 0xff
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0f]
        }
        return String(out)
    }

    /**
     * Active daemon names supervised for `gentle-engram` given whether Cloud hosting is enabled and
     * whether it reuses the `postgresql` module (then it has no PostgreSQL daemon of its own).
     *
     * [sharedPostgresReady] is false while that module is paused or uninstalled: `Services.enabled`
     * intentionally leaves the Cloud daemon out then, and the local `engram serve` on :7437 keeps
     * running, so tracking the Cloud daemon would leave the card stuck on "stopped"/"stopping".
     */
    fun activeServiceNames(
        cloudEnabled: Boolean,
        sharedPostgres: Boolean = false,
        sharedPostgresReady: Boolean = true,
    ): List<String> = when {
        !cloudEnabled -> listOf(APP_ID)
        sharedPostgres && sharedPostgresReady -> listOf(APP_ID, CLOUD_DAEMON)
        sharedPostgres -> listOf(APP_ID)
        else -> ALL_SERVICE_NAMES
    }

    /** PostgreSQL requires proot `--sysvipc` on Android kernels (which lack System V shmget). */
    fun needsSysvipc(daemonName: String): Boolean = daemonName == POSTGRES_DAEMON

    /** Whether Engram Cloud has its own HTTPS tailnet route saved in `tailscaleAppRoutes`. */
    fun tailnetOn(routesJson: String): Boolean = ROUTE in TailscaleServeCore.parseRoutes(routesJson)

    fun withTailnetRoute(routesJson: String, on: Boolean): String {
        val others = TailscaleServeCore.parseRoutes(routesJson).filter { it.app != CLOUD_DAEMON }
        return TailscaleServeCore.routesJson((if (on) others + ROUTE else others).sortedBy { it.app })
    }

    fun tailscaleUrl(tailscaleDns: String?, port: Int = CLOUD_PORT): String? {
        val dns = tailscaleDns?.trim()?.trimEnd('.').orEmpty()
        return if (dns.isEmpty()) null else "https://$dns:$port"
    }

    fun dashboardUrl(tailscaleDns: String?, port: Int = CLOUD_PORT): String? =
        tailscaleUrl(tailscaleDns, port)?.let { "$it/dashboard" }

    /**
     * Validates and normalizes `ENGRAM_CLOUD_ALLOWED_PROJECTS`.
     * Accepts `"*"` (all projects) or a comma/whitespace-separated list of project identifiers.
     * Returns null when empty, too long, or containing unsafe characters.
     */
    fun normalizeAllowedProjects(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_PROJECTS_LEN) return null
        if (trimmed == "*") return "*"
        val parts = trimmed.split(',', '\n', '\r', ' ', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (parts.isEmpty()) return null
        if ("*" in parts) return if (parts.size == 1) "*" else null
        if (parts.any { !PROJECT_RE.matches(it) }) return null
        val joined = parts.joinToString(",")
        return if (joined.length <= MAX_PROJECTS_LEN) joined else null
    }

    /** Validates one explicit project name for `engram cloud enroll <project>`. */
    fun normalizeProject(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s == "*" || !PROJECT_RE.matches(s)) return null
        return s
    }

    /** First concrete project name from [allowedProjects], falling back to `test-sync` for `*`. */
    fun sampleProject(allowedProjects: String): String {
        val norm = normalizeAllowedProjects(allowedProjects) ?: return DEFAULT_ALLOWED_PROJECTS
        if (norm == "*") return DEFAULT_ALLOWED_PROJECTS
        return norm.substringBefore(',').ifEmpty { DEFAULT_ALLOWED_PROJECTS }
    }

    /**
     * Parses `POST /api/modules/gentle-engram/cloud` JSON body, preserving omitted fields from [current].
     * Throws [IllegalArgumentException] on invalid types or project allowlist values.
     */
    fun parseSettings(body: String, current: Settings = Settings()): Settings {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw IllegalArgumentException("Expected a JSON object")
        }
        val enabled = if (json.has("enabled")) {
            json.opt("enabled") as? Boolean
                ?: throw IllegalArgumentException("enabled must be true or false")
        } else {
            current.enabled
        }
        val tailscaleOn = if (json.has("tailscaleOn")) {
            json.opt("tailscaleOn") as? Boolean
                ?: throw IllegalArgumentException("tailscaleOn must be true or false")
        } else {
            current.tailscaleOn
        }
        val allowedProjects = if (json.has("allowedProjects")) {
            val raw = json.opt("allowedProjects") as? String
                ?: throw IllegalArgumentException("allowedProjects must be a string")
            normalizeAllowedProjects(raw)
                ?: throw IllegalArgumentException("Enter * or comma-separated project names (letters, digits, ., _, -, /, :)")
        } else {
            normalizeAllowedProjects(current.allowedProjects) ?: DEFAULT_ALLOWED_PROJECTS
        }
        val localAutosync = if (json.has("localAutosync")) {
            json.opt("localAutosync") as? Boolean
                ?: throw IllegalArgumentException("localAutosync must be true or false")
        } else {
            current.localAutosync
        }
        val effectiveTailscale = if (enabled) tailscaleOn else false
        val effectiveAutosync = if (enabled && effectiveTailscale) localAutosync else false
        if (enabled && localAutosync && !effectiveTailscale) {
            throw IllegalArgumentException("Turn on Tailscale private access for Engram Cloud first (Engram requires HTTPS for bearer tokens)")
        }
        return Settings(
            enabled = enabled,
            tailscaleOn = effectiveTailscale,
            allowedProjects = allowedProjects,
            localAutosync = effectiveAutosync,
        )
    }

    fun databaseUrl(pgPassword: String, port: Int = POSTGRES_PORT): String =
        "postgres://$POSTGRES_USER:$pgPassword@127.0.0.1:$port/$POSTGRES_DB?sslmode=disable"

    /**
     * Alpine PostgreSQL daemon command for Engram Cloud.
     * Installs `postgresql` and `su-exec` on first start if missing (upgrade path for existing installs),
     * initializes SCRAM-SHA-256 auth and database `engram_cloud`, and listens on loopback :5434 with
     * `dynamic_shared_memory_type=mmap` for proot compatibility.
     */
    fun postgresCommand(): List<String> = listOf(
        "/bin/sh",
        "-ec",
        "if ! command -v postgres >/dev/null 2>&1 || ! command -v initdb >/dev/null 2>&1 || ! command -v su-exec >/dev/null 2>&1; then\n" +
            "  apk add --no-cache postgresql su-exec\n" +
            "fi\n" +
            "PGDATA=$POSTGRES_DATA_DIR\n" +
            "SOCK=$POSTGRES_SOCKET_DIR\n" +
            "rm -rf \"\$SOCK\"\n" +
            "mkdir -p \"\$PGDATA\" \"\$SOCK\"\n" +
            "chown -R postgres:postgres \"\$PGDATA\" \"\$SOCK\"\n" +
            "chmod 700 \"\$PGDATA\" \"\$SOCK\"\n" +
            "if [ ! -f \"\$PGDATA/.homedroid-db-ready\" ]; then\n" +
            "  if [ ! -s \"\$PGDATA/PG_VERSION\" ]; then\n" +
            "    pw=\$(mktemp /tmp/engram-pgpw.XXXXXX)\n" +
            "    trap 'rm -f \"\$pw\"' EXIT\n" +
            "    chmod 600 \"\$pw\"\n" +
            "    printf '%s' \"\$POSTGRES_PASSWORD\" > \"\$pw\"\n" +
            "    chown postgres:postgres \"\$pw\"\n" +
            "    su-exec postgres initdb -D \"\$PGDATA\" -U $POSTGRES_USER --pwfile=\"\$pw\" --auth-host=scram-sha-256 --auth-local=scram-sha-256 --encoding=UTF8\n" +
            "    rm -f \"\$pw\"\n" +
            "  fi\n" +
            "  su-exec postgres pg_ctl -D \"\$PGDATA\" -o \"-c listen_addresses='' -c unix_socket_directories=\$SOCK -c dynamic_shared_memory_type=mmap\" -w start\n" +
            "  PGPASSWORD=\"\$POSTGRES_PASSWORD\" su-exec postgres psql -h \"\$SOCK\" -U $POSTGRES_USER -d postgres -tAc \"SELECT 1 FROM pg_database WHERE datname='$POSTGRES_DB'\" | grep -q 1 || \\\n" +
            "    PGPASSWORD=\"\$POSTGRES_PASSWORD\" su-exec postgres createdb -h \"\$SOCK\" -U $POSTGRES_USER $POSTGRES_DB\n" +
            "  su-exec postgres pg_ctl -D \"\$PGDATA\" -m fast -w stop\n" +
            "  touch \"\$PGDATA/.homedroid-db-ready\"\n" +
            "fi\n" +
            "exec su-exec postgres postgres -D \"\$PGDATA\" -c listen_addresses=127.0.0.1 -c port=$POSTGRES_PORT -c dynamic_shared_memory_type=mmap -c unix_socket_directories=\"\$SOCK\" -c shared_buffers=32MB -c max_connections=25",
    )

    fun postgresEnv(pgPassword: String): Map<String, String> = mapOf(
        "HOME" to "/root",
        "POSTGRES_PASSWORD" to pgPassword,
    )

    /**
     * Engram Cloud server daemon command (`engram cloud serve`).
     * Waits up to 60 s for local PostgreSQL on 127.0.0.1 before launching so first-run `initdb`
     * does not trigger unnecessary restart loops.
     *
     * With [sharedPostgres] the database is the `postgresql` module on [SHARED_POSTGRES_PORT]: the
     * `engram` role and `engram_cloud` database are provisioned there idempotently. The module's
     * admin password is read from the file bound at [SHARED_POSTGRES_SECRET_GUEST] (never from the
     * environment), Engram's own password is taken from `ENGRAM_DATABASE_URL`, and both reach psql
     * only through a 0600 `-f` file, so neither appears in `ps` output. Provisioning runs under
     * `set -e` without `|| true`: a psql that cannot connect or authenticate stops the daemon
     * instead of letting it start against a database it cannot reach.
     */
    fun cloudServeCommand(port: Int = POSTGRES_PORT, sharedPostgres: Boolean = false): List<String> = listOf(
        "/bin/sh",
        "-ec",
        buildString {
            append("mkdir -p /root/.engram\n")
            append("bin=\$(command -v engram || true)\n")
            append("[ -n \"\$bin\" ] || { echo 'Missing engram binary: reinstall the module'; exit 1; }\n")
            append("i=0\n")
            append("while [ \"\$i\" -lt 120 ]; do\n")
            append("  if command -v pg_isready >/dev/null 2>&1; then\n")
            append(
                if (sharedPostgres) "    pg_isready -h 127.0.0.1 -p $port -U $SHARED_POSTGRES_ADMIN_USER >/dev/null 2>&1 && break\n"
                else "    pg_isready -h 127.0.0.1 -p $port -U $POSTGRES_USER -d $POSTGRES_DB >/dev/null 2>&1 && break\n",
            )
            append("  elif command -v nc >/dev/null 2>&1; then\n")
            append("    nc -z 127.0.0.1 $port >/dev/null 2>&1 && break\n")
            append("  fi\n")
            append("  sleep 0.5\n")
            append("  i=\$((i + 1))\n")
            append("done\n")
            if (sharedPostgres) {
                append("if ! command -v psql >/dev/null 2>&1; then\n")
                append("  echo 'Missing psql: reinstall Gentle Engram (it needs the PostgreSQL client)'\n")
                append("  exit 1\n")
                append("fi\n")
                // Bound 0600 file, never an `env -i` argument: proot exposes those in /proc/<pid>/cmdline.
                append("[ -r $SHARED_POSTGRES_SECRET_GUEST ] || { echo 'Missing the postgresql module password: reinstall that module'; exit 1; }\n")
                append("admin_pw=\$(tr -d '\\r\\n' < $SHARED_POSTGRES_SECRET_GUEST)\n")
                append("[ -n \"\$admin_pw\" ] || { echo 'The postgresql module password is empty: reinstall that module'; exit 1; }\n")
                append("engram_pw=\$(printf '%s' \"\$ENGRAM_DATABASE_URL\" | sed -n 's|^postgres://[^:]*:\\([^@]*\\)@.*|\\1|p')\n")
                append("[ -n \"\$engram_pw\" ] || { echo 'Engram Cloud has no database password'; exit 1; }\n")
                append("export PGPASSWORD=\"\$admin_pw\"\n")
                append("cloud_sql() {\n")
                append("  psql -h 127.0.0.1 -p $port -U $SHARED_POSTGRES_ADMIN_USER -d postgres -v ON_ERROR_STOP=1 \"\$@\"\n")
                append("}\n")
                append("role=\$(cloud_sql -tAc \"SELECT 1 FROM pg_roles WHERE rolname='$POSTGRES_USER'\")\n")
                append("[ \"\$role\" = \"1\" ] || cloud_sql -c \"CREATE ROLE $POSTGRES_USER LOGIN\"\n")
                // The role's password is single-quote-escaped into a 0600 file, so psql never sees it in argv.
                append("pw_sql=\$(printf '%s' \"\$engram_pw\" | sed \"s/'/''/g\")\n")
                append("sqlf=\$(mktemp /tmp/homedroid-engram-role.XXXXXX)\n")
                append("chmod 600 \"\$sqlf\"\n")
                append("trap 'rm -f \"\$sqlf\"' EXIT\n")
                append("printf \"ALTER ROLE $POSTGRES_USER WITH LOGIN PASSWORD '%s';\\n\" \"\$pw_sql\" > \"\$sqlf\"\n")
                append("cloud_sql -f \"\$sqlf\"\n")
                append("rm -f \"\$sqlf\"\n")
                append("trap - EXIT\n")
                append("db=\$(cloud_sql -tAc \"SELECT 1 FROM pg_database WHERE datname='$POSTGRES_DB'\")\n")
                append("[ \"\$db\" = \"1\" ] || cloud_sql -c \"CREATE DATABASE $POSTGRES_DB OWNER $POSTGRES_USER\"\n")
                // Engram itself only needs its own password; the module's admin password stays here.
                append("unset admin_pw engram_pw pw_sql PGPASSWORD\n")
            }
            append("exec \"\$bin\" cloud serve")
        },
    )

    /**
     * Environment for the Cloud daemon. Deliberately carries no database password beyond the one
     * inside `ENGRAM_DATABASE_URL`: `env -i` values are readable from proot's `/proc/<pid>/cmdline`.
     */
    fun cloudServeEnv(
        secrets: Secrets,
        allowedProjects: String,
        sharedPostgres: Boolean = false,
    ): Map<String, String> {
        val projects = normalizeAllowedProjects(allowedProjects) ?: DEFAULT_ALLOWED_PROJECTS
        return linkedMapOf(
            "HOME" to "/root",
            "ENGRAM_DATABASE_URL" to databaseUrl(
                secrets.pgPassword,
                if (sharedPostgres) SHARED_POSTGRES_PORT else POSTGRES_PORT,
            ),
            "ENGRAM_CLOUD_HOST" to "127.0.0.1",
            "ENGRAM_PORT" to CLOUD_PORT.toString(),
            "ENGRAM_CLOUD_TOKEN" to secrets.cloudToken,
            "ENGRAM_JWT_SECRET" to secrets.jwtSecret,
            "ENGRAM_CLOUD_ADMIN" to secrets.adminToken,
            "ENGRAM_CLOUD_TOKEN_PEPPER" to secrets.tokenPepper,
            "ENGRAM_CLOUD_ALLOWED_PROJECTS" to projects,
            "GOMEMLIMIT" to "128MiB",
        )
    }

    /**
     * `cloud enroll` for the [projects] already enrolled, run once the tunnel host is known. An
     * enrollment made while Tailscale was down records the loopback http URL, and Engram refuses to
     * send a bearer token over it, so that project stays unsyncable until it is enrolled again.
     * Names that aren't valid project names never reach the shell.
     */
    internal fun enrollAgainLines(projects: List<String>): List<String> =
        projects.mapNotNull(::normalizeProject).distinct().map {
            "  \"\$bin\" cloud enroll -- ${shellQuote(it)} >/dev/null 2>&1 || true\n"
        }

    /**
     * Command for the phone's local `engram serve` (:7437).
     * When [cloudEnabled] and [localAutosync] are both true, resolves this phone's Tailscale MagicDNS
     * host from the bound tailscaled socket and starts autosync over `https://<host>:18080` through
     * Tailscale's local HTTP proxy (`127.0.0.1:[tailscaleProxyPort]`), because Engram 3.9.0 requires
     * HTTPS whenever `ENGRAM_CLOUD_TOKEN` is set.
     */
    fun localEngramCommand(
        cloudEnabled: Boolean,
        localAutosync: Boolean = false,
        tailscaleProxyPort: Int = TAILSCALE_PROXY_PORT,
        hostTries: Int = 75,
        hostRetrySeconds: Int = 60,
        enrolled: List<String> = emptyList(),
    ): List<String> = listOf(
        "/bin/sh",
        "-ec",
        buildString {
            append("mkdir -p /root/.engram\n")
            append("bin=\$(command -v engram || true)\n")
            append("[ -n \"\$bin\" ] || { echo 'Missing engram binary: reinstall the module'; exit 1; }\n")
            if (cloudEnabled && localAutosync) {
                append("ts_bin=${GentleShellCore.TAILSCALE_BIN_GUEST}/tailscale\n")
                append("ts_sock=${GentleShellCore.TAILSCALE_DIR_GUEST}/tailscaled.sock\n")
                append("ts_lookup() {\n")
                append("  [ -x \"\$ts_bin\" ] && [ -S \"\$ts_sock\" ] || return 0\n")
                append("  ts_host=\$(\"\$ts_bin\" --socket=\"\$ts_sock\" status --json 2>/dev/null | grep -o '\"DNSName\":[[:space:]]*\"[^\"]*\"' | head -n 1 | sed 's/.*\"DNSName\":[[:space:]]*\"//;s/\"\$//;s/\\.\$//' || true)\n")
                append("}\n")
                append("ts_host=\"\"\n")
                append("if [ -x \"\$ts_bin\" ]; then\n")
                append("  i=0\n")
                append("  while [ \"\$i\" -lt $hostTries ]; do\n")
                append("    ts_lookup\n")
                append("    [ -n \"\$ts_host\" ] && break\n")
                append("    sleep 0.2\n")
                append("    i=\$((i + 1))\n")
                append("  done\n")
                append("fi\n")
                append("if [ -n \"\$ts_host\" ]; then\n")
                append("  export ENGRAM_CLOUD_SERVER=\"https://\${ts_host}:$CLOUD_PORT\"\n")
                append("  export ENGRAM_CLOUD_AUTOSYNC=1\n")
                append("  export HTTPS_PROXY=\"http://127.0.0.1:$tailscaleProxyPort\"\n")
                append("  export NO_PROXY=\"127.0.0.1,localhost\"\n")
                append("  \"\$bin\" cloud config --server \"\$ENGRAM_CLOUD_SERVER\" >/dev/null 2>&1 || true\n")
                enrollAgainLines(enrolled).forEach(::append)
                append("else\n")
                append("  echo 'Engram local autosync skipped: Tailscale MagicDNS host not ready yet' >&2\n")
                // The server starts without autosync; once the host resolves, stop it so the
                // supervisor starts it again with autosync. `$$` stays its pid through exec.
                append("  (\n")
                append("    while kill -0 \$\$ 2>/dev/null; do\n")
                append("      sleep $hostRetrySeconds\n")
                append("      ts_lookup\n")
                append("      if [ -n \"\$ts_host\" ]; then\n")
                append("        echo 'Engram local autosync: Tailscale is ready, restarting to turn it on' >&2\n")
                append("        kill \$\$\n")
                append("        break\n")
                append("      fi\n")
                append("    done\n")
                append("  ) &\n")
                append("fi\n")
            }
            append("exec \"\$bin\" serve")
        },
    )

    /**
     * Environment for the phone's local `engram serve` (:7437).
     * Passes `ENGRAM_CLOUD_TOKEN` when opted into phone autosync; [localEngramCommand] sets
     * `ENGRAM_CLOUD_SERVER` (HTTPS Tailscale URL), `ENGRAM_CLOUD_AUTOSYNC=1`, and `HTTPS_PROXY`
     * at startup once Tailscale MagicDNS is resolved.
     */
    fun localEngramEnv(
        baseEnv: Map<String, String>,
        cloudEnabled: Boolean,
        localAutosync: Boolean,
        secrets: Secrets?,
    ): Map<String, String> {
        if (!cloudEnabled || !localAutosync || secrets == null) return baseEnv
        return LinkedHashMap(baseEnv).apply {
            put("ENGRAM_CLOUD_TOKEN", secrets.cloudToken)
        }
    }

    /** Command to enroll one local project on the phone against [serverUrl] (HTTPS Tailscale URL when available). */
    fun enrollLocalCommand(project: String, serverUrl: String = LOCAL_URL): List<String> {
        val clean = normalizeProject(project)
            ?: throw IllegalArgumentException("Enter a valid project name")
        val targetUrl = serverUrl.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: LOCAL_URL
        return listOf(
            "/bin/sh",
            "-ec",
            "bin=\$(command -v engram || true)\n" +
                "[ -n \"\$bin\" ] || { echo 'Missing engram binary: reinstall the module'; exit 1; }\n" +
                "\"\$bin\" cloud config --server \"\$1\"\n" +
                "\"\$bin\" cloud enroll -- \"\$2\"",
            "sh",
            targetUrl,
            clean,
        )
    }

    /** Builds ready-to-copy setup commands and MCP env snippet for another device (PC / laptop). */
    fun buildCredentials(
        secrets: Secrets,
        allowedProjects: String,
        tailscaleDns: String?,
    ): Credentials {
        val tsUrl = tailscaleUrl(tailscaleDns)
        val serverUrl = tsUrl ?: LOCAL_URL
        val dashUrl = "$serverUrl/dashboard"
        val sample = sampleProject(allowedProjects)
        val cliSetup = buildString {
            append("# 1. Point Engram CLI to this server\n")
            append("engram cloud config --server ").append(shellQuote(serverUrl)).append("\n\n")
            append("# 2. Export the sync token (keep outside git)\n")
            append("export ENGRAM_CLOUD_SERVER=").append(shellQuote(serverUrl)).append("\n")
            append("export ENGRAM_CLOUD_TOKEN=").append(shellQuote(secrets.cloudToken)).append("\n\n")
            append("# 3. Enroll a project and test manual sync first\n")
            append("engram cloud enroll ").append(shellQuote(sample)).append("\n")
            append("engram sync --cloud --project ").append(shellQuote(sample)).append("\n")
            append("engram sync --cloud --status --project ").append(shellQuote(sample))
        }
        val mcpEnv = JSONObject()
            .put("ENGRAM_CLOUD_SERVER", serverUrl)
            .put("ENGRAM_CLOUD_TOKEN", secrets.cloudToken)
            .put("ENGRAM_CLOUD_AUTOSYNC", "1")
            .toString(2)
        return Credentials(
            serverUrl = serverUrl,
            dashboardUrl = dashUrl,
            localUrl = LOCAL_URL,
            tailscaleUrl = tsUrl,
            cloudToken = secrets.cloudToken,
            adminToken = secrets.adminToken,
            allowedProjects = normalizeAllowedProjects(allowedProjects) ?: DEFAULT_ALLOWED_PROJECTS,
            sampleProject = sample,
            cliSetup = cliSetup,
            mcpEnvSnippet = mcpEnv,
        )
    }

    /** Why there are no credentials to show or rotate; carries no secrets. */
    const val SECRETS_UNAVAILABLE = "Engram Cloud's secrets can't be read or saved, so nothing was changed. " +
        "Restore them from a backup, or clear Gentle Engram's data to start over"

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}
