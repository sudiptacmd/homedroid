package dev.homedroid

import android.content.Context
import java.io.File

object Services {
    private const val WAIT_FOR_DIR =
        "[ -d \"\$1\" ] && [ -w \"\$1\" ] || " +
            "{ echo \"Storage \$1 is not available (card or drive removed?)\"; exit 1; }; shift; exec \"\$@\""

    /**
     * Checked on every (re)start, so an app whose card was removed waits for it to come back
     * instead of writing somewhere else.
     */
    private fun waitFor(dir: String?, command: List<String>) =
        if (dir == null) command else listOf("/system/bin/sh", "-c", WAIT_FOR_DIR, "sh", dir) + command

    /** One process of a multi-service app, in its image's rootfs or in Alpine. */
    private fun serviceSpec(
        app: AppDef, svc: ServiceDef, apps: Apps, alpine: Alpine, p: Paths, storageDir: String?,
        procEnv: Map<String, String>, tailscaleProxy: Boolean = false,
    ): Spec {
        val rootfs = svc.image?.let { apps.imageDir(app, it) } ?: alpine.root
        val image = svc.image?.let { ImageConfig.read(rootfs) }
        val argv = if (svc.replaceCmdWithArgs) {
            CustomAppsCore.resolveArgv(image?.entrypoint.orEmpty(), image?.cmd.orEmpty(), svc.run, svc.args)
        } else {
            (svc.run ?: image?.let { it.entrypoint + it.cmd }.orEmpty()) + svc.args
        }.let { if (svc.replaceCmdWithArgs) CustomAppsCore.safeArgv(it) else it }
        val secret = if (svc.env.values.any { "{{secret}}" in it }) apps.secret(app) else ""
        val resolvedEnv = svc.env.mapValues { it.value.replace("{{secret}}", secret) }
        val env = if (app.id == T3CodeCore.APP_ID) {
            T3CodeCore.serverEnv(resolvedEnv, tailscaleProxy, Tailscale.PROXY_PORT)
        } else resolvedEnv
        val binds = svc.binds.map { (host, guest) ->
            val path = when {
                host == "@storage" -> storageDir ?: File(apps.dataDir(app), "storage").path
                host == "@helpers" -> alpine.helpersDir.path
                host.startsWith("@image/") -> RootfsCore.resolve(rootfs, host.removePrefix("@image/")).path
                host.startsWith("@data/") -> File(apps.dataDir(app), host.removePrefix("@data/")).path
                else -> host
            }
            File(path).mkdirs()
            path to guest
        }
        val linkStore = Apps.linkStore(apps.dataDir(app), svc)
        val usesStorage = svc.binds.any { it.first == "@storage" }
        val baseEnv = image?.env ?: Alpine.BASE_ENV
        val command = alpine.daemonCommand(
            "${app.id}-${svc.name}", argv, env, binds + listOfNotNull(linkStore?.let { it.path to it.path }),
            rootfs = rootfs,
            workdir = svc.workdir?.takeIf { it.isNotEmpty() } ?: image?.workdir ?: "/root",
            baseEnv = baseEnv,
            sysvipc = svc.sysvipc,
        )
        // Scratch/distroless images have no env: their variables travel through proot's own environment,
        // without the ones that would act on proot itself.
        val effectiveProcEnv =
            (if (svc.image != null && RootfsCore.envBinary(rootfs) == null) RootfsCore.hostSafeEnv(baseEnv + env) + procEnv
            else procEnv) + Apps.linkStoreEnv(linkStore)
        return Spec("${app.id}-${svc.name}", waitFor(storageDir.takeIf { usesStorage }, command), effectiveProcEnv)
    }

