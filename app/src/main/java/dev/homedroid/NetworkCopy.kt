package dev.homedroid

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Keep transfers off the server scheduler. Only package installation needs the installer queue. */
internal class NetworkCopy(private val ctx: Context, private val installer: ExecutorService) {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val prefs = ctx.getSharedPreferences("network-copy", Context.MODE_PRIVATE)
    private val network = ctx.getSystemService(ConnectivityManager::class.java)
    private val alpine by lazy { Alpine(ctx, Paths(ctx)) }

    private fun wifi() = network.getNetworkCapabilities(network.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    fun start() {
        worker.scheduleWithFixedDelay({ runCatching { tick() } }, 5, 30, TimeUnit.SECONDS)
    }

    fun stop() { worker.shutdownNow() }

    private fun current(id: String) = !worker.isShutdown && prefs.getString("id", null) == id

    private fun status(id: String, state: String, minutes: Int) {
        if (!current(id)) return
        val now = System.currentTimeMillis()
        prefs.edit().putString("state", state).putLong("time", now)
            .putLong("next", now + minutes * 60000L).apply()
    }

    private fun tick() {
        val id = prefs.getString("id", null) ?: return
        if (System.currentTimeMillis() < prefs.getLong("next", 0)) return
        if (!wifi()) {
            if (prefs.getString("state", "") != "wait") status(id, "wait", 0)
            return
        }
        try {
            val target = checkNotNull(NetworkCopyCore.parse(prefs.getString("target", "").orEmpty()))
            val marker = checkNotNull(prefs.getString("marker", null))
            val username = prefs.getString("username", "").orEmpty()
            val password = SecretStore(prefs).get("password").orEmpty()
            val credentials = NetworkCopyCore.credentials(username, password)
            if (credentials == null) {
                status(id, "auth", 15)
                return
            }
            check(Storage.hasAccess(ctx))
            status(id, "running", 0)
            val binary = File(alpine.root, "usr/bin/rclone")
            if (!binary.isFile) installer.submit {
                if (current(id) && wifi()) {
                    alpine.ensure {}
                    check(alpine.run("apk add --no-cache rclone", {}) == 0)
                }
            }.get()
            check(binary.isFile && current(id))
            val pass = obscure(credentials.password)
            val root = Environment.getExternalStorageDirectory().canonicalFile
            val sources = NetworkCopyCore.folders.map { File(root, it) }.filter { it.exists() }
            check(sources.isNotEmpty())
            for (dir in sources) {
                check(dir.isDirectory && dir.canonicalFile == dir && dir.canRead())
                // The marker filename must match exactly. Never create a share or provision a new destination.
                execute(id, target, credentials.username, pass,
                    listOf("lsf", target.remote, "--files-only", "--include", marker), marker = marker)
                execute(id, target, credentials.username, pass, NetworkCopyCore.copy(target, dir.name), source = dir)
            }
            status(id, "done", 360)
        } catch (_: Exception) {
            status(id, "error", 15)
        }
    }

    /** rclone requires its SMB password obscured. Feed it over stdin so it never appears in argv. */
    private fun obscure(password: String): String {
        val process = rclone(listOf("obscure", "-"))
        process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(password); it.newLine() }
        val value = process.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
        check(process.waitFor() == 0 && value.isNotEmpty()) { "Could not prepare SMB credentials" }
        return value
    }

    /** Runs rclone with its environment on the process, never embedded in the proot argv. */
    private fun rclone(args: List<String>, binds: List<Pair<String, String>> = emptyList(), env: Map<String, String> = emptyMap()): Process {
        val full = alpine.command(listOf("/usr/bin/rclone") + args, binds = binds, baseEnv = emptyMap())
        val envAt = full.indexOf("/usr/bin/env")
        check(envAt >= 0 && full.getOrNull(envAt + 1) == "-i")
        val command = full.take(envAt) + full.drop(envAt + 2)
        return ProcessBuilder(command).apply {
            environment().putAll(alpine.processEnv())
            environment().putAll(GUEST_ENV)
            environment().putAll(env)
            redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
        }.start()
    }

    private fun execute(id: String, target: NetworkCopyCore.Target, username: String, password: String,
                        args: List<String>,
                        source: File? = null, marker: String? = null) {
        check(current(id) && wifi())
        val env = mapOf("RCLONE_CONFIG_HDD_TYPE" to "smb",
            "RCLONE_CONFIG_HDD_HOST" to target.host, "RCLONE_CONFIG_HDD_USER" to username,
            "RCLONE_CONFIG_HDD_PASS" to password)
        val binds = if (source == null) emptyList() else listOf(source.path to "/mnt/source")
        val process = rclone(listOf("--config", "/dev/null", "--quiet", "--contimeout", "12s", "--timeout", "60s") + args,
            binds = binds, env = env)
        try {
            while (!process.waitFor(2, TimeUnit.SECONDS)) check(current(id) && wifi())
            check(process.exitValue() == 0)
            if (marker != null) check(process.inputStream.bufferedReader().readLine() == marker)
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
            process.outputStream.close()
        }
    }

    companion object {
        private val GUEST_ENV = mapOf(
            "HOME" to "/root", "USER" to "root", "LANG" to "C.UTF-8", "TERM" to "xterm-256color",
            "TMPDIR" to "/tmp", "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        )
    }
}
