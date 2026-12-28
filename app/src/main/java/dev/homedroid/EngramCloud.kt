package dev.homedroid

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Persists Engram Cloud secrets (0600 on disk), manages its Tailscale Serve route,
 * reports non-blocking polled status, and runs explicit local project enrollment.
 */
object EngramCloud {
    private const val SECRETS_FILE = "cloud-secrets.json"
    private const val ACTION_TIMEOUT_SEC = 20L

    /** The one-shot migration dumps and restores a whole database, so it gets far longer. */
    private const val MIGRATE_TIMEOUT_SEC = 180L
    private val secretsLock = Any()

    private fun secretsFile(apps: Apps, app: AppDef): File =
        File(apps.dataDir(app), SECRETS_FILE)

    /** Marker that Cloud already keeps its database in the shared `postgresql` module. */
    private fun sharedMarker(apps: Apps, app: AppDef): File =
        File(apps.dataDir(app), EngramCloudCore.SHARED_POSTGRES_MARKER)

    /**
     * Whether Engram Cloud uses the catalog's `postgresql` module or its own PostgreSQL daemon.
     * Engram Cloud's existing `PGDATA` always keeps its own daemon, so user data is never orphaned.
     */
    fun postgresMode(apps: Apps, cfg: Config, alpine: Alpine, app: AppDef): EngramCloudCore.PostgresMode {
        val shared = apps.catalog.firstOrNull { it.id == EngramCloudCore.SHARED_POSTGRES_APP_ID }
        return EngramCloudCore.postgresMode(
            sharedModuleInstalled = shared != null && apps.isInstalled(shared),
            sharedModuleEnabled = !cfg.isDisabled(EngramCloudCore.SHARED_POSTGRES_APP_ID),
            sharedMarkerExists = sharedMarker(apps, app).exists(),
            legacyDataExists = File(alpine.root, "${EngramCloudCore.POSTGRES_DATA_DIR}/PG_VERSION").isFile,
        )
    }

    /**
     * Records that Cloud uses the shared PostgreSQL. It stays recorded while the `postgresql`
     * module is paused, so pausing it never starts a second, empty database on :5434.
     */
    fun markSharedPostgres(apps: Apps, app: AppDef) {
        val marker = sharedMarker(apps, app)
        if (marker.exists()) return
        runCatching {
            marker.parentFile?.mkdirs()
            marker.writeText("Engram Cloud uses the postgresql module\n")
        }
    }

    /**
     * TEMPORARY: whether an Engram Cloud still on its own `PGDATA` (:5434) should be moved into the
     * shared `postgresql` module (:5432) right now. Only the [EngramCloudCore] predicate decides;
     * this just reads the state it needs.
     */
    fun shouldAutoMigrate(apps: Apps, cfg: Config, alpine: Alpine): Boolean {
        val engram = apps.catalog.firstOrNull { it.id == EngramCloudCore.APP_ID } ?: return false
        val shared = apps.catalog.firstOrNull { it.id == EngramCloudCore.SHARED_POSTGRES_APP_ID }
        return EngramCloudCore.shouldAutoMigrateToSharedPostgres(
            cloudEnabled = cfg.engramCloudEnabled,
            engramInstalled = apps.isInstalled(engram),
            engramEnabled = !cfg.isDisabled(engram.id),
            sharedPgInstalled = shared != null && apps.isInstalled(shared),
            sharedPgEnabled = !cfg.isDisabled(EngramCloudCore.SHARED_POSTGRES_APP_ID),
            legacyDataExists = legacyDataDir(alpine).let { File(it, "PG_VERSION").isFile },
            sharedMarkerExists = sharedMarker(apps, engram).exists(),
        )
    }

    private fun legacyDataDir(alpine: Alpine): File =
        File(alpine.root, EngramCloudCore.POSTGRES_DATA_DIR)

