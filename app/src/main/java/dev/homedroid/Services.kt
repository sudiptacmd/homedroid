package dev.homedroid

import android.content.Context
import android.os.Build
import java.io.File

object Services {
    private const val WAIT_FOR_DIR =
        "[ -d \"\$1\" ] && [ -w \"\$1\" ] || " +
            "{ echo \"Storage \$1 is not available (card or drive removed?)\"; exit 1; }; shift; exec \"\$@\""

    /** Where the managed tunnel's token lives, relative to the Alpine root. */
    private const val TUNNEL_TOKEN_FILE = "root/.homedroid-tunnel-token"

    /** Writes [value] to [file] with 0600, only when it changed. */
    private fun writeSecret(file: File, value: String) {
        if (file.isFile && file.length() < 4096 && file.readText() == value) return
        file.parentFile?.mkdirs()
        file.writeText(value)
        FsCore.chmod(file, 0x180)
    }

    /**
     * Checked on every (re)start, so an app whose card was removed waits for it to come back
     * instead of writing somewhere else.
     */
    private fun waitFor(dir: String?, command: List<String>) =
        if (dir == null) command else listOf("/system/bin/sh", "-c", WAIT_FOR_DIR, "sh", dir) + command

    /** One process of a multi-service app, in its image's rootfs or in Alpine. */
    private fun serviceSpec(
        app: AppDef, svc: ServiceDef, apps: Apps, alpine: Alpine, p: Paths, storageDir: String?,
        procEnv: Map<String, String>,
    ): Spec {
        val rootfs = svc.image?.let { apps.imageDir(app, it) } ?: alpine.root
        val image = svc.image?.let { ImageConfig.read(rootfs) }
        val argv = if (svc.replaceCmdWithArgs) {
            CustomAppsCore.resolveArgv(image?.entrypoint.orEmpty(), image?.cmd.orEmpty(), svc.run, svc.args)
        } else {
            (svc.run ?: image?.let { it.entrypoint + it.cmd }.orEmpty()) + svc.args
        }.let { if (svc.replaceCmdWithArgs) CustomAppsCore.safeArgv(it) else it }
        val secret = if (svc.env.values.any { "{{secret}}" in it }) apps.secret(app) else ""
        val env = svc.env.mapValues { it.value.replace("{{secret}}", secret) }
        val binds = svc.binds.map { (host, guest) ->
            val path = when {
                host == "@storage" -> storageDir ?: File(apps.dataDir(app), "storage").path
                host == "@helpers" -> alpine.helpersDir.path
                host.startsWith("@data/") -> File(apps.dataDir(app), host.removePrefix("@data/")).path
                else -> host
            }
            File(path).mkdirs()
            path to guest
        }
        val usesStorage = svc.binds.any { it.first == "@storage" }
        val baseEnv = image?.env ?: Alpine.BASE_ENV
        val command = alpine.daemonCommand(
            "${app.id}-${svc.name}", argv, env, binds,
            rootfs = rootfs,
            workdir = svc.workdir?.takeIf { it.isNotEmpty() } ?: image?.workdir ?: "/root",
            baseEnv = baseEnv,
            sysvipc = svc.sysvipc,
        )
        // Scratch/distroless images have no env: their variables travel through proot's own environment,
        // without the ones that would act on proot itself.
        val effectiveProcEnv =
            if (svc.image != null && RootfsCore.envBinary(rootfs) == null) RootfsCore.hostSafeEnv(baseEnv + env) + procEnv
            else procEnv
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
        return StartOrderCore.waits(
            StartOrderCore.effective(catalog, user, known),
            running.associate { it.id to it.serviceNames },
            apps.catalog.associate { it.id to it.port },
        )
    }

    fun enabled(ctx: Context, p: Paths, c: Config, skipAppIds: Set<String> = emptySet()): List<Spec> = buildList {
        val alpine = Alpine(ctx, p)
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
        // cloudflared's token goes in a 0600 file inside Alpine rather than the environment:
        // Alpine.command passes env as `env -i NAME=value` arguments, which `ps` shows.
        val tokenFile = File(alpine.root, TUNNEL_TOKEN_FILE)
        if (c.tunnelToken.isNotEmpty() && !c.isDisabled("tunnel")) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Android 8+ keeps the native launch it has always had; the token goes through
                // the environment so it doesn't show up in `ps`.
                add(
                    Spec(
                        "cloudflared",
                        listOf(p.exe("cloudflared"), "tunnel", "--no-autoupdate", "run"),
                        mapOf("TUNNEL_TOKEN" to c.tunnelToken),
                    )
                )
            } else if (alpine.installed) {
                // Use Alpine's resolv.conf: Android has no /etc/resolv.conf, so Go's resolver in
                // cloudflared otherwise falls back to the unusable loopback resolver [::1]:53.
                writeSecret(tokenFile, c.tunnelToken)
                add(
                    Spec(
                        "cloudflared",
                        alpine.command(
                            listOf(
                                p.exe("cloudflared"), "tunnel", "--no-autoupdate", "run",
                                "--token-file", "/$TUNNEL_TOKEN_FILE",
                            ),
                        ),
                        alpine.processEnv(),
                    )
                )
            } else {
                // Without Alpine, keep the native launch: cgo sends DNS to Android's resolver.
                add(
                    Spec(
                        "cloudflared",
                        listOf(p.exe("cloudflared"), "tunnel", "--no-autoupdate", "run"),
                        mapOf("TUNNEL_TOKEN" to c.tunnelToken, "GODEBUG" to "netdns=cgo"),
                    )
                )
            }
        } else if (c.tunnelToken.isEmpty()) {
            tokenFile.delete()
        }
        if (c.tailscaleEnabled) add(Tailscale(p, c).spec())
        // llama.cpp is built for Android itself (LlamaRuntime), so it needs no Alpine.
        Ai.spec(ctx)?.let(::add)
        if (alpine.installed) {
            val deploys = Deploys(ctx, p)
            for (d in deploys.all()) deploys.spec(d, alpine)?.let(::add)
            val procEnv = alpine.processEnv()
            val apps = Apps(ctx, p)
            for (app in apps.installed().filterNot { c.isDisabled(it.id) || it.id in skipAppIds }) {
                val dir = app.storagePath?.let { c.storageDir(app) }
                if (app.services.isEmpty()) {
                    val binds = if (dir != null) listOf(dir to app.storagePath!!) else emptyList()
                    add(Spec(app.id, waitFor(dir, alpine.daemonCommand(app.id, app.run, app.env, binds)), procEnv))
                } else {
                    for (svc in app.services) add(serviceSpec(app, svc, apps, alpine, p, dir, procEnv))
                }
            }
        }
    }
}
