# 05_INTEGRATION_DESIGN.md

## Kiri Integration Design for Homedroid

### Overview

This document designs the modular integration layer that adds Kiri container runtime capabilities to Homedroid while preserving the existing architecture. The integration follows Homedroid's conventions and introduces Kiri as an **optional, opt-in enhancement**.

### 6.1 Runtime Manager

**Class**: `KiriRuntimeManager` (new file in `app/src/main/java/dev/homedroid/`)

**Responsibilities**:

| Responsibility | Description |
|---------------|-------------|
| Detect Kiri installation | Check for kiri binary in `$PATH` or `~/bin/kiri`; verify daemon responds |
| Verify runtime compatibility | Check kernel features (clone3), SELinux state, cgroup availability |
| Install or initialize the runtime | Download kiri binary if needed; set up directories |
| Start and stop the daemon | Manage Foreground Service; send start/stop commands |
| Monitor daemon health | Ping socket, detect crashes, report status |
| Detect crashes | Monitor exit codes, restart with backoff policy |
| Restart according to controlled policies | Exponential backoff, max retries, user-configurable |
| Collect diagnostic information | Logs, version, memory footprint, uptime |
| Expose runtime status to dashboard | JSON API endpoints, status widget data |

**Key Methods**:
- `isAvailable(): Boolean` — Is kiri daemon running and responsive?
- `start(): Boolean` — Start kiri daemon, return success/failure
- `stop(): Boolean` — Stop kiri daemon gracefully
- `getStatus(): KiriStatus` — Current runtime status
- `pullImage(imageRef, log): Boolean` — Pull container image
- `createContainer spec): Boolean` — Create container from spec
- `startContainer(containerId): Boolean` — Start running container
- `stopContainer(containerId): Boolean` — Stop running container
- `removeContainer(containerId): Boolean` — Remove container
- `execContainer(containerId, command): Boolean` — Execute command in container
- `listContainers(): List<KiriContainer>` — List all containers

**KiriStatus data class**:
```kotlin
data class KiriStatus(
    val available: Boolean,
    val running: Boolean,
    val version: String?,
    val uptimeMillis: Long,
    val memoryUsageMb: Double,
    val containerCount: Int,
    val runningCount: Int,
    val error: String?  // null if no error
)
```

### 6.2 Engine API Adapter

**Class**: `KiriEngineAdapter` (new file)

**Integrates with**: Kiri daemon's Docker-compatible API

**Expected functionality**:

| Operation | API Endpoint | Homedroid Equivalent |
|-----------|-------------|---------------------|
| Engine info | `GET /version` | Runtime version, API version |
| Container listing | `GET /containers/json` | List containers in dashboard |
| Container creation | `POST /containers/create` | Create new container |
| Container inspection | `GET /containers/{id}/json` | Container details page |
| Container start | `POST /containers/{id}/start` | Start container action |
| Container stop | `POST /containers/{id}/stop` | Stop container action |
| Container restart | `POST /containers/{id}/restart` | Restart container action |
| Container remove | `DELETE /containers/{id}` | Remove container action |
| Container logs | `GET /containers/{id}/logs` | View container logs |
| Image listing | `GET /images/json` | List images in dashboard |
| Image pull | `POST /images/create?fromImage=...` | Pull image operation |
| Image remove | `DELETE /images/{name}:tag` | Remove image action |
| Exec in container | `POST /containers/{id}/exec` | Execute command in container |
| Network management | `POST /networks/create` | Network creation (optional) |
| Volume management | `POST /volumes/create` | Volume creation (optional) |

**Implementation approach**:
1. **Unix socket communication**: Connect to kiri daemon at `/var/run/kiri.sock` or `127.0.0.1:kiri-port`
2. **HTTP with authentication**: All requests include dashboard auth cookie/Bearer token
3. **Input validation**: Validate all payloads before sending to daemon
4. **Error handling**: Map daemon errors to user-friendly messages
5. **Rate limiting**: Respect any rate limits from daemon

**Adapter methods** (key ones):
- `fun call(endpoint: String, method: String, body: JSONObject? = null): Response`
- `fun withAuth(request: Request): Request` — add auth headers/cookies
- `fun validateContainerName(name: String): Boolean` — naming validation
- `fun validateImageRef(ref: String): Boolean` — image reference validation

### 6.3 Capability Detector

**Class**: `KiriCapabilityDetector` (new file)

**Determines what Kiri features are available on the current device**:

