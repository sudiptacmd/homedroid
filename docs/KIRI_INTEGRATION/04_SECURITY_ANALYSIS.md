# 04_SECURITY_ANALYSIS.md

## Security Analysis — Kiri Integration into Homedroid

### Executive Summary

**Kiri integration introduces significant security considerations.** This document analyzes the security surface area, identifies required protections, and documents the differences between unrooted and root-based deployment modes. All changes must preserve Homedroid's existing security model while optionally adding Kiri capabilities.

### 1. Threat Model

| Threat Actor | Capability | Target | Likelihood | Impact |
|-------------|-----------|--------|------------|--------|
| **Malicious app** | Access to localhost:8800 | Dashboard, services | High (app can reach LAN) | Medium — dashboard auth required |
| **Network attacker** | Intercept API traffic | Docker Engine API | Medium (LAN only) | High — container escape |
| **Compromised phone** | Root access | Entire system | Low-Medium (root required) | Critical — full system access |
| **Untrusted container image** | Malicious Docker image | Host filesystem | Medium | High — container escape |
| **Background process** | Rogue container | Host resources | Low (with limits) | Medium — resource exhaustion |

### 2. Security Boundaries — Current Homedroid Model

#### 2.1 Application Sandbox
- **Status**: Standard Android app sandbox
- **Scope**: Each app isolated by UID, Linux permissions
- **Kiri impact**: Existing; Kiri runs within same sandbox if at all

#### 2.2 Dashboard Authentication
- **Mechanism**: Generated password, cookie-based session
- **Protection**: HttpOnly/SameSite cookies, rate-limited attempts
- **Kiri impact**: Must extend to Kiri API endpoints if exposed

#### 2.3 SSH Access
- **Mechanism**: Public-key only, rate-limited attempts
- **Protection**: Authorized keys file, port knocking optional
- **Kiri impact**: Separate from Kiri; no direct intersection

#### 2.4 MCP (Model-Context-Protocol)
- **Mechanism**: Separate token, off by default
- **Protection**: Write access requires explicit approval
- **Kiri impact**: Could share token mechanism for Kiri API

#### 2.5 Desktop Companion
- **Mechanism**: Connects to phone port 8800, pair token required
- **Protection**: Per-run token, Origin header check, CSP
- **Kiri impact**: Different surface; could integrate auth

### 3. Kiri-Specific Security Requirements

#### 3.1 API Authentication (Mandatory)
- **Requirement**: All Kiri engine socket/API calls must be authenticated
- **Implementation options**:
  - Dashboard password reuse (existing mechanism)
  - Separate Kiri token (like MCP)
  - TLS mutual authentication
- **Rationale**: Prevent unauthorized container creation/removal

#### 3.2 Local-Only Privileged Socket Access (Mandatory)
- **Requirement**: Kiri daemon socket must NOT be exposed to LAN or Internet
- **Implementation**:
  - Unix socket at protected path (e.g., `/var/run/kiri.sock`)
  - File permissions 0600, owned by app UID
  - No network binding (bind to 127.0.0.1 only, or Unix socket only)
- **Rationale**: Prevent remote container manipulation

#### 3.3 Strict API Authorization (Mandatory)
- **Requirement**: Each API endpoint must validate permissions
- **Endpoints needing protection**:
  - `POST /containers/create` — create new container
  - `POST /containers/{id}/start` — start container
  - `POST /containers/{id}/stop` — stop container
  - `DELETE /containers/{id}` — remove container
  - `POST /containers/{id}/exec` — execute command in container
  - `GET /images/{name}/pull` — pull image from registry
  - `POST /images/{name}:tag` — tag/rename image
- **Rationale**: Prevent unauthorized operations on managed containers

#### 3.4 Input Validation (Mandatory)
- **Requirement**: All user input to Kiri must be validated
- **Validation required**:
  - Container names: alphanumeric, length limits
  - Image references: validate against allowed registries
  - Resource limits: CPU, memory bounds checking
  - Mount paths: prevent host path traversal
  - Environment vars: no injection of shell metacharacters
- **Rationale**: Prevent command injection and container escape

#### 3.5 Safe Image and Registry Handling (Mandatory)
- **Requirement**: Only pull from trusted registries; validate image integrity
- **Implementation**:
  - Allowlist of permitted registries (Docker Hub, ghcr.io, etc.)
  - SHA-256 digest verification (already partially in Oci.kt)
  - Reject `:latest` tags in production (pin to specific versions)
  - Scan images for known vulnerabilities where possible