    /**
     * What each running app daemon waits for before its first start: the ports of the modules it starts after
     * (catalog `after` plus the user's choice) that are installed, on and supervised. Kept out of [Spec] so
     * restarting or toggling a dependency never restarts its dependents.
     */
    fun startWaits(ctx: Context, p: Paths, c: Config, skipAppIds: Set<String> = emptySet()): Map<String, List<StartOrderCore.Wait>> {
        if (!Alpine(ctx, p).installed) return emptyMap()
        val apps = Apps(ctx, p)
        val known = apps.catalog.map { it.id }.toSet()
        val catalog = apps.catalog.associate { it.id to it.after }
        val user = known.associateWith { c.startAfter(it) }.filterValues { it.isNotEmpty() }
        val running = apps.installed().filterNot { c.isDisabled(it.id) || it.id in skipAppIds }
        val base = StartOrderCore.waits(
            StartOrderCore.effective(catalog, user, known),
            running.associate { it.id to it.serviceNames },
            apps.catalog.associate { it.id to it.port },
        )
        return T3CodeCore.withTailscaleProxyWait(
            waits = base,
            t3codeRunning = running.any { it.id == T3CodeCore.APP_ID },
            tailscaleProxyEnabled = c.tailscaleEnabled && c.tailscaleProxy,
            proxyPort = Tailscale.PROXY_PORT,
        )
    }