| Capability | Check | Result if Unavailable |
|------------|-------|----------------------|
| `clone3` support | `/proc/sys/kernel/clones` or syscall test | Limited container isolation |
| `user namespaces` | UID check, /proc/self/ns/user | User-namespace-only containers |
| `cgroup v2` access | `/sys/fs/cgroup/` writability | No cgroup resource limits |
| `overlayfs` support | Mount test | No layered filesystem |
| `seccomp` support | Test syscall filtering | Default seccomp profile |
| `network namespaces` | Net namespace test | No custom networking |
| `pid namespaces` | PID namespace test | No process isolation beyond basic |
| `memory limits` | Cgroup memory test | No memory throttling |
| `cpu limits` | Cgroup CPU test | No CPU time throttling |

**Detection approach**:
1. Run diagnostic commands inside Alpine/PRoot environment
2. Parse `/proc` and `/sys` files
3. Test specific syscalls if accessible
4. Return capability matrix to integration manager

### 6.4 Lifecycle Manager

**Class**: `KiriLifecycleManager` (new file)

**Manages Kiri daemon lifecycle**:

| State | Transition | Trigger |
|-------|-----------|---------|
| `STOPPED` | → `STARTING` | User enables Kiri via dashboard |
| `STARTING` | → `RUNNING` | Daemon responds to ping |
| `RUNNING` | → `STOPPING` | User disables Kiri |
| `RUNNING` → `DEGRADED` | Crash or unresponsive | No response to ping after retries |
| `DEGRADED` → `STOPPED` | Manual user action | User forces stop |
| `STOPPED` → `STARTING` | User re-enables | User enables again |

**Policies**:
- **Auto-restart**: Yes, with exponential backoff (1s, 2s, 4s, 8s, 16s... max 5 min)
- **Max retries**: 5 consecutive failures before giving up
- **User override**: User can force stop/start from dashboard
- **Android lifecycle**: Daemon survives screen-off (Foreground Service); killed if app process terminates

**Lifecycle events** (broadcast or callback):
- `onKiriStarted()`
- `onKiriStopped()`
- `onKiriError(String error)`
- `onKiriStatusChanged(KiriStatus status)`

### 6.5 Container Manager

**Class**: `KiriContainerManager` (new file)

**Manages container lifecycle operations**:

**Container data class**:
```kotlin
data class KiriContainer(
    val id: String,
    val name: String,
    val image: String,
    val status: KiriContainer.Status,
    val ports: List<KiriPort>,
    val created: Long,
    val labels: Map<String, String>,
    val state: Map<String, String>
)

enum class KiriContainer.Status {
    CREATED, RUNNING, PAUSED, STOPPED, REMOVING, ERROR
}

data class KiriPort(
    val privatePort: Int,
    val publicPort: Int?,
    val protocol: String = "tcp"
)
```

**Operations**:
- `create(containerSpec): Result<KiriContainer, String>` — Create and return container
- `start(id): Result<Unit, String>` — Start running container
- `stop(id): Result<Unit, String>` — Stop container
- `restart(id): Result<Unit, String>` — Restart container
- `remove(id): Result<Unit, String>` — Remove container (with confirmation)
- `inspect(id): Result<KiriContainer, String>` — Get container details
- `logs(id, tail): Result<List<String>, String>` — Get container logs (last N lines)
- `exec(id, command): Result<ExecResult, String>` — Execute command in container

**Confirmation dialogs** (for destructive actions):
- "Remove container [name]? This will stop and delete all data."
- "This will pull [image]:tag from [registry]. Continue?"
- "Resource limits will be set: [CPU, memory]. Continue?"

### 6.6 Image Manager

**Class**: `KiriImageManager` (new file)

**Manages container image operations**:

**Image data class**:
```kotlin
data class KiriImage(
    val name: String,      // e.g., "nginx:latest" or "ghcr.io/user/app:tag"
    val id: String,        // Full image ID/ digest
    val repo: String,      // Repository part
    val tag: String,       // Tag part
    val architecture: String, // arm64, amd64, etc.
    val size: Long?,       // Size in bytes, null if unknown
    val created: Long?,    // Creation timestamp, null if unknown
    val status: KiriImage.Status
)

enum class KiriImage.Status {
    PULLED, EXISTS, FAILED, UNKNOWN
}
```

**Operations**:
- `pull(imageRef, progressListener): Result<KiriImage, String>` — Pull image from registry
- `list(): Result<List<KiriImage>, String>` — List local images
- `inspect(name): Result<KiriImage, String>` — Get image details
- `remove(name): Result<Unit, String>` — Remove local image
- `tag(source, target): Result<Unit, String>` — Tag image

**Image pull flow**:
1. User selects image from registry or enters custom reference
2. Dashboard shows progress (layers, estimated time)
3. Validate image against allowed registries list
4. Pull layers via Kiri engine API
5. Verify SHA-256 digest
6. Store image metadata in `.homedroid/kiri/images.json`
7. Update dashboard display

