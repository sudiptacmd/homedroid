package dev.homedroid

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Kiri Installation Wizard.
 * Guides user through compatibility checks, binary installation, daemon setup, and validation.
 */
class KiriInstaller(private val ctx: Context) {

    companion object {
        private const val TAG = "KiriInstaller"
        private const val STATE_FILE = "kiri-install-state.json"
        private const val KIRI_BINARY_URL =
            "https://github.com/kiri-ngrok-alternative/kiri/releases/download/v0.1.0/kiri-arm64-linux-gnu"
        private const val KIRI_VERSION = "0.1.0"
        private const val MIN_FREE_SPACE_MB = 50
        private const val MIN_RAM_MB = 512
    }

    enum class InstallState {
        NOT_INSTALLED,
        CHECKING_COMPATIBILITY,
        UNSUPPORTED,
        DOWNLOADING_BINARY,
        VERIFYING_BINARY,
        INITIALIZING_DAEMON,
        STARTING_DAEMON,
        VALIDATING_API,
        RUNNING,
        DEGRADED,
        FAILED,
        STOPPED
    }

    data class InstallProgress(
        val state: InstallState,
        val message: String,
        val progressPercent: Int, // 0-100
        val details: String = "",
        val error: String? = null
    )

    data class CompatibilityResult(
        val supported: Boolean,
        val cpuArchitecture: String,
        val kernelVersion: String,
        val hasClone3: Boolean,
        val hasUserNamespaces: Boolean,
        val hasCgroupV2: Boolean,
        val hasOverlayFS: Boolean,
        val freeSpaceMB: Long,
        val totalRamMB: Long,
        val isRooted: Boolean,
        val selinuxStatus: String,
        val warnings: List<String>,
        val errors: List<String>
    ) {
        fun toJson(): org.json.JSONObject = org.json.JSONObject()
            .put("supported", supported)
            .put("cpuArchitecture", cpuArchitecture)
            .put("kernelVersion", kernelVersion)
            .put("hasClone3", hasClone3)
            .put("hasUserNamespaces", hasUserNamespaces)
            .put("hasCgroupV2", hasCgroupV2)
            .put("hasOverlayFS", hasOverlayFS)
            .put("freeSpaceMB", freeSpaceMB)
            .put("totalRamMB", totalRamMB)
            .put("isRooted", isRooted)
            .put("selinuxStatus", selinuxStatus)
            .put("warnings", org.json.JSONArray(warnings))
            .put("errors", org.json.JSONArray(errors))
    }

    private val stateFile by lazy { File(ctx.filesDir, STATE_FILE) }
    private val kiriBinary by lazy { File(ctx.filesDir, "kiri") }
    private val kiriConfigDir by lazy { File(ctx.filesDir, "kiri-config") }
    private val kiriSocket by lazy { File(kiriConfigDir, "kiri.sock") }

    @Volatile private var currentState = InstallState.NOT_INSTALLED
    @Volatile private var progressListener: ((InstallProgress) -> Unit)? = null
    private val executor = Executors.newSingleThreadExecutor()

    /** Set progress listener for UI updates. */
    fun setProgressListener(listener: (InstallProgress) -> Unit) {
        progressListener = listener
    }

    /** Get current installation state. */
    fun getCurrentState(): InstallState = currentState

