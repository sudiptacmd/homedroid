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
            val root = Environment.getExternalStorageDirectory().canonicalFile
            val sources = NetworkCopyCore.folders.map { File(root, it) }.filter { it.exists() }
            check(sources.isNotEmpty())
            for (dir in sources) {
                check(dir.isDirectory && dir.canonicalFile == dir && dir.canRead())
                // The marker filename must match exactly. Never create a share or provision a new destination.
                execute(id, target, listOf("lsf", target.remote, "--files-only", "--include", marker), marker = marker)
                execute(id, target, NetworkCopyCore.copy(target, dir.name), source = dir)
            }
            status(id, "done", 360)
        } catch (_: Exception) {
            status(id, "error", 15)
        }
    }

    private fun execute(id: String, target: NetworkCopyCore.Target, args: List<String>,
                        source: File? = null, marker: String? = null) {
        check(current(id) && wifi())
        val env = mapOf("RCLONE_CONFIG_HDD_TYPE" to "smb",
            "RCLONE_CONFIG_HDD_HOST" to target.host, "RCLONE_CONFIG_HDD_USER" to "guest")
        val binds = if (source == null) emptyList() else listOf(source.path to "/mnt/source")
        val cmd = alpine.command(listOf("/usr/bin/rclone", "--config", "/dev/null",
            "--quiet", "--contimeout", "12s", "--timeout", "60s") + args, env, binds)
        val process = ProcessBuilder(cmd).apply {
            environment().putAll(alpine.processEnv())
            redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
        }.start()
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
}