    /**
     * TEMPORARY one-shot migration of the dedicated database into the shared `postgresql` module.
     * Returns null when `engram_cloud` now lives on the shared server, or a message explaining why
     * nothing changed. The legacy `PGDATA` is only renamed away (never deleted) after the restore
     * succeeded, and `.pg-shared` is written only after that, so a failed run leaves Cloud exactly
     * where it was: it comes back up on :5434 with its own data.
     */
    fun migrateLegacyPostgresToShared(
        paths: Paths,
        apps: Apps,
        alpine: Alpine,
        engramApp: AppDef,
        pgApp: AppDef,
        log: (String) -> Unit,
    ): String? {
        val secrets = ensureSecrets(apps, engramApp) ?: return EngramCloudCore.SECRETS_UNAVAILABLE
        apps.secret(pgApp)
        val pgSecretFile = File(apps.dataDir(pgApp), ".secret")
        if (!pgSecretFile.isFile) {
            return "The postgresql module has no password yet: reinstall it from Modules"
        }
        paths.tmp.mkdirs()
        val userSecretTmp = File(paths.tmp, "engram-cloud-migrate-user-secret")
        val cmd = alpine.command(
            argv = EngramCloudCore.migrateToSharedPostgresCommand(),
            env = mapOf("HOME" to "/root"),
            binds = listOf(
                pgSecretFile.path to EngramCloudCore.SHARED_POSTGRES_SECRET_GUEST,
                userSecretTmp.path to EngramCloudCore.MIGRATION_USER_SECRET_GUEST,
            ),
            sysvipc = true,
        )
        var exit: Int? = null
        try {
            // Both passwords reach the container as bound 0600 files, never as proot argv.
            userSecretTmp.delete()
            userSecretTmp.createNewFile()
            userSecretTmp.setReadable(false, false)
            userSecretTmp.setReadable(true, true)
            userSecretTmp.setWritable(false, false)
            userSecretTmp.setWritable(true, true)
            userSecretTmp.writeText(secrets.pgPassword)
            val pb = ProcessBuilder(cmd)
            pb.environment().putAll(alpine.processEnv())
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).use { r -> r.forEachLine(log) }
                }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor(MIGRATE_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!done) {
                proc.destroyForcibly()
                reader.join(2000)
                return "Engram Cloud migration timed out after ${MIGRATE_TIMEOUT_SEC}s; the existing database was left untouched"
            }
            reader.join(2000)
            exit = proc.exitValue()
        } catch (e: Exception) {
            return e.message ?: "Could not run the Engram Cloud migration"
        } finally {
            userSecretTmp.delete()
        }
        // The exit status is what matters; the log already carries the script's own message.
        val code = exit ?: return "Engram Cloud migration could not be run; the existing database was left untouched"
        if (code != 0) {
            return "Engram Cloud migration failed (exit $code); the existing database was left untouched, see the log above"
        }
        val legacy = legacyDataDir(alpine)
        val backup = File(
            alpine.root,
            "var/lib/engram-cloud/${EngramCloudCore.migratedBackupDirName(System.currentTimeMillis() / 1000)}",
        )
        if (!legacy.isDirectory) return "Engram Cloud migration finished, but its old database folder is missing"
        if (!legacy.renameTo(backup)) {
            return "Engram Cloud migrated, but its old database folder could not be moved aside, so it stays in use until that is fixed"
        }
        markSharedPostgres(apps, engramApp)
        log("The previous Engram Cloud database is kept in ${backup.name}")
        return null
    }

    /**
     * Reads existing cloud secrets, creating them (0600) only if there are none. Returns null, and
     * logs why, when they can't be loaded or saved; a damaged file is never replaced.
     */
    fun ensureSecrets(apps: Apps, app: AppDef): EngramCloudCore.Secrets? = synchronized(secretsLock) {
        try {
            EngramCloudCore.loadOrCreateSecrets(secretsFile(apps, app))
        } catch (e: IOException) {
            Jobs.line("Engram Cloud: ${e.message}")
            null
        }
    }

    /**
     * Rotates the sync bearer token (and optionally the dashboard admin token), keeping Postgres
     * password, JWT secret, and token pepper intact. Returns null, changing nothing, on failure.
     */
    fun rotateSecrets(apps: Apps, app: AppDef, rotateAdmin: Boolean = false): EngramCloudCore.Secrets? =
        synchronized(secretsLock) {
            val cur = ensureSecrets(apps, app) ?: return@synchronized null
            val next = cur.copy(
                cloudToken = EngramCloudCore.randomHex(32),
                adminToken = if (rotateAdmin) EngramCloudCore.randomHex(32) else cur.adminToken,
            )
            try {
                EngramCloudCore.writeSecretsFile(secretsFile(apps, app), next)
                next
            } catch (e: IOException) {
                Jobs.line("Engram Cloud: ${e.message}")
                null
            }
        }

    /** Turns Engram Cloud's private tailnet HTTPS address (:18080) on or off. Returns an error message or null. */
    @Synchronized
    fun setTailscale(paths: Paths, cfg: Config, on: Boolean): String? {
        if (on && !cfg.tailscaleEnabled) return "Turn on Tailscale first"
        if (cfg.tailscaleEnabled) {
            val tailscale = Tailscale(paths, cfg)
            TailscaleServeCore.parseRoutes(cfg.tailscaleAppRoutes)
                .filter { it.app == EngramCloudCore.CLOUD_DAEMON && (!on || it != EngramCloudCore.ROUTE) }
                .forEach { old -> tailscale.publish(old, false)?.let { return it } }
            if (on) tailscale.publish(EngramCloudCore.ROUTE, true)?.let { return it }
        }
        cfg.editTailscaleAppRoutes { EngramCloudCore.withTailnetRoute(it, on) }
        return null
    }

    /** Removes any saved Engram Cloud Tailscale route when disabling or uninstalling. */
    @Synchronized
    fun clearTailscaleRoute(paths: Paths, cfg: Config) {
        if (!EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)) return
        if (cfg.tailscaleEnabled) {
            runCatching { Tailscale(paths, cfg).publish(EngramCloudCore.ROUTE, false) }
        }
        cfg.editTailscaleAppRoutes { EngramCloudCore.withTailnetRoute(it, false) }
    }

    /**
     * Non-blocking status for polled `GET /api/modules` (no network, no proot, zero secrets).
     */
    fun status(
        cfg: Config,
        apps: Apps,
        app: AppDef,
        alpine: Alpine,
        daemonsByName: Map<String, Supervisor.Daemon>,
        tailscaleDns: String?,
    ): EngramCloudCore.Status {
        val enabled = cfg.engramCloudEnabled
        val tailnet = enabled && EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)
        val dns = if (tailnet) tailscaleDns else null
        val file = secretsFile(apps, app)
        val saved = EngramCloudCore.readSecretsFile(file)
        val broken = enabled && saved is EngramCloudCore.SecretsFile.Corrupt
        // While the shared module is paused, report the PostgreSQL module's own daemon, which is
        // where the data waits for it, instead of a Cloud daemon that is intentionally not running.
        val mode = postgresMode(apps, cfg, alpine, app)
        val sharedApp = apps.catalog.firstOrNull { it.id == EngramCloudCore.SHARED_POSTGRES_APP_ID }
        // Paused and uninstalled are not the same thing: the data still waits in a paused module,
        // while uninstalling it removed the server the Cloud database lived in.
        val sharedInstalled = sharedApp != null && apps.isInstalled(sharedApp)
        val pgDaemon = if (mode == EngramCloudCore.PostgresMode.SHARED) {
            EngramCloudCore.SHARED_POSTGRES_DAEMON
        } else {
            EngramCloudCore.POSTGRES_DAEMON
        }
        fun daemonState(daemon: String) = daemonsByName[daemon]?.state?.name?.lowercase() ?: "stopped"
        fun state(daemon: String) = if (broken) "error" else daemonState(daemon)
        return EngramCloudCore.Status(
            enabled = enabled,
            tailscaleOn = tailnet,
            tailscaleUrl = EngramCloudCore.tailscaleUrl(dns),
            dashboardUrl = EngramCloudCore.dashboardUrl(dns),
            localUrl = EngramCloudCore.LOCAL_URL,
            allowedProjects = EngramCloudCore.normalizeAllowedProjects(cfg.engramCloudAllowedProjects)
                ?: EngramCloudCore.DEFAULT_ALLOWED_PROJECTS,
            localAutosync = enabled && cfg.engramCloudLocalAutosync,
            postgresState = if (mode == EngramCloudCore.PostgresMode.SHARED && !sharedInstalled) "uninstalled" else state(pgDaemon),
            cloudState = state(EngramCloudCore.CLOUD_DAEMON),
            port = EngramCloudCore.CLOUD_PORT,
            hasCredentials = saved is EngramCloudCore.SecretsFile.Loaded,
            sharedPostgres = mode == EngramCloudCore.PostgresMode.SHARED,
        )
    }

    /** Admin-only on-demand credentials + ready-to-copy client setup snippets; null if the secrets are unavailable. */
    fun credentials(
        cfg: Config,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
    ): EngramCloudCore.Credentials? {
        val secrets = ensureSecrets(apps, app) ?: return null
        val tailnet = EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)
        val dns = if (tailnet) tailscaleDns else null
        return EngramCloudCore.buildCredentials(secrets, cfg.engramCloudAllowedProjects, dns)
    }

    /**
     * The projects already enrolled for cloud sync, read from Engram's own store, or an empty list
     * when it can't be read. Autosync re-enrolls them once the tunnel host is known, which repairs an
     * enrollment made while Tailscale was down (it records the loopback http URL, which Engram then
     * refuses to use with a bearer token).
     */
    fun enrolledProjects(alpine: Alpine): List<String> {
        val db = File(alpine.root, "root/.engram/engram.db")
        if (!db.isFile) return emptyList()
        return try {
            SQLiteDatabase.openDatabase(
                db.path, null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                DatabaseErrorHandler { },
            ).use { d ->
                d.rawQuery("SELECT project FROM sync_enrolled_projects", null).use { c ->
                    buildList { while (c.moveToNext()) c.getString(0)?.let(::add) }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Enrolls one project in the phone's local Engram store (`engram cloud enroll <project>`). */
    fun enrollLocalProject(alpine: Alpine, project: String, serverUrl: String = EngramCloudCore.LOCAL_URL): String? {
        val clean = EngramCloudCore.normalizeProject(project)
            ?: return "Enter a valid project name"
        val argv = EngramCloudCore.enrollLocalCommand(clean, serverUrl)
        val cmd = alpine.command(
            argv = argv,
            env = mapOf("HOME" to "/root", "ENGRAM_PORT" to "7437"),
            binds = emptyList(),
        )
        return try {
            val pb = ProcessBuilder(cmd)
            pb.environment().putAll(alpine.processEnv())
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val out = StringBuilder()
            val reader = Thread {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { out.append(it.readText()) }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor(ACTION_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!done) {
                proc.destroyForcibly()
                return "Timed out waiting for engram cloud enroll"
            }
            reader.join(1000)
            if (proc.exitValue() == 0) null
            else out.toString().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(200)
                ?: "Could not enroll project"
        } catch (e: Exception) {
            e.message ?: "Could not run engram cloud enroll"
        }
    }
}