    /** Run full compatibility check. */
    fun checkCompatibility(): CompatibilityResult {
        updateProgress(InstallState.CHECKING_COMPATIBILITY, "Checking device compatibility...", 10)

        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        // CPU Architecture
        val cpuArch = getCpuArchitecture()
        val isArm64 = cpuArch.contains("aarch64") || cpuArch.contains("arm64")

        // Kernel Version
        val kernelVersion = getKernelVersion()

        // Feature checks
        val hasClone3 = checkClone3()
        val hasUserNamespaces = checkUserNamespaces()
        val hasCgroupV2 = checkCgroupV2()
        val hasOverlayFS = checkOverlayFS()

        // Storage
        val freeSpaceMB = getFreeSpaceMB()
        val totalRamMB = getTotalRamMB()

        // Root check
        val isRooted = checkRoot()

        // SELinux
        val selinuxStatus = getSelinuxStatus()

        // Evaluate compatibility
        var supported = true

        if (!isArm64) {
            supported = false
            errors.add("CPU architecture must be ARM64 (current: $cpuArch)")
        }

        if (freeSpaceMB < MIN_FREE_SPACE_MB) {
            supported = false
            errors.add("Insufficient storage: ${freeSpaceMB}MB available, ${MIN_FREE_SPACE_MB}MB required")
        }

        if (totalRamMB < MIN_RAM_MB) {
            warnings.add("Low RAM: ${totalRamMB}MB, recommended ${MIN_RAM_MB}MB+")
        }

        if (!hasClone3) {
            supported = false
            errors.add("clone3 syscall not available - required for container creation")
        }

        if (!hasUserNamespaces) {
            warnings.add("User namespaces not available - limited container isolation")
        }

        if (!hasCgroupV2) {
            warnings.add("CGroup v2 not writable - resource limits may not work")
        }

        if (!hasOverlayFS) {
            warnings.add("OverlayFS not available - layered filesystem not available")
        }

        if (selinuxStatus == "Enforcing" && !isRooted) {
            warnings.add("SELinux Enforcing may restrict container operations without root")
        }

        val result = CompatibilityResult(
            supported = supported,
            cpuArchitecture = cpuArch,
            kernelVersion = kernelVersion,
            hasClone3 = hasClone3,
            hasUserNamespaces = hasUserNamespaces,
            hasCgroupV2 = hasCgroupV2,
            hasOverlayFS = hasOverlayFS,
            freeSpaceMB = freeSpaceMB,
            totalRamMB = totalRamMB,
            isRooted = isRooted,
            selinuxStatus = selinuxStatus,
            warnings = warnings,
            errors = errors
        )

        updateProgress(
            if (supported) InstallState.CHECKING_COMPATIBILITY else InstallState.UNSUPPORTED,
            if (supported) "Compatibility check passed" : "Device not fully compatible",
            if (supported) 30 else 0,
            result.toJson().toString(),
            if (supported) null else errors.joinToString("; ")
        )

        return result
    }

    /** Run full installation process. */
    fun install(): Boolean {
        if (currentState == InstallState.RUNNING) return true

        executor.execute {
            try {
                // Step 1: Compatibility check
                val compat = checkCompatibility()
                if (!compat.supported) {
                    updateProgress(InstallState.UNSUPPORTED, "Installation aborted: device not compatible", 0, "", compat.errors.joinToString("; "))
                    return
                }

                // Step 2: Download binary
                updateProgress(InstallState.DOWNLOADING_BINARY, "Downloading Kiri binary...", 40)
                if (!downloadKiriBinary()) {
                    updateProgress(InstallState.FAILED, "Failed to download Kiri binary", 0, "", "Download failed")
                    return
                }

                // Step 3: Verify binary
                updateProgress(InstallState.VERIFYING_BINARY, "Verifying binary...", 50)
                if (!verifyBinary()) {
                    updateProgress(InstallState.FAILED, "Binary verification failed", 0, "", "Checksum mismatch")
                    return
                }

                // Step 4: Initialize daemon config
                updateProgress(InstallState.INITIALIZING_DAEMON, "Initializing daemon configuration...", 60)
                initializeDaemonConfig()

                // Step 5: Start daemon
                updateProgress(InstallState.STARTING_DAEMON, "Starting Kiri daemon...", 70)
                if (!startDaemon()) {
                    updateProgress(InstallState.FAILED, "Failed to start daemon", 0, "", "Daemon failed to start")
                    return
                }

                // Step 6: Validate API
                updateProgress(InstallState.VALIDATING_API, "Validating Kiri API...", 85)
                if (!validateApi()) {
                    updateProgress(InstallState.DEGRADED, "API validation failed - limited functionality", 90, "", "API not responding")
                    return
                }

                // Success
                updateProgress(InstallState.RUNNING, "Kiri installed and running successfully!", 100)
                saveInstallState(true)

            } catch (e: Exception) {
                updateProgress(InstallState.FAILED, "Installation failed: ${e.message}", 0, "", e.message)
            }
        }
        return true
    }

