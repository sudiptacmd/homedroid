# 06_IMPLEMENTATION_PLAN.md

## Kiri Integration — Implementation Roadmap

### Overview

This document outlines the step-by-step implementation plan for adding Kiri container runtime integration to Homedroid. Each step is designed to be small, testable, and reversible.

### Step 1: Repository Preparation

**Actions**:
1. Create feature branch: `feature/homedroid-kiri-runtime`
2. Verify git status: no uncommitted changes, clean working tree
3. Update `AGENTS.md` if needed (new files, conventions)
4. Ensure all existing tests pass before starting

**Verification**:
- `git status` shows clean working tree
- `./gradlew testDebugUnitTest` passes
- `node --test tests/*.test.cjs` passes
- No existing Kiri-related files exist

**Deliverable**: Branch created, baseline established

---

### Step 2: Add Kiri Runtime Manager (KiriRuntimeManager.kt)

**File**: `app/src/main/java/dev/homedroid/KiriRuntimeManager.kt` (new)

**Implementation**:

```kotlin
package dev.homedroid

import android.content.Context
import android.util.Log

/**
 * Manages the Kiri container runtime daemon.
 * Optional, opt-in enhancement to Homedroid.
 */
class KiriRuntimeManager(private val ctx: Context) {

  // Paths
  private val kiriBinary by lazy { findKiriBinary() }
  private val kiriConfigDir by lazy { File(ctx.getFilesDir, "kiri") }
  private val kiriSocket by lazy { File(kiriConfigDir, "kiri.sock") }

  // State
  @Volatile private var daemonRunning = false
  @Volatile private var lastError: String? = null

  companion object {
    private const val TAG = "KiriRuntime"
    const val DEFAULT_CPU_LIMIT_MILLICORES = 50000  // 50% of one core
    const val DEFAULT_MEMORY_LIMIT_MB = 256
    const val DEFAULT_STORAGE_LIMIT_GB = 2
    const val MAX_RESTART_ATTEMPTS = 5
    const val RESTART_BACKOFF_MS = 2000  // 2 second initial backoff
  }

  /** Find the kiri binary in standard locations. */
  private fun findKiriBinary(): String {
    // Check $PATH first
    val pathEnv = System.getenv("PATH")
    val paths = pathEnv?.split(File.pathSeparator)?.toList() ?: emptyList()
    for (p in paths) {
      val candidate = File(p, "kiri")
      if (candidate.exists() && candidate.isFile) return candidate.absolutePath
    }
    // Check app's own files directory
    val appDir = File(ctx.getFilesDir, "kiri")
    if (appDir.exists() && appDir.isFile) return appDir.absolutePath
    // Not found
    return ""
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
      // Attempt to download/initialize
      if (!initialize()) return false
    }
    // Start as foreground service intent
    val intent = Intent(ctx, ServerService::class.java)
      .setAction("dev.homedroid.KIRI_START")
    ctx.startService(intent)
    daemonRunning = true
    return true
  }

  /** Stop the kiri daemon. */
  fun stop(): Boolean {
    if (!daemonRunning) return true
    val intent = Intent(ctx, ServerService::class.java)
      .setAction("dev.homedroid.KIRI_STOP")
    ctx.stopService(intent)
    daemonRunning = false
    return true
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

  /** Initialize kiri (download if needed). */
  private fun initialize(): Boolean {
    // TODO: Download kiri binary for Android ARM64
    // TODO: Set up configuration directory
    // TODO: Create default config
    Log.i(TAG, "Kiri initialization not yet implemented")
    return false
  }

  /** Handle Kiri start/stop intents from ServerService. */
  @Throws(Exception::class)
  fun handleIntent(action: String): Boolean {
    return when (action) {
      "dev.homedroid.KIRI_START" -> start()
      "dev.homedroid.KIRI_STOP" -> stop()
      else -> false
    }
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
```

**Integration points**:
- Register intent filters in `ServerService.onCreate()` or `AndroidManifest.xml`
- Call from dashboard module setup
- Monitor status via `getStatus()`

**Testing**:
- Unit test: `isAvailable()` returns false when no binary
- Unit test: `start()` returns false when binary missing
- Unit test: `getStatus()` returns correct default state

---

### Step 3: Add Kiri Engine Adapter (KiriEngineAdapter.kt)

