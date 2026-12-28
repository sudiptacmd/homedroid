package dev.homedroid

import android.system.Os
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * SFTP client driven by Alpine's `sftp` / `ssh-keyscan` (`openssh-client`).
 *
 * Security invariants:
 * - Never invokes `/bin/sh -c` with user-supplied values; every process runs via an explicit argv list.
 * - Never disables host-key checking (`StrictHostKeyChecking=yes` with a pinned `UserKnownHostsFile`).
 *   First connections (empty `sftpHostKeyFingerprint`) use TOFU and return the scanned SHA-256
 *   fingerprint so the caller can pin it permanently.
 * - Secrets (password via `SSH_ASKPASS` file, private key file) live only in a `0700` temp directory
 *   with `0600` file permissions and are deleted in `finally`.
 */
class SftpClient(
    private val alpine: Alpine,
    private val paths: Paths,
    private val config: RemoteBackupCore.RemoteConfig,
    private val password: String? = null,
    private val privateKey: String? = null,
) {
    data class TestResult(val message: String, val fingerprint: String, val tofu: Boolean)
    data class HostKey(val knownHostsText: String, val fingerprint: String, val tofu: Boolean)

    private val sftpBin get() = File(alpine.root, "usr/bin/sftp")
    private val keyscanBin get() = File(alpine.root, "usr/bin/ssh-keyscan")

    /** Verifies Alpine and `openssh-client` are present; throws a clear message when missing. */
    fun ensureReady(autoInstall: Boolean, log: (String) -> Unit = {}) {
        if (!alpine.installed) {
            if (!autoInstall) throw IOException("SFTP requires Alpine Linux and openssh-client installed first")
            alpine.ensure(log)
        }
        if (!sftpBin.exists() || !keyscanBin.exists()) {
            if (!autoInstall) {
                throw IOException("SFTP client (openssh-client) isn't installed in Alpine yet. Run a backup once or run 'apk add openssh-client' in Alpine.")
            }
            log("Installing openssh-client in Alpine for SFTP…")
            val rc = alpine.run("apk add --no-cache openssh-client", log)
            if (rc != 0 || !sftpBin.exists() || !keyscanBin.exists()) {
                throw IOException("Could not install openssh-client in Alpine (exit $rc)")
            }
        }
    }

    /** Tests connectivity, host key verification, and authentication. Returns the verified/TOFU fingerprint. */
    fun test(autoInstall: Boolean = false, log: (String) -> Unit = {}): TestResult {
        ensureReady(autoInstall, log)
        val hk = resolveHostKey()
        val batch = if (config.sftpPath.isNotEmpty()) {
            "ls ${RemoteBackupCore.sftpQuote(config.sftpPath)}\n"
        } else {
            "pwd\n"
        }
        val (rc, output) = runSftp(batch, hk.knownHostsText, stageDir = null, timeoutSeconds = 30)
        if (rc != 0 && config.sftpPath.isNotEmpty() && output.contains("No such file", ignoreCase = true)) {
            // Base path may not exist yet — verify auth and login with pwd.
            val (rcPwd, outPwd) = runSftp("pwd\n", hk.knownHostsText, stageDir = null, timeoutSeconds = 30)
            if (rcPwd != 0) throw IOException(summarizeError(outPwd, rcPwd))
            return TestResult("Connected (remote folder will be created on first backup)", hk.fingerprint, hk.tofu)
        }
        if (rc != 0) throw IOException(summarizeError(output, rc))
        val msg = if (hk.tofu) "Connected — verify and save host key fingerprint" else "Connected to SFTP server"
        return TestResult(msg, hk.fingerprint, hk.tofu)
    }

    /** Creates [remoteDir] recursively using `-mkdir` (missing segments are created; existing ones ignored). Returns verified fingerprint. */
    fun ensureDir(remoteDir: String): HostKey {
        val hk = resolveHostKey()
        val cmd = mkdirBatch(remoteDir)
        if (cmd.isNotEmpty()) {
            val (rc, output) = runSftp(cmd, hk.knownHostsText, stageDir = null, timeoutSeconds = 45)
            if (rc != 0) throw IOException(summarizeError(output, rc))
        }
        return hk
    }

    /** Uploads [localFile] to [remotePath], creating parent directories first. Returns verified/TOFU [HostKey]. */
    fun put(localFile: File, remotePath: String): HostKey {
        require(localFile.isFile) { "Local backup file is missing: ${localFile.name}" }
        val hk = resolveHostKey()
        val parent = remotePath.substringBeforeLast('/', "")
        val batch = buildString {
            if (parent.isNotEmpty()) append(mkdirBatch(parent))
            val guestLocal = "$STAGE_MOUNT/${localFile.name}"
            append("put ").append(RemoteBackupCore.sftpQuote(guestLocal)).append(' ').append(RemoteBackupCore.sftpQuote(remotePath)).append('\n')
        }
        val (rc, output) = runSftp(batch, hk.knownHostsText, stageDir = localFile.parentFile, timeoutSeconds = 1800)
        if (rc != 0) throw IOException(summarizeError(output, rc))
        return hk
    }

    /** Downloads [remotePath] into [destFile]. */
    fun get(remotePath: String, destFile: File): HostKey {
        val hk = resolveHostKey()
        val parentDir = destFile.parentFile ?: throw IOException("Invalid download target")
        if (!parentDir.isDirectory && !parentDir.mkdirs()) throw IOException("Could not create staging directory")
        val guestLocal = "$STAGE_MOUNT/${destFile.name}"
        val batch = "get ${RemoteBackupCore.sftpQuote(remotePath)} ${RemoteBackupCore.sftpQuote(guestLocal)}\n"
        val (rc, output) = runSftp(batch, hk.knownHostsText, stageDir = parentDir, timeoutSeconds = 1800)
        if (rc != 0 || !destFile.isFile) throw IOException(summarizeError(output, rc))
        return hk
    }

    /** Lists [remoteDir] via `ls -l`. Returns empty list when the directory does not exist yet. */
    fun list(remoteDir: String): Pair<List<RemoteBackupCore.RemoteFile>, HostKey> {
        val hk = resolveHostKey()
        val batch = "ls -l ${RemoteBackupCore.sftpQuote(remoteDir)}\n"
        val (rc, output) = runSftp(batch, hk.knownHostsText, stageDir = null, timeoutSeconds = 45)
        if (rc != 0) {
            if (output.contains("No such file", ignoreCase = true) || output.contains("not found", ignoreCase = true)) {
                return emptyList<RemoteBackupCore.RemoteFile>() to hk
            }
            throw IOException(summarizeError(output, rc))
        }
        return RemoteBackupCore.parseSftpLs(output, remoteDir) to hk
    }

    /** Deletes [remotePath] on the SFTP server. Ignores missing files. */
    fun rm(remotePath: String): HostKey {
        val hk = resolveHostKey()
        val batch = "rm ${RemoteBackupCore.sftpQuote(remotePath)}\n"
        val (rc, output) = runSftp(batch, hk.knownHostsText, stageDir = null, timeoutSeconds = 45)
        if (rc != 0 && !output.contains("No such file", ignoreCase = true)) {
            throw IOException(summarizeError(output, rc))
        }
        return hk
    }

    private fun resolveHostKey(): HostKey {
        val scanArgv = listOf(
            "/usr/bin/ssh-keyscan",
            "-T", "15",
            "-p", config.sftpPort.toString(),
            "--",
            config.sftpHost,
        )
        val (rc, output) = execAlpine(scanArgv, env = emptyMap(), binds = emptyList(), timeoutSeconds = 25)
        val scanned = RemoteBackupCore.parseKeyscanLines(output)
        if (scanned.isEmpty()) {
            throw IOException(if (rc != 0) "Could not reach SFTP server ${config.sftpHost}:${config.sftpPort}" else "SFTP server returned no SSH host keys")
        }
        val expected = config.sftpHostKeyFingerprint.trim()
        return if (expected.isEmpty()) {
            // Trust-on-first-use: pick ed25519 if present, otherwise first valid key, and return its fingerprint to pin.
            val chosen = scanned.firstOrNull { "ssh-ed25519" in it.first } ?: scanned.first()
            HostKey(knownHostsText = chosen.first + "\n", fingerprint = chosen.second, tofu = true)
        } else {
            val matched = scanned.filter { it.second == expected }
            if (matched.isEmpty()) {
                val seen = scanned.map { it.second }.distinct().joinToString(", ")
                throw IOException("SSH host key mismatch! Expected $expected, server presented $seen")
            }
            HostKey(knownHostsText = matched.joinToString("\n") { it.first } + "\n", fingerprint = expected, tofu = false)
        }
    }

    private fun runSftp(batch: String, knownHostsText: String, stageDir: File?, timeoutSeconds: Long): Pair<Int, String> {
        val authDir = File(paths.tmp, "bk-sftp-${UUID.randomUUID()}")
        if (!authDir.mkdirs()) throw IOException("Could not create temporary SFTP directory")
        setMode(authDir, 0b111_000_000)
        try {
            val knownHostsFile = File(authDir, "known_hosts").apply { writeText(knownHostsText) }
            setMode(knownHostsFile, 0b110_000_000)
            val batchFile = File(authDir, "batch").apply { writeText(batch) }
            setMode(batchFile, 0b110_000_000)

            val binds = mutableListOf(authDir.path to AUTH_MOUNT)
            if (stageDir != null) binds += stageDir.path to STAGE_MOUNT

            val argv = mutableListOf(
                "/usr/bin/sftp",
                "-P", config.sftpPort.toString(),
                "-b", "$AUTH_MOUNT/batch",
                "-o", "StrictHostKeyChecking=yes",
                "-o", "UserKnownHostsFile=$AUTH_MOUNT/known_hosts",
                "-o", "GlobalKnownHostsFile=/dev/null",
                "-o", "CheckHostIP=no",
                "-o", "ConnectTimeout=15",
                "-o", "ServerAliveInterval=15",
                "-o", "ServerAliveCountMax=3",
                "-o", "NumberOfPasswordPrompts=1",
                "-o", "LogLevel=ERROR",
            )
            val env = mutableMapOf<String, String>()

            when (config.sftpAuthMode) {
                RemoteBackupCore.SftpAuthMode.PASSWORD -> {
                    val pw = password ?: throw IOException("Enter an SFTP password first")
                    if (pw.isEmpty()) throw IOException("Enter an SFTP password first")
                    val pwFile = File(authDir, "pw").apply { writeText(pw) }
                    setMode(pwFile, 0b110_000_000)
                    val askpass = File(authDir, "askpass").apply {
                        writeText("#!/bin/sh\nexec cat \"\$HOMEDROID_ASKPASS_FILE\"\n")
                    }
                    setMode(askpass, 0b111_000_000)
                    argv += listOf("-o", "PreferredAuthentications=password,keyboard-interactive", "-o", "PubkeyAuthentication=no")
                    env["SSH_ASKPASS"] = "$AUTH_MOUNT/askpass"
                    env["SSH_ASKPASS_REQUIRE"] = "force"
                    env["DISPLAY"] = "homedroid:0"
                    env["HOMEDROID_ASKPASS_FILE"] = "$AUTH_MOUNT/pw"
                }
                RemoteBackupCore.SftpAuthMode.KEY -> {
                    val key = privateKey ?: throw IOException("Paste an SFTP private key first")
                    if (key.isBlank()) throw IOException("Paste an SFTP private key first")
                    val normalizedKey = if (key.endsWith("\n")) key else "$key\n"
                    val keyFile = File(authDir, "id_key").apply { writeText(normalizedKey) }
                    setMode(keyFile, 0b110_000_000)
                    argv += listOf(
                        "-i", "$AUTH_MOUNT/id_key",
                        "-o", "IdentitiesOnly=yes",
                        "-o", "BatchMode=yes",
                        "-o", "PreferredAuthentications=publickey",
                    )
                }
            }
            argv += listOf("--", "${config.sftpUser}@${config.sftpHost}")
            return execAlpine(argv, env, binds, timeoutSeconds)
        } finally {
            authDir.listFiles()?.forEach { runCatching { it.delete() } }
            runCatching { authDir.delete() }
        }
    }

    private fun execAlpine(argv: List<String>, env: Map<String, String>, binds: List<Pair<String, String>>, timeoutSeconds: Long): Pair<Int, String> {
        val cmd = alpine.command(argv = argv, env = env, binds = binds)
        val pb = ProcessBuilder(cmd)
            .directory(paths.home)
            .redirectErrorStream(true)
        pb.environment().putAll(alpine.processEnv())
        val proc = pb.start()
        proc.outputStream.close()
        val buf = StringBuilder()
        val reader = Thread({
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (buf.length < 256 * 1024) buf.append(line).append('\n')
                    }
                }
            } catch (_: IOException) {}
        }, "hd-sftp-reader")
        reader.start()
        val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            reader.join(2000)
            throw IOException("SFTP command timed out after ${timeoutSeconds}s")
        }
        reader.join(5000)
        return proc.exitValue() to buf.toString()
    }

    private fun mkdirBatch(remoteDir: String): String {
        val leading = remoteDir.startsWith("/")
        val parts = remoteDir.split('/').filter { it.isNotEmpty() }
        val sb = StringBuilder()
        val current = StringBuilder()
        for (part in parts) {
            if (current.isEmpty() && leading) current.append('/')
            else if (current.isNotEmpty()) current.append('/')
            current.append(part)
            sb.append("-mkdir ").append(RemoteBackupCore.sftpQuote(current.toString())).append('\n')
        }
        return sb.toString()
    }

    private fun summarizeError(output: String, exitCode: Int): String {
        val lastLine = output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("sftp>") }
            .lastOrNull()
        return if (!lastLine.isNullOrBlank()) "SFTP failed: $lastLine" else "SFTP failed (exit $exitCode)"
    }

    private fun setMode(file: File, mode: Int) {
        try {
            Os.chmod(file.path, mode)
        } catch (_: Exception) {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            if ((mode and 0b100_000_000) != 0) file.setReadable(true, true)
            if ((mode and 0b010_000_000) != 0) file.setWritable(true, true)
            if ((mode and 0b001_000_000) != 0) file.setExecutable(true, true)
        }
    }

    companion object {
        private const val AUTH_MOUNT = "/mnt/bk-auth"
        private const val STAGE_MOUNT = "/mnt/bk-stage"
    }
}