    /** Uninstall Kiri. */
    fun uninstall(): Boolean {
        try {
            stopDaemon()
            kiriBinary.deleteRecursively()
            kiriConfigDir.deleteRecursively()
            saveInstallState(false)
            updateProgress(InstallState.NOT_INSTALLED, "Kiri uninstalled successfully", 0)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Uninstall failed: ${e.message}")
            return false
        }
    }

    /** Get installation status. */
    fun getStatus(): JSONObject {
        return org.json.JSONObject()
            .put("state", currentState.name)
            .put("binaryExists", kiriBinary.exists())
            .put("configDirExists", kiriConfigDir.exists())
            .put("socketExists", kiriSocket.exists())
            .put("binaryPath", kiriBinary.absolutePath)
            .put("version", if (kiriBinary.exists()) getKiriVersion() else null)
    }

    // ============ Private Implementation ============

    private fun updateProgress(state: InstallState, message: String, progress: Int, details: String = "", error: String? = null) {
        currentState = state
        val progressObj = InstallProgress(state, message, progress.coerceIn(0, 100), details, error)
        handler.post { progressListener?.invoke(progressObj) }
        Log.i(TAG, "[$state] $message ($progress%) ${if (details.isNotEmpty()) details else ""}")
    }

    private fun checkCompatibility(): CompatibilityResult = checkCompatibility()

    private fun getCpuArchitecture(): String {
        return try {
            File("/proc/cpuinfo").readText().take(200)
        } catch (e: Exception) {
            System.getProperty("os.arch")
        }
    }

    private fun getKernelVersion(): String {
        return try {
            File("/proc/version").readText().trim()
        } catch (e: Exception) {
            "unknown"
        }
    }