**File**: `app/src/main/java/dev/homedroid/KiriEngineAdapter.kt` (new)

**Implementation skeleton**:

```kotlin
package dev.homedroid

import org.json.JSONObject
import java.net.URL
import java.io.OutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Adapter for the Kiri engine's Docker-compatible API.
 * All calls go through authenticated Unix socket or HTTP.
 */
class KiriEngineAdapter(private val ctx: Context) {

  private val runtime = KiriRuntimeManager(ctx)
  private val authSecurity = AuthSecurity(ctx)

  /** Base URL for Kiri daemon (Unix socket or HTTP). */
  private val baseUrl by lazy {
    // Prefer Unix socket; fall back to HTTP on 127.0.0.1
    "http://127.0.0.1:9000"  // placeholder - configure from KiriRuntime
  }

  /** Make authenticated API call to Kiri daemon. */
  private fun authenticatedCall(
    endpoint: String,
    method: String = "GET",
    body: JSONObject? = null
  ): String? {
    // 1. Check authentication
    if (!authSecurity.browserAllowed(/* ... */)) {
      // Re-authenticate or return null
      return null
    }

    // 2. Build request
    val url = "$baseUrl/$endpoint"
    val jsonBody = body?.toString()

    // 3. Execute HTTP request
    return try {
      val conn = java.net.HttpURLConnection(url).apply {
        requestMethod = method
        setRequestProperty("Content-Type", "application/json")
        if (method == "POST") {
          outputStream.use { write(it, jsonBody) }
        }
        readInputStream()
      }
    } catch (e: Exception) {
      Log.e(TAG, "Kiri API call failed: ${e.message}")
      null
    }
  }

  /** Read response from HTTP connection. */
  private fun readInputStream(): String {
    // Read from connection input stream
    return ""
  }

  /** Pull a container image. */
  fun pullImage(imageRef: String, progress: (String) -> Unit): Boolean {
    return authenticatedCall("images/create?fromImage=$imageRef") != null
  }

  /** List containers. */
  fun listContainers(): List<KiriContainer> {
    val response = authenticatedCall("containers/json")
    // Parse JSON response into KiriContainer objects
    return emptyList()
  }

  /** Create a container. */
  fun createContainer(spec: KiriContainerSpec): Result<KiriContainer, String> {
    val body = KiriContainerSpecToJson(spec).toString()
    val response = authenticatedCall("containers/create", "POST", JSONObject(body))
    // Parse response
    return Result.error("Not yet implemented")
  }

  /** Start a container. */
  fun startContainer(id: String): Boolean {
    return authenticatedCall("containers/$id/start", "POST") != null
  }

  /** Stop a container. */
  fun stopContainer(id: String): Boolean {
    return authenticatedCall("containers/$id/stop", "POST") != null
  }

  /** Remove a container. */
  fun removeContainer(id: String, force: Boolean = true): Boolean {
    return authenticatedCall("containers/$id?force=$force", "DELETE") != null
  }

  /** Execute command in container. */
  fun execContainer(id: String, command: List<String>): Result<ExecResult, String> {
    val body = JSONObject().put("Cmd", command).toString()
    val response = authenticatedCall("containers/$id/exec", "POST", JSONObject(body))
    return Result.error("Not yet implemented")
  }

  /** Get container logs. */
  fun getLogs(id: String, tail: Int = 50): List<String> {
    val response = authenticatedCall("containers/$id/logs?tail=$tail")
    // Parse and return log lines
    return emptyList()
  }

  /** Get container inspect data. */
  fun inspectContainer(id: String): Result<KiriContainer, String> {
    val response = authenticatedCall("containers/$id/json")
    return Result.error("Not yet implemented")
  }
}
```

**Key design decisions**:
1. **Authentication**: All calls go through existing dashboard auth (cookie/Bearer)
2. **Socket preferred**: Unix socket for local-only communication; HTTP fallback
3. **Error handling**: All methods return Result type (success/failure) with descriptive messages
4. **Input validation**: Validate before sending to daemon (container names, image refs, etc.)
5. **Rate limiting**: Respect any rate limits the daemon implements

**Testing**:
- Unit test: `pullImage()` returns false when no daemon
- Unit test: `listContainers()` returns empty list when no containers
- Unit test: `createContainer()` validates input before API call
- Unit test: `execContainer()` validates command before API call

---