- **Rationale**: Prevent supply chain attacks via malicious images

#### 3.6 Protected Configuration Files (Mandatory)
- **Requirement**: Kiri configuration must be protected from unauthorized modification
- **Files to protect**:
  - Kiri daemon configuration
  - API authentication tokens/keys
  - Allowed registries list
  - Resource limit defaults
- **Protection**:
  - File permissions 0600, owned by app UID
  - Not world-readable
  - Stored outside web-root
  - Dashboard password protection extends to Kiri config

#### 3.7 Secrets Management (Recommended)
- **Requirement**: API tokens, registry credentials must not be in source code
- **Implementation**:
  - Store in `.homedroid/kiri/` directory with 0600 permissions
  - Dashboard-mediated setup (user enters via UI, not hardcoded)
  - Auto-revoke on app uninstall
  - Per-app secrets (like {{secret}} already used in Services.kt)
- **Rationale**: Prevent credential leakage

#### 3.8 Container Isolation (Mandatory)
- **Requirement**: Containers must not escape to host system
- **Isolation techniques**:
  - User namespaces (if available — restricted on Android)
  - Cgroup v2 resource limits (CPU, memory)
  - No privileged mode containers
  - Read-only filesystem mounts where possible
  - Drop all capabilities by default
- **Rationale**: Container escape would compromise host

#### 3.9 Storage Access Restrictions (Mandatory)
- **Requirement**: Container storage must not expose host data
- **Implementation**:
  - Explicit bind mounts only, no wildcard mounts
  - `@storage` and `@data/` prefixes handled as already done in Services.kt
  - No `/system`, `/vendor`, `/proc`, `/sys` mounts
  - Data directories explicitly created and managed
- **Rationale**: Prevent accidental host filesystem exposure

#### 3.10 Port Conflict Detection (Mandatory)
- **Requirement**: Prevent container ports from conflicting with existing services
- **Implementation**:
  - Port allocation through existing dashboard mechanism
  - `portFree()` check before assigning container ports
  - Dashboard port registry maintained
  - Conflict errors returned to user
- **Rationale**: Prevent service disruption from port collisions

#### 3.11 Audit Logging (Recommended)
- **Requirement**: Log significant Kiri operations for forensic analysis
- **Events to log**:
  - Container creation (image, name, user)
  - Container start/stop/restart
  - Container removal (with confirmation)
  - Image pulls (registry, digest)
  - API authentication events (success/failure)
  - Resource limit violations
- **Storage**:
  - Rotated log file in `/data/data/<pkg>/.homedroid/kiri/`
  - Not readable by other apps
  - Retain 30 days, then rotate
- **Rationale**: Incident response and forensic analysis

#### 3.12 Secure Backup and Restore (Recommended)
- **Requirement**: Kiri state must survive app reinstall with proper security
- **Backup data**:
  - Container configurations (without secrets)
  - Image pull credentials (encrypted)
  - Volume data (if supported)
- **Restore**:
  - User-initiated only
  - Validate integrity before restore
  - Clear previous state on restore
- **Rationale**: Disaster recovery without compromising security

### 4. Security Differences: Unrooted vs Root Modes

| Security Aspect | Unrooted Mode | Root Mode |
|----------------|---------------|-----------|
| **Daemon access** | Unix socket, local-only | Direct /dev/kvm, /dev/cgroup access |
| **Namespace creation** | Restricted (via PRoot emulation) | Full kernel namespace creation |
| **Cgroup manipulation** | Limited via PRoot | Full cgroup v1/v2 control |
| **Container privileges** | User-namespace only (no privileged) | Can create privileged containers |
| **Image registry access** | Allowed registries only | Can access any registry |
| **Host filesystem access** | Strictly prohibited | Still prohibited (but harder to enforce) |
| **SELinux enforcement** | Enforced | Can set to permissive |
| **Audit logging** | Recommended | Required for compliance |
| **User exposure** | "Optional, advanced mode" | Clearly documented risk |
| **Default state** | Disabled (Kiri not running) | User must explicitly enable |
| **Warranty impact** | None | Void device warranty |
| **Security notice** | Prominently documented | Prominently documented |

### 5. Implementation Recommendations

#### 5.1 Architecture for Secure Integration