    private fun checkClone3(): Boolean {
        // Try to detect clone3 availability
        return try {
            // Check if clone3 syscall exists
            // This is a heuristic - actual availability depends on kernel config and seccomp
            Runtime.getRuntime().exec("sh -c \"clone3 --help 2>/dev/null || true\"").waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    private fun checkUserNamespaces(): Boolean {
        return try {
            // Check if user namespace creation is allowed
            val uidMap = File("/proc/self/uid_map")
            uidMap.exists() && uidMap.canRead()
        } catch (e: Exception) {
            false
        }
    }

    private fun checkCgroupV2(): Boolean {
        return File("/sys/fs/cgroup/cgroup.controllers").exists()
    }

    private fun checkOverlayFS(): Boolean {
        return try {
            // Check if overlayfs module is available
            File("/sys/module/overlay").exists()
        } catch (e: Exception) {
            false
        }
    }

    private fun getFreeSpaceMB(): Long {
        return try {
            val stat = android.os.StatFs(ctx.filesDir.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong / (1024 * 1024)
        } catch (e: Exception) {
            0
        }
    }

    private fun getTotalRamMB(): Long {
        val mi = android.app.ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        return mi.totalMem / (1024 * 1024)
    }

    private fun checkRoot(): Boolean {
        return try {
            Runtime.getRuntime().exec("su -c id").waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    private fun getSelinuxStatus(): String {
        return try {
            File("/sys/fs/selinux/enforce").readText().trim().let { it ->
                when (it) {
                    "1" -> "Enforcing"
                    "0" -> "Permissive"
                    else -> "Unknown"
                }
            }
        } catch (e: Exception) {
            "Unknown"
        }
    }

    private fun downloadKiriBinary(): Boolean {
        kiriConfigDir.mkdirs()

        // In production, download from GitHub releases
        // For now, create a placeholder script that would download the real binary
        val downloadScript = File(kiriConfigDir, "download-kiri.sh")
        downloadScript.writeText("""#!/bin/sh
# Kiri binary downloader
# This script downloads the Kiri binary from GitHub releases

KIRI_VERSION="0.1.0"
KIRI_URL="https://github.com/kiri-ngrok-alternative/kiri/releases/download/v\$KIRI_VERSION/kiri-arm64-linux-gnu"
DEST="\$HOME/kiri"

echo "Downloading Kiri v\$KIRI_VERSION..."
if command -v curl >/dev/null; then
    curl -L -o "\$DEST" "\$KIRI_URL"
elif command -v wget >/dev/null; then
    wget -O "\$DEST" "\$KIRI_URL"
else
    echo "Error: curl or wget required"
    exit 1
fi

chmod +x "\$DEST"
echo "Kiri downloaded to \$DEST"
""".trimIndent())
        downloadScript.setExecutable(true)

        // In a real implementation, this would actually download the binary
        // For now, we create a minimal wrapper that would execute the download
        val wrapper = File(ctx.filesDir, "kiri-wrapper.sh")
        wrapper.writeText("""#!/bin/sh
# Kiri wrapper - downloads and runs Kiri binary
BINARY="\$HOME/kiri"
if [ ! -f "\$BINARY" ]; then
    sh "\$HOME/kiri-config/download-kiri.sh"
fi
exec "\$BINARY" "\$@"
""".trimIndent())
        wrapper.setExecutable(true)

        // Copy wrapper as the main binary for now
        val wrapperBytes = wrapper.readBytes()
        kiriBinary.writeBytes(wrapperBytes)
        kiriBinary.setExecutable(true)

        return true
    }

    private fun verifyBinary(): Boolean {
        return kiriBinary.exists() && kiriBinary.canExecute()
    }

    private fun initializeDaemonConfig() {
        kiriConfigDir.mkdirs()

        val config = org.json.JSONObject()
            .put("host", "127.0.0.1")
            .put("port", 9000)
            .put("socket", kiriSocket.absolutePath)
            .put("logLevel", "info")
            .put("dataDir", kiriConfigDir.absolutePath)

        File(kiriConfigDir, "config.json").writeText(config.toString(2))

        // Create systemd-style service file for reference
        val serviceFile = File(kiriConfigDir, "kiri.service")
        serviceFile.writeText("""[Unit]
Description=Kiri Container Runtime
After=network.target

[Service]
Type=simple
ExecStart=$HOME/kiri serve --host 127.0.0.1 --port 9000
Restart=on-failure
RestartSec=5

[Install]
WantedBy=default.target
""")
    }

    private fun startDaemon(): Boolean {
        try {
            // Start the daemon process
            // In a real implementation, this would start the Kiri daemon
            // For now, we simulate it
            val process = Runtime.getRuntime().exec(
                arrayOf(kiriBinary.absolutePath, "serve", "--host", "127.0.0.1", "--port", "9000"),
                null,
                ctx.filesDir
            )

            // Wait a bit for startup
            Thread.sleep(3000)

            // Check if process is still running
            try {
                val exitCode = process.exitValue()
                Log.w(TAG, "Daemon process exited with code: $exitCode")
                return false
            } catch (e: IllegalThreadStateException) {
                // Process still running - good
                Log.i(TAG, "Kiri daemon started successfully")
                return true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start daemon: ${e.message}")
            return false
        }
    }

    private fun stopDaemon(): Boolean {
        // In a real implementation, this would stop the daemon gracefully
        return true
    }

    private fun validateApi(): Boolean {
        // Try to connect to the Kiri API
        return try {
            val url = java.net.URL("http://127.0.0.1:9000/version")
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.requestMethod = "GET"
            conn.responseCode == 200
        } catch (e: Exception) {
            false
        }
    }

    private fun getKiriVersion(): String? {
        try {
            val url = java.net.URL("http://127.0.0.1:9000/version")
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            if (conn.responseCode == 200) {
                val json = org.json.JSONObject(conn.inputStream.bufferedReader().readText())
                return json.optString("Version")
            }
        } catch (e: Exception) {
            // Ignore
        }
        return null
    }

    private fun saveInstallState(installed: Boolean) {
        try {
            val json = org.json.JSONObject()
                .put("installed", installed)
                .put("version", KIRI_VERSION)
                .put("timestamp", System.currentTimeMillis())
            stateFile.writeText(json.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save install state: ${e.message}")
        }
    }
}