### Step 4: Add Capability Detector (KiriCapabilityDetector.kt)

**File**: `app/src/main/java/dev/homedroid/KiriCapabilityDetector.kt` (new)

**Implementation**:

```kotlin
package dev.homedroid

import android.content.Context
import android.os.CpuUsage
import java.io.File

/**
 * Detects Kiri runtime capabilities on the current Android device.
 * Returns which features are available and which are restricted/unsupported.
 */
class KiriCapabilityDetector(private val ctx: Context) {

  /** Complete capability matrix. */
  data class Result(
    val clone3: Boolean,
    val userNamespaces: Boolean,
    val pidNamespaces: Boolean,
    val mountNamespaces: Boolean,
    val networkNamespaces: Boolean,
    val cgroupV2: Boolean,
    val overlayFs: Boolean,
    val seccomp: Boolean,
    val kernelVersion: String,
    val restrictions: List<String>
  )

  /** Run capability detection. */
  fun detect(): Result {
    val restrictions = mutableListOf<String>()
    val kernelVersion = try {
      // Read /proc/version
      val version = File("/proc/version").readText()
      // Extract version string
      version.split(' ').getOrElse(2) { "unknown" }
    } catch (_: Exception) {
      "unknown"
    }

    // Check clone3 availability
    val clone3 = try {
      // Test if clone3 syscall is available
      // Can check /proc/sys/kernel/clones or attempt syscall
      false  // placeholder - implement when ready
    } catch (_: Exception) {
      restrictions.add("clone3 check failed")
      false
    }

    // Check user namespaces
    val userNamespaces = try {
      // Check UID range and namespace creation
      false  // placeholder
    } catch (_: Exception) {
      restrictions.add("user namespace check failed")
      false
    }

    // Check cgroup v2
    val cgroupV2 = File("/sys/fs/cgroup").exists() && File("/sys/fs/cgroup/tasks").canRead()

    // Check overlayfs
    val overlayFs = try {
      // Test mount -t overlay overlay ...
      false  // placeholder
    } catch (_: Exception) {
      restrictions.add("overlayfs check failed")
      false
    }

    // Check seccomp
    val seccomp = try {
      // Test /proc/self/status seccomp flag
      false  // placeholder
    } catch (_: Exception) {
      restrictions.add("seccomp check failed")
      false
    }

    return Result(
      clone3 = clone3,
      userNamespaces = userNamespaces,
      pidNamespaces = clone3 || false,  // approximate
      mountNamespaces = clone3 || false,  // approximate
      networkNamespaces = false,  // heavily restricted on Android
      cgroupV2 = cgroupV2,
      overlayFs = overlayFs,
      seccomp = seccomp,
      kernelVersion = kernelVersion,
      restrictions = restrictions
    )
  }

  /** Get human-readable summary of capabilities. */
  fun getSummary(result: Result): String {
    val sb = StringBuilder()
    sb.append("Kiri Capabilities Summary:\n")
    sb.append("- Kernel: ${result.kernelVersion}\n")
    sb.append("- clone3: ${if (result.clone3) "available" else "NOT available"}\n")
    sb.append("- User namespaces: ${if (result.userNamespaces) "available" else "RESTRICTED"}\n")
    sb.append("- CGroup v2: ${if (result.cgroupV2) "available" else "not writable"}\n")
    sb.append("- OverlayFS: ${if (result.overlayFs) "available" else "not supported"}\n")
    sb.append("- SECCOMP: ${if (result.seccomp) "available" else "limited"}\n")
    
    if (result.restrictions.isNotEmpty()) {
      sb.append("\nRestrictions:\n")
      result.restrictions.forEach { sb.append("  - $it\n") }
    }
    
    return sb.toString()
  }
}
```

**Integration**:
- Called by `KiriRuntimeManager` during initialization
- Results displayed in dashboard (optional "Kiri compatibility" section)
- Determines which Kiri features to enable/disable

**Testing**:
- Unit test: `detect()` returns a Result with all fields populated
- Unit test: `getSummary()` produces readable output
- Unit test: Restrictions list reflects actual Android limitations

---

### Step 5: Add Dashboard Integration

**Files modified**:
- `app/src/main/java/dev/homedroid/Dashboard.kt` — Add Kiri API endpoints
- `app/src/main/res/values/strings.xml` — Add Kiri-related strings
- `app/src/main/res/layout/` — Add Kiri dashboard section (if UI needed)

