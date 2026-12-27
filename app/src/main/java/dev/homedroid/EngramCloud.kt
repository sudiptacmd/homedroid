package dev.homedroid

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Persists Engram Cloud secrets (0600 on disk), manages its Tailscale Serve route,
 * reports non-blocking polled status, and runs explicit local project enrollment.
 */
object EngramCloud {
    private const val SECRETS_FILE = "cloud-secrets.json"
    private const val ACTION_TIMEOUT_SEC = 20L
    private val secretsLock = Any()

    private fun secretsFile(apps: Apps, app: AppDef): File =
        File(apps.dataDir(app), SECRETS_FILE)

    /** Reads existing cloud secrets or generates and persists a new set once (0600). */
    fun ensureSecrets(apps: Apps, app: AppDef): EngramCloudCore.Secrets = synchronized(secretsLock) {
        readSecretsLocked(apps, app) ?: EngramCloudCore.Secrets.generate().also { writeSecretsLocked(apps, app, it) }
    }

    /** Returns persisted secrets if already created, without generating new ones (safe for read-only checks). */
    fun existingSecrets(apps: Apps, app: AppDef): EngramCloudCore.Secrets? = synchronized(secretsLock) {
        readSecretsLocked(apps, app)
    }

    /**
     * Rotates the sync bearer token (and optionally the dashboard admin token), keeping Postgres
     * password, JWT secret, and token pepper intact.
     */
    fun rotateSecrets(apps: Apps, app: AppDef, rotateAdmin: Boolean = false): EngramCloudCore.Secrets =
        synchronized(secretsLock) {
            val cur = readSecretsLocked(apps, app) ?: EngramCloudCore.Secrets.generate()
            val next = cur.copy(
                cloudToken = EngramCloudCore.randomHex(32),
                adminToken = if (rotateAdmin) EngramCloudCore.randomHex(32) else cur.adminToken,
            )
            writeSecretsLocked(apps, app, next)
            next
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
        daemonsByName: Map<String, Supervisor.Daemon>,
        tailscaleDns: String?,
    ): EngramCloudCore.Status {
        val enabled = cfg.engramCloudEnabled
        val tailnet = enabled && EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)
        val dns = if (tailnet) tailscaleDns else null
        return EngramCloudCore.Status(
            enabled = enabled,
            tailscaleOn = tailnet,
            tailscaleUrl = EngramCloudCore.tailscaleUrl(dns),
            dashboardUrl = EngramCloudCore.dashboardUrl(dns),
            localUrl = EngramCloudCore.LOCAL_URL,
            allowedProjects = EngramCloudCore.normalizeAllowedProjects(cfg.engramCloudAllowedProjects)
                ?: EngramCloudCore.DEFAULT_ALLOWED_PROJECTS,
            localAutosync = enabled && cfg.engramCloudLocalAutosync,
            postgresState = daemonsByName[EngramCloudCore.POSTGRES_DAEMON]?.state?.name?.lowercase() ?: "stopped",
            cloudState = daemonsByName[EngramCloudCore.CLOUD_DAEMON]?.state?.name?.lowercase() ?: "stopped",
            port = EngramCloudCore.CLOUD_PORT,
            hasCredentials = secretsFile(apps, app).isFile,
        )
    }

    /** Admin-only on-demand credentials + ready-to-copy client setup snippets. */
    fun credentials(
        cfg: Config,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
    ): EngramCloudCore.Credentials {
        val secrets = ensureSecrets(apps, app)
        val tailnet = EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)
        val dns = if (tailnet) tailscaleDns else null
        return EngramCloudCore.buildCredentials(secrets, cfg.engramCloudAllowedProjects, dns)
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

    private fun readSecretsLocked(apps: Apps, app: AppDef): EngramCloudCore.Secrets? {
        val f = secretsFile(apps, app)
        if (!f.isFile) return null
        return runCatching { EngramCloudCore.Secrets.fromJson(f.readText()) }.getOrNull()
    }

    private fun writeSecretsLocked(apps: Apps, app: AppDef, secrets: EngramCloudCore.Secrets) {
        val dir = apps.dataDir(app).also { it.mkdirs() }
        val target = File(dir, SECRETS_FILE)
        val tmp = File(dir, "$SECRETS_FILE.tmp")
        tmp.delete()
        tmp.createNewFile()
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        tmp.setWritable(false, false)
        tmp.setWritable(true, true)
        tmp.writeText(secrets.toJson().toString(2))
        if (!tmp.renameTo(target)) {
            target.delete()
            target.createNewFile()
            target.setReadable(false, false)
            target.setReadable(true, true)
            target.setWritable(false, false)
            target.setWritable(true, true)
            target.writeText(secrets.toJson().toString(2))
            tmp.delete()
        }
    }
}