```
+---------------------+       +---------------------+
|  Homedroid App      |       |  Kiri Daemon (optional) |
|  (Android process)  |       |  (Rust binary, optional) |
+----------+----------+       +----------+-----------+
           |                               |
           | Unix socket (127.0.0.1)     |
           v                               v
+----------+----------+       +----------+-----------+
|  Dashboard Server   |       |  Kiri Engine       |
|  (Java/Kotlin)      |       |  (Docker API impl)   |
+----------+----------+       +----------+-----------+
           |                               ^
           | Auth (cookie/Bearer)        |
           +-----------------------------+
```

#### 5.2 Required Code Changes

1. **Kiri Runtime Manager** (`KiriRuntimeManager.kt` — new):
   - Detect Kiri installation (check for daemon binary)
   - Start/stop Kiri daemon as background operation (Foreground Service)
   - Manage Unix socket communication
   - Handle daemon lifecycle (crash recovery, restart policies)

2. **Kiri Engine Adapter** (`KiriEngineAdapter.kt` — new):
   - Implement Docker Engine API client
   - Wrap all calls with authentication
   - Input validation layer
   - Response parsing and error handling

3. **Security Middleware** (modify `Dashboard.kt`):
   - Authenticate Kiri API requests
   - Add Kiri-specific endpoint guards
   - Integrate with existing auth security

4. **Configuration Storage** (modify `Config.kt` or new file):
   - Kiri daemon path
   - Allowed registries list
   - Resource default limits
   - Auth token storage (0600 file)

5. **Dashboard API Extensions** (modify `Dashboard.kt`):
   - `/api/kiri/status` — Kiri runtime status
   - `/api/kiri/containers` — container management
   - `/api/kiri/images` — image management
   - All endpoints require existing dashboard auth

#### 5.3 Permission Model

| Permission | Mode | User Action |
|-----------|------|-------------|
| `kiri.runtime` | Optional | User enables Kiri integration |
| `kiri.containers` | Optional | Create/manage containers |
| `kiri.images` | Optional | Pull/manage images |
| `kiri.root` | Root-only | Required for full features |

#### 5.4 User Experience Flow

1. **Discovery**: User sees Kiri option in dashboard modules page
2. **Check**: System runs compatibility checks (documented in 03_)
3. **Opt-in**: User explicitly enables Kiri integration
4. **Setup**: Dashboard guides through initial configuration:
   - Allowed registries selection
   - Resource default limits
   - API authentication setup
5. **Verification**: Health check confirms Kiri operational
6. **Usage**: User manages containers via dashboard
7. **Opt-out**: User disables Kiri; daemon stops, cleanup performed

#### 5.5 Error Handling and Fallbacks

- **Kiri not available**: Dashboard shows "Kiri integration not available on this device" message
- **Daemon crash**: Automatic restart with backoff; fall back to Alpine `apk` packages
- **Auth failure**: Request rejected with 401; user re-authenticates via dashboard
- **Network error**: Graceful degradation — show last-known state, retry later
- **Image pull failure**: Show error details; continue with existing container if running

### 6. Compliance with Homedroid Security Principles

| Principle | Status | Implementation |
|-----------|--------|----------------|
| **No telemetry** | Preserve | Kiri must not send user data anywhere |
| **SSH public-key only** | Preserve | Kiri auth separate from SSH |
| **Dashboard password** | Extend | Kiri API uses same dashboard auth |
| **Rate limiting** | Preserve | Apply to Kiri API endpoints |
| **PIN/biometric lock** | Preserve | Kiri opt-in separate from UI lock |
| **MCP token protection** | Extend | Kiri could use similar mechanism |
| **No privileged APIs to LAN/Internet** | Enforce | Kiri socket local-only |
| **Secrets not in source** | Enforce | Kiri credentials user-configured |
| **Audit logging** | Add | Kiri operations logged |
| **Backup/restore** | Add | Kiri state documented |

### 7. Known Security Limitations

1. **LAN exposure**: Dashboard and Kiri API accessible on LAN IP; not Internet-facing by default, but user must understand this
2. **No encrypted transport between phone and Kiri**: Unix socket provides local only; if network needed, TLS must be implemented
3. **Image trust**: User must trust registries they add; no built-in image signing verification beyond Docker API
4. **Container escape risk**: Any container runtime has theoretical escape vectors; Kiri's specific surface reduced by local-only access
5. **Root mode risks**: If user enables root-enabled mode, full container privileges apply; clearly documented
6. **Background execution**: Kiri daemon lifespan tied to Foreground Service; Android may kill if memory pressure

---
*Security analysis based on Homedroid's existing model and Kiri's documented architecture. Current as of 7 December 2026.*