**Dashboard API endpoints to add** (in `Dashboard.route()`):

```kotlin
// In the route method, add new endpoint handlers:

// Kiri status
r.method == "GET" && seg == listOf("kiri", "status") -> Response.json(kiriStatus())

// Kiri containers listing
r.method == "GET" && seg == listOf("kiri", "containers") -> Response.json(kiriContainers())

// Kiri container create
r.method == "POST" && seg == listOf("kiri", "container", "create") -> createContainer(r)

// Kiri container start
r.method == "POST" && seg == listOf("kiri", "container", "start") -> startContainer(r)

// Kiri container stop
r.method == "POST" && seg == listOf("kiri", "container", "stop") -> stopContainer(r)

// Kiri container remove
r.method == "POST" && seg == listOf("kiri", "container", "remove") -> removeContainer(r)

// Kiri images listing
r.method == "GET" && seg == listOf("kiri", "images") -> Response.json(kiriImages())

// Kiri image pull
r.method == "POST" && seg == listOf("kiri", "image", "pull") -> pullImage(r)

// Kiri compose import
r.method == "POST" && seg == listOf("kiri", "compose", "import") -> importCompose(r)
```

**Kiri status endpoint implementation**:
```kotlin
private fun kiriStatus(): JSONObject {
    val kiri = KiriRuntimeManager(ctx)
    return JSONObject().put(
      "available", kiri.isAvailable(),
      "running", kiri.isRunning(),  // add isRunning()
      "version", kiri.version,      // add version getter
      "containers", kiri.containerCount,
      "running", kiri.runningCount,
      "error", kiri.error ?: JSONObject.NULL
    )
}
```

**Dashboard UI section** (optional, in dashboard.html or new layout):
- "Kiri" section in modules page
- Toggle to enable/disable Kiri integration
- Status indicator (available/running/error)
- Container management buttons (when Kiri running)
- Image pull interface

**Strings to add** (strings.xml):
```xml
<string name="kiri">Kiri</string>
<string name="kiri_integration">Kiri Container Runtime</string>
<string name="kiri_available">Kiri available</string>
<string name="kiri_unavailable">Kiri not available on this device</string>
<string name="kiri_root_required">Root access required for full Kiri functionality</string>
<string name="kiri_enabling">Enabling Kiri...</string>
<string name="kiri_disabling">Disabling Kiri...</string>
<string name="kiri_pull_image">Pull Image</string>
<string name="kiri_create_container">Create Container</string>
<string name="kiri_remove_container">Remove Container</string>
<string name="kiri_no_containers">No containers running</string>
<string name="kiri_compose">Compose</string>
```

**Dashboard layout considerations**:
- Kiri section only appears when `kiriRuntime.isAvailable()` returns true
- Shows compatibility status from `KiriCapabilityDetector`
- Clear "opt-in" language — Kiri is off by default
- "Learn more" link to documentation

**Testing**:
- Unit test: new API endpoints return 401 without auth
- Unit test: endpoints return correct status when Kiri available
- Instrumentation test: dashboard UI shows/hides Kiri section based on availability
- Visual regression: dashboard layout unchanged when Kiri unavailable

---

### Step 6: Add Kiri Runtime Tests

**Test files** (new in `app/src/test/java/dev/homedroid/`):

1. **KiriRuntimeManagerTest.kt** — Test runtime manager behavior
2. **KiriEngineAdapterTest.kt** — Test engine adapter (mock daemon)
3. **KiriCapabilityDetectorTest.kt** — Test capability detection

**KiriRuntimeManagerTest.kt** (example):

```kotlin
import dev.homedroid.KiriRuntimeManager
import dev.homedroid.KiriStatus
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

class KiriRuntimeManagerTest {

  private lateinit var manager: KiriRuntimeManager
  private lateinit var mockContext: Context

  @Before
  fun setUp() {
    // Create mock context
    mockContext = mock(Context::class.java)
    `when`(mockContext.getPackageName).thenReturn("test.app")
    manager = KiriRuntimeManager(mockContext)
  }

  @Test
  fun `isAvailable returns false when no kiri binary`() {
    assertFalse(manager.isAvailable())
  }

  @Test
  fun `getStatus returns default status`() {
    val status = manager.getStatus()
    assertFalse(status.available)
    assertFalse(status.running)
    assertNull(status.version)
    assertNull(status.error)
    assertEquals(0, status.containerCount)
    assertEquals(0, status.runningCount)
  }

  @Test
  fun `start returns false when no binary`() {
    assertFalse(manager.start())
  }

  @Test
  fun `stop returns true when not running`() {
    assertTrue(manager.stop())
  }
}
```

