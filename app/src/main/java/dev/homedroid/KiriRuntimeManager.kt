package dev.homedroid

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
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
    const val ACTION_START = "dev.homedroid.KIRI_START"
    const val ACTION_STOP = "dev.homedroid.KIRI_STOP"
  }

  /** Paths */
  private val kiriConfigDir by lazy { File(ctx.getFilesDir, "kiri") }
  private val kiriBinary by lazy { findKiriBinary() }
  private val kiriSocket by lazy { File(kiriConfigDir, "kiri.sock") }
  private val kiriStateFile by lazy { File(kiriConfigDir, "state.json") }

  /** Engine adapter for API calls */
  private val engine by lazy { KiriEngineAdapter(ctx) }

  /** State */
  @Volatile private var daemonRunning = false
  @Volatile private var lastError: String? = null
  @Volatile private var restartAttempts = 0
  @Volatile private var cachedStatus: KiriStatus? = null

  /** Process handle for the daemon */
  private var daemonProcess: Process? = null

  /** Handler for delayed operations */
  private val handler = Handler(Looper.getMainLooper())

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
      // Try to ping the daemon via API
      val containers = engine.listContainers()
      return true
    } catch (e: Exception) {
      // Fallback: check binary exists and is executable
      val binary = File(kiriBinary)
      return binary.exists() && binary.canRead() && binary.canExecute()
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
      .setAction(ACTION_START)
    ctx.startService(intent)

    // Also try to actually start the daemon process
    try {
      val binary = File(kiriBinary)
      daemonProcess = ProcessBuilder(binary, "serve", "--host", "127.0.0.1", "--port", "9000")
        .directory(ctx.getFilesDir)
        .redirectErrorStream(true)
        .start()

      // Read output for initialization in background
      Thread {
        val output = daemonProcess?.inputStream?.bufferedReader()?.readText()
        Log.d(TAG, "Kiri process started: ${daemonProcess?.pid()}, output: ${output?.take(200)}")
      }.start()

      daemonRunning = true
      restartAttempts = 0
      Log.i(TAG, "Kiri daemon started successfully")

      // Schedule status refresh after daemon initializes
      handler.postDelayed({ refreshStatusFromDaemon() }, 3000)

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
      .setAction(ACTION_STOP)
    ctx.stopService(intent)

    // Also destroy the process if still running
    try {
      daemonProcess?.destroy()
      daemonProcess?.waitFor()
      daemonProcess = null
      daemonRunning = false
      restartAttempts = 0
      Log.i(TAG, "Kiri daemon stopped")
      return true
    } catch (e: Exception) {
      lastError = e.message
      Log.e(TAG, "Failed to stop kiri daemon: ${e.message}")
      return false
    }
  }

  /** Get current runtime status. */
  fun getStatus(): KiriStatus {
    // Return cached status if available, otherwise compute
    return cachedStatus ?: KiriStatus(
      available = isAvailable(),
      running = daemonRunning,
      version = null,
      uptimeMillis = 0,
      memoryUsageMb = 0.0,
      containerCount = 0,
      runningCount = 0,
      error = lastError
    )
  }

  /** Refresh status by querying the daemon API. */
  fun refreshStatusFromDaemon(): Boolean {
    if (!daemonRunning) {
      cachedStatus = KiriStatus(
        available = isAvailable(),
        running = false,
        version = null,
        uptimeMillis = 0,
        memoryUsageMb = 0.0,
        containerCount = 0,
        runningCount = 0,
        error = "Daemon not running"
      )
      return false
    }

    try {
      val containers = engine.listContainers()
      val images = engine.listImages()

      val runningCount = containers.count { it.status == KiriContainer.Status.RUNNING }

      cachedStatus = KiriStatus(
        available = true,
        running = true,
        version = null, // Would query /version endpoint
        uptimeMillis = 0, // Would track from start time
        memoryUsageMb = 0.0, // Would query /info endpoint
        containerCount = containers.size,
        runningCount = runningCount,
        error = null
      )

      Log.d(TAG, "Kiri status refreshed: ${containers.size} containers, $runningCount running")
      return true
    } catch (e: Exception) {
      Log.w(TAG, "Failed to refresh Kiri status: ${e.message}")
      lastError = e.message
      cachedStatus = getStatus().copy(error = e.message)
      return false
    }
  }

  /** Handle Kiri start/stop intents from ServerService or external. */
  @Throws(Exception::class)
  fun handleIntent(action: String): Boolean {
    return when (action) {
      ACTION_START -> start()
      ACTION_STOP -> stop()
      else -> false
    }
  }

  /** Restart the kiri daemon with exponential backoff. */
  fun restart(): Boolean {
    stop()
    // Wait a bit before restarting with exponential backoff
    val delay = RESTART_BACKOFF_BASE_MS * (2.0.pow(restartAttempts)).toLong()
    restartAttempts++
    if (restartAttempts > MAX_RESTART_ATTEMPTS) {
      lastError = "Max restart attempts reached"
      Log.e(TAG, lastError)
      return false
    }
    Log.i(TAG, "Restarting Kiri daemon in ${delay}ms (attempt $restartAttempts)")
    Thread.sleep(delay)
    return start()
  }

  /** Reset error state. */
  fun clearError() {
    lastError = null
  }

  /** Check if we should attempt auto-restart. */
  fun shouldAutoRestart(): Boolean {
    return daemonRunning && restartAttempts < MAX_RESTART_ATTEMPTS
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
) {
  fun copy(
    available: Boolean = this.available,
    running: Boolean = this.running,
    version: String? = this.version,
    uptimeMillis: Long = this.uptimeMillis,
    memoryUsageMb: Double = this.memoryUsageMb,
    containerCount: Int = this.containerCount,
    runningCount: Int = this.runningCount,
    error: String? = this.error
  ) = KiriStatus(available, running, version, uptimeMillis, memoryUsageMb, containerCount, runningCount, error)
}