### 6.7 Compose Manager

**Class**: `KiriComposeManager` (new file)

**Supports Docker Compose YAML operations**:

**Supported YAML features** (verify with actual Kiri implementation):
- `services:` definitions
- `image:` specification
- `ports:` mapping
- `environment:` variables
- `volumes:` mounts
- `depends_on:` service ordering
- `volumes_from:` (limited)
- `command:` override
- `entrypoint:` override

**Not supported** (to be verified):
- Service scaling (`deploy.replicas`)
- Advanced networking (user-defined networks with custom configs)
- GPU device plugins
- Secret management (outside Kiri scope)
- Swarm mode

**Operations**:
- `importYaml(yamlText): Result<ComposeProject, String>` — Parse and validate YAML
- `start(projectName): Result<Unit, String>` — Start compose project
- `stop(projectName): Result<Unit, String>` — Stop compose project
- `restart(projectName): Result<Unit, String>` — Restart compose project
- `logs(projectName, serviceName, tail): Result<List<String>, String>` — Get service logs
- `status(projectName): Result<ComposeProjectStatus, String>` — Project status

**YAML validation**:
- Required fields: `services`, each service must have `image`
- Port conflicts checked against existing services
- Volume names must not conflict with host paths
- Environment variables validated (no shell metacharacters)

### 6.8 Log and Terminal Manager

**Provides log and terminal access**:

| Feature | Implementation |
|---------|---------------|
| Runtime logs | `GET /_kiri/logs` — daemon startup, init messages |
| Container logs | `GET /containers/{id}/logs?tail=50` — last N lines |
| Search and filtering | Client-side grep on log lines |
| Time-based filtering | Filter by timestamp if present |
| Error highlighting | Mark lines containing "error", "ERROR", "failed", "FAILED" |
| Safe command execution | Exec through Kiri engine, not host shell |

**Terminal restrictions**:
- No unrestricted host shell access
- Commands routed through Kiri engine `POST /containers/{id}/exec`
- Output filtered and monitored
- Maximum execution time configurable (e.g., 30 seconds)
- Resource limits enforced per command

**Safe execution flow**:
1. User enters command in dashboard
2. System validates no dangerous metacharacters (`;`, `&`, `|`, `` ` ``, `$`, `>`, `<`, `(` `)`)
3. Command sent to Kiri engine `exec` API
4. Kiri creates exec session in container namespace
5. Output streamed back to dashboard with timeout
6. Session terminated on timeout or user cancel

### 6.9 Resource Monitor

**Monitoring capabilities**:

| Resource | Monitoring Approach | Alert Threshold |
|----------|-------------------|-----------------|
| CPU | % usage from container stats | > 80% sustained > 30s |
| RAM | Working set from container stats | > 90% of limit |
| Storage | Container filesystem size | > 90% of quota |
| Temperature | Device temperature (if available) | > 45°C sustained |
| Battery | Discharge rate | < 5% per hour while running |
| Disk I/O | Read/write ops from container | Unusually high |

**Policies** (configurable):
- Maximum runtime memory allocation (default: 512 MB)
- Maximum container memory (default: 256 MB)
- CPU limits (default: 50% of one core)
- Storage quotas (default: 2 GB of phone storage)
- Automatic warning thresholds
- Controlled shutdown during critical battery conditions

**Monitoring loop**:
- Runs every 5 seconds when Kiri is active
- Updates dashboard status widgets
- Triggers alerts if thresholds exceeded
- Logs violations for audit

### 6.10 Security Manager

**Implements security controls**:

| Control | Implementation |
|---------|---------------|
| API authentication | Dashboard cookie/Bearer token on all requests |
| Local-only socket | Bind to 127.0.0.1 or Unix socket with 0600 permissions |
| Strict API authorization | Validate each endpoint's permissions |
| Input validation | Validate all user inputs before API calls |
| Safe image handling | Allowlist registries, pin tags, digest verification |
| Container isolation | User namespaces where available, no privileged mode |
| Storage access restrictions | Explicit binds only, no wildcard mounts |
| Port conflict detection | Check port availability before assignment |
| Audit logging | Log all significant operations |
| Secrets management | Store credentials in protected files, not in source |

**Security enforcement points**:
1. **Dashboard level**: All `/api/kiri/*` endpoints require valid session
2. **Adapter level**: Each API call validates auth before sending to daemon
3. **Daemon level**: Kiri engine may have its own auth; we wrap with our auth
4. **File system**: Config files at `.homedroid/kiri/` with 0600 permissions
5. **Runtime level**: Resource limits enforced by cgroups where available

---
*Integration design based on Homedroid architecture conventions and Kiri's Docker API compatibility. Current as of 7 December 2026.*