**KiriEngineAdapterTest.kt** (example with mock):

```kotlin
import dev.homedroid.KiriEngineAdapter
import dev.homedroid.KiriRuntimeManager
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

class KiriEngineAdapterTest {

  private lateinit var adapter: KiriEngineAdapter
  private lateinit var mockContext: Context
  private lateinit var mockRuntime: KiriRuntimeManager

  @Before
  fun setUp() {
    mockContext = mock(Context::class.java)
    mockRuntime = mock(KiriRuntimeManager::class.java)
    `when`(mockRuntime.isAvailable()).thenReturn(true)
    adapter = KiriEngineAdapter(mockContext).also {
      it.runtime = mockRuntime
    }
  }

  @Test
  fun `listContainers returns empty when no daemon`() {
    `when`(mockRuntime.isAvailable()).thenReturn(false)
    val containers = adapter.listContainers()
    assertTrue(containers.isEmpty())
  }

  @Test
  fun `pullImage returns false when daemon unavailable`() {
    `when`(mockRuntime.isAvailable()).thenReturn(false)
    val result = adapter.pullImage("test:image", {})
    assertFalse(result)
  }
}
```

**KiriCapabilityDetectorTest.kt**:

```kotlin
import dev.homedroid.KiriCapabilityDetector
import dev.homedroid.KiriCapabilityDetector.Result
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import java.io.File

class KiriCapabilityDetectorTest {

  private lateinit var detector: KiriCapabilityDetector
  private lateinit var mockContext: Context

  @Before
  fun setUp() {
    mockContext = mock(Context::class.java)
    detector = KiriCapabilityDetector(mockContext)
  }

  @Test
  fun `detect returns Result with all fields`() {
    val result = detector.detect()
    assertNotNull(result)
    assertTrue(result is KiriCapabilityDetector.Result)
    // All fields should be populated (even if false)
    assert(result.clone3 is Boolean)
    assert(result.userNamespaces is Boolean)
    assert(result.cgroupV2 is Boolean)
    assert(result.overlayFs is Boolean)
    assert(result.seccomp is Boolean)
    assert(result.kernelVersion != null)
  }

  @Test
  fun `getSummary produces readable output`() {
    val result = detector.detect()
    val summary = detector.getSummary(result)
    assertTrue(summary.length > 0)
    assertTrue(summary.contains("Kiri"))
  }
}
```

**Testing infrastructure**:
- All tests use JUnit 4 (as established in project)
- Mockito/Kotlin mocks for dependencies
- No Android device required (unit tests only)
- Tests run via `./gradlew testDebugUnitTest`

**Verification**:
- `./gradlew testDebugUnitTest` passes with all new tests
- No existing tests broken
- Code coverage remains adequate

---

### Step 7: Update Documentation

**Files to create/update**:
- `docs/KIRI_INTEGRATION/07_TESTING_PLAN.md` — Testing strategy
- `docs/KIRI_INTEGRATION/08_KNOWN_LIMITATIONS.md` — Known blockers
- `README.md` — Mention Kiri integration (optional/advanced)
- `AGENTS.md` — Update if new conventions

**07_TESTING_PLAN.md** content overview:
- Runtime tests (detection, init, startup, shutdown)
- Container tests (pull, create, start, stop, remove)
- Storage tests (volumes if supported)
- Networking tests (basic container networking)
- Integration tests (Home Assistant preserved, etc.)
- Stability tests (24h runtime, screen off, etc.)

**08_KNOWN_LIMITATIONS.md** content overview:
- clone3 availability varies by kernel
- User namespaces restricted on Android
- No systemd — uses Foreground Service instead
- Cgroup limited via PRoot emulation
- Network namespaces heavily restricted
- OverlayFS not available (Android partition layout)
- Seccomp mode variable
- Root required for full features (optional mode)
- Battery impact from daemon
- Memory overhead from dual-layer (PRoot + Kiri)

---
*Implementation plan based on Homedroid development conventions. Current as of 7 December 2026.*