    fun enabled(ctx: Context, p: Paths, c: Config, skipAppIds: Set<String> = emptySet()): List<Spec> = buildList {
        // sshd also serves the dashboard's terminal, so it runs even with SSH off: then it only
        // listens on loopback, on a port picked by the system.
        add(
            Spec(
                "sshd", listOf(
                    p.exe("sshd"),
                    "-listen", if (c.sshEnabled) ":${c.sshPort}" else "127.0.0.1:0",
                    "-hostkey", p.hostKey.path,
                    "-authorized-keys", p.authorizedKeys.path,
                    "-home", p.home.path,
                ) + LogStoreCore.sshdSessionLogArgs(p.sessionLog.path, c.memoryOnlyLogs) + listOf(
                    "-terminal-listen", "127.0.0.1:${Terminal.port(c.sshPort)}",
                ),
                mapOf("HOMEDROID_TERMINAL_TOKEN" to Terminal.token),
            )
        )
        if (c.webEnabled) add(
            Spec(
                "caddy",
                CaddyConfigCore.launch(p.caddyAdminSocket.path, listOf(p.exe("caddy"), "run", "--config", p.caddyfile.path, "--adapter", "caddyfile")),
                CaddyConfigCore.env(p.caddyAdminSocket.path),
            )
        )
        if (c.tunnelToken.isNotEmpty() && !c.isDisabled("tunnel")) add(
            // Token goes through the environment so it doesn't show up in `ps`.
            Spec(
                "cloudflared",
                listOf(p.exe("cloudflared"), "tunnel", "--no-autoupdate", "run"),
                mapOf("TUNNEL_TOKEN" to c.tunnelToken),
            )
        )
        if (c.tailscaleEnabled) add(Tailscale(p, c).spec())
        // llama.cpp is built for Android itself (LlamaRuntime), so it needs no Alpine.
        Ai.spec(ctx)?.let(::add)
        val alpine = Alpine(ctx, p)
        if (alpine.installed) {
            val deploys = Deploys(ctx, p)
            for (d in deploys.all()) deploys.spec(d, alpine)?.let(::add)
            for (spec in ComposeStacks(ctx, p).specs(alpine)) add(spec)
            val procEnv = alpine.processEnv()
            val apps = Apps(ctx, p)
            for (app in apps.installed().filterNot { c.isDisabled(it.id) || it.id in skipAppIds }) {
                val dir = app.storagePath?.let { c.storageDir(app) }
                if (app.services.isEmpty()) {
                    val baseBinds = if (dir != null) listOf(dir to app.storagePath!!) else emptyList()
                    val tsBinds by lazy {
                        val tsDir = java.io.File(p.root, "tailscale").also { it.mkdirs() }
                        listOf(
                            p.bin.path to GentleShellCore.TAILSCALE_BIN_GUEST,
                            tsDir.path to GentleShellCore.TAILSCALE_DIR_GUEST,
                        )
                    }
                    val runs = buildList {
                        if (app.id == GentleShellCore.APP_ID) {
                            if (c.gentleShellServerEnabled) {
                                p.authorizedKeys.parentFile?.mkdirs()
                                if (!p.authorizedKeys.exists()) p.authorizedKeys.writeText("")
                                val sshBinds = baseBinds + tsBinds + (p.authorizedKeys.path to GentleShellCore.AUTHORIZED_KEYS_GUEST)
                                add(Triple(GentleShellCore.SSH_DAEMON, GentleShellCore.sshBridgeCommand(), sshBinds to app.env))
                                add(Triple(GentleShellCore.SERVER_DAEMON, GentleShellCore.serverCommand(c.gentleShellPhoneAccess), (baseBinds + tsBinds) to app.env))
                            }
                        } else if (app.id == EngramCloudCore.APP_ID) {
                            val cloudOn = c.engramCloudEnabled
                            val localAutosync = cloudOn && c.engramCloudLocalAutosync && EngramCloudCore.tailnetOn(c.tailscaleAppRoutes)
                            val secrets = if (cloudOn) EngramCloud.ensureSecrets(apps, app) else null
                            val localEnv = EngramCloudCore.localEngramEnv(app.env, cloudOn, localAutosync, secrets)
                            val localBinds = if (localAutosync) baseBinds + tsBinds else baseBinds
                            // Re-enroll what is enrolled, so an enrollment made while Tailscale was
                            // down (loopback http, which Engram won't send a token to) repairs itself.
                            val enrolled = if (localAutosync) EngramCloud.enrolledProjects(alpine) else emptyList()
                            add(
                                Triple(
                                    app.id,
                                    EngramCloudCore.localEngramCommand(
                                        cloudOn, localAutosync, Tailscale.PROXY_PORT, enrolled = enrolled,
                                    ),
                                    localBinds to localEnv,
                                ),
                            )
                            if (cloudOn && secrets != null) {
                                // Cloud reuses the catalog's PostgreSQL module when it is installed and
                                // on; otherwise it keeps its own database on :5434.
                                val mode = EngramCloud.postgresMode(apps, c, alpine, app)
                                if (mode == EngramCloudCore.PostgresMode.DEDICATED) {
                                    add(Triple(EngramCloudCore.POSTGRES_DAEMON, EngramCloudCore.postgresCommand(), baseBinds to EngramCloudCore.postgresEnv(secrets.pgPassword)))
                                    add(Triple(EngramCloudCore.CLOUD_DAEMON, EngramCloudCore.cloudServeCommand(), baseBinds to EngramCloudCore.cloudServeEnv(secrets, c.engramCloudAllowedProjects)))
                                } else {
                                    val pgApp = apps.catalog.firstOrNull { it.id == EngramCloudCore.SHARED_POSTGRES_APP_ID }
                                    if (pgApp != null && apps.isInstalled(pgApp) && !c.isDisabled(pgApp.id) && pgApp.id !in skipAppIds) {
                                        // The module's admin password arrives as a bound 0600 file, never as an
                                        // `env -i` argument: proot exposes those in /proc/<pid>/cmdline.
                                        apps.secret(pgApp)
                                        val pgSecret = java.io.File(apps.dataDir(pgApp), ".secret")
                                        add(
                                            Triple(
                                                EngramCloudCore.CLOUD_DAEMON,
                                                EngramCloudCore.cloudServeCommand(EngramCloudCore.SHARED_POSTGRES_PORT, sharedPostgres = true),
                                                (baseBinds + (pgSecret.path to EngramCloudCore.SHARED_POSTGRES_SECRET_GUEST)) to
                                                    EngramCloudCore.cloudServeEnv(
                                                        secrets,
                                                        c.engramCloudAllowedProjects,
                                                        sharedPostgres = true,
                                                    ),
                                            ),
                                        )
                                    }
                                }
                            }
                        } else {
                            val appBinds = if (app.id == "openmausbot") baseBinds + tsBinds else baseBinds
                            add(Triple(app.id, app.run, appBinds to app.env))
                        }
                    }
                    for ((name, runCmd, bindsAndEnv) in runs) {
                        val (binds, env) = bindsAndEnv
                        add(Spec(name, waitFor(dir, alpine.daemonCommand(name, runCmd, env, binds, sysvipc = EngramCloudCore.needsSysvipc(name))), procEnv))
                    }
                } else {
                    val tailscaleProxy = c.tailscaleEnabled && c.tailscaleProxy
                    if (app.id == T3CodeCore.APP_ID) T3Code.syncAgentToolsFiles(apps, app, c.t3CodeAgentToolsEnabled)
                    for (svc in app.services) add(serviceSpec(app, svc, apps, alpine, p, dir, procEnv, tailscaleProxy))
                }
            }
        }
        // A user's own startup script, supervised like any module (see [CustomStartup]).
        CustomStartup.spec(c.customStartupScript)?.let(::add)
    }
}
