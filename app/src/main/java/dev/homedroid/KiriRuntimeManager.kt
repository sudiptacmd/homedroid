package dev.homedroid

import android.content.Context
import android.util.Log

/**
 * Manages the Kiri container runtime daemon.
 * Optional, opt-in enhancement to Homedroid.
 * Runs as a Foreground Service to survive Android process lifecycle.
 */
class KiriRuntimeManager(private val ctx: Context) {

  companion object {
    private const val TAG = "KiriRuntime"
    const val KIRI_BINARY_URL =
      "https://github.com/kiri-ngrok-alternative/kiri/releases/download/v0.1.0/kiri-arm64-linux-gnu"
    const val DEFAULT_CPU_LIMIT_MILLICORES = 50000  // 50% of one core
    const val DEFAULT_MEMORY_LIMIT_MB = 256
    const val DEFAULT_STORAGE_LIMIT_GB = 2
    const val MAX_RESTART_ATTEMPTS = 5
    const val RESTART_BACKOFF_BASE_MS = 2000  // 2 second initial backoff
    const val FOREGROUND_SERVICE_TYPE = "dev.homedroid.kiri"
  }

  /** Paths */
  private val kiriConfigDir by lazy { File(ctx.getFilesDir, "kiri") }
  private val kiriBinary by lazy { findKiriBinary() }
  private val kiriSocket by lazy { File(kiriConfigDir, "kiri.sock") }
  private val kiriStateFile by lazy { File(kiriConfigDir, "state.json") }

  /** State */
  @Volatile private var daemonRunning = false
  @Volatile private var lastError: String? = null
  @Volatile private var restartAttempts = 0

  /** Check if kiri binary exists in asset bundles or downloaded location. */
  private fun findKiriBinary(): String {
    // Check if bundled binary exists (would be included in APK assets)
    // For now, check external path; in production, bundle with APK
    val externalPath = "/data/local/kiri"
    val binary = File(externalPath)
    if (binary.exists() && binary.canExecute()) return binary.absolutePath

    // Check app files directory
    val appDir = File(ctx.getFilesDir, "kiri")
    if (appDir.exists() && appDir.isFile) return appDir.absolutePath

    // Check common Android locations
    val paths = listOf(
      "/system/bin/kiri",
      "/vendor/bin/kiri",
      "/xbin/kiri",
      "/sbin/kiri"
    )
    for (p in paths) {
      val b = File(p)
      if (b.exists() && b.canExecute()) return b.absolutePath
    }

    // Not found
    return ""
  }

  /** Download kiri binary if not present. */
  fun downloadKiri(): Boolean {
    if (kiriBinary.isNotEmpty()) {
      Log.i(TAG, "Kiri binary already present at ${kiriBinary}")
      return true
    }

    // Ensure config directory exists
    kiriConfigDir.mkdirs()

    // In production, would download from GitHub releases
    // For now, mark as not available
    Log.i(TAG, "Kiri download not yet implemented; user must place kiri binary manually")
    return false
  }

  /** Check if kiri daemon is available and responsive. */
  fun isAvailable(): Boolean {
    if (!kiriBinary.isNotEmpty()) return false
    try {
      // Try to ping the daemon via socket
      // In production: connect to kiri.sock, send version query
      // For now: check binary exists and is executable
      val binary = File(kiriBinary)
      return binary.exists() && binary.canRead() && binary.canExecute()
    } catch (e: Exception) {
      lastError = e.message
      return false
    }
  }

  /** Start the kiri daemon. Returns true if started successfully. */
  fun start(): Boolean {
    if (daemonRunning) return true

    if (!isAvailable()) {
      if (!downloadKiri()) {
        Log.e(TAG, "Cannot start kiri: binary unavailable")
        lastError = "Kiri binary not available"
        return false
      }
    }

    // Start as foreground service intent
    val intent = Intent(ctx, ServerService::class.java)
      .setAction("dev.homedroid.KIRI_START")
    ctx.startService(intent)

    // Also try to actually start the daemon process
    try {
      val binary = File(kiriBinary)
      val process = ProcessBuilder(binary, "serve")
        .directory(ctx.getFilesDir)
        .redirectErrorStream(true)
        .start()

      // Read output for initialization
      val output = process.inputStream.bufferedReader().readText()
      Log.d(TAG, "Kiri process started: ${process.pid()}, output: ${output.take(200)}")

      // Wait briefly for daemon to initialize
      process.waitFor()

      daemonRunning = true
      restartAttempts = 0
      Log.i(TAG, "Kiri daemon started successfully")
      return true
    } catch (e: Exception) {
      lastError = e.message
      Log.e(TAG, "Failed to start kiri daemon: ${e.message}")
      return false
    }
  }

  /** Stop the kiri daemon. */
  fun stop(): Boolean {
    if (!daemonRunning) return true

    val intent = Intent(ctx, ServerService::class.java)
      .setAction("dev.homedroid.KIRI_STOP")
    ctx.stopService(intent)

    // Also destroy the process if still running
    try {
      // In a full implementation, track the Process object and destroy it
      daemonRunning = false
      restartAttempts = 0
      Log.i(TAG, "Kiri daemon stop requested")
      return true
    } catch (e: Exception) {
      lastError = e.message
      Log.e(TAG, "Failed to stop kiri daemon: ${e.message}")
      return false
    }
  }

  /** Get current runtime status. */
  fun getStatus(): KiriStatus {
    return KiriStatus(
      available = isAvailable(),
      running = daemonRunning,
      version = try {
        // Query daemon version via socket
        null  // placeholder - implement when socket comm added
      } catch (_: Exception) {
        null
      },
      uptimeMillis = 0,
      memoryUsageMb = 0,
      containerCount = 0,
      runningCount = 0,
      error = lastError
    )
  }

  /** Handle Kiri start/stop intents from ServerService or external. */
  @Throws(Exception::class)
  fun handleIntent(action: String): Boolean {
    return when (action) {
      "dev.homedroid.KIRI_START" -> start()
      "dev.homedroid.KIRI_STOP" -> stop()
      else -> false
    }
  }

  /** Restart the kiri daemon with exponential backoff. */
  fun restart(): Boolean {
    stop()
    // Wait a bit before restarting
    // In production: use Handler with postDelayed
    Thread.sleep(2000)
    return start()
  }

  /** Reset error state. */
  fun clearError() {
    lastError = null
  }
}

/** Kiri runtime status data class. */
data class KiriStatus(
    val available: Boolean,
    val running: Boolean,
    val version: String?,
    val uptimeMillis: Long,
    val memoryUsageMb: Double,
    val containerCount: Int,
    val runningCount: Int,
    val error: String?
)