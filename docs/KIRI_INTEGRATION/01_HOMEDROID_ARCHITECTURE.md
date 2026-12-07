# 01_HOMEDROID_ARCHITECTURE.md

## Homedroid Application Architecture

### Overview
Homedroid is an Android application that transforms an Android phone into a self-hosted home server. It runs a foreground service (`ServerService`) that supervises all backend processes, provides a web dashboard, and integrates with various services.

### Core Components

#### 1. **ServerService** (`app/src/main/java/dev/homedroid/ServerService.kt`)
- **Role**: Foreground Android Service that owns the Supervisor and manages all lifecycle events
- **Key responsibilities**:
  - Holds partial and WiFi wake locks to keep CPU/radio alive with screen off
  - Starts/stops the `Supervisor` daemon
  - Handles app install/uninstall/update operations via Alpine Linux under PRoot
  - Manages Minecraft Paper version switching
  - Coordinates cluster phone operations (move apps between phones)
  - Runs auto-deploy checks on fixed intervals
- **Architecture**: Single-threaded executor for job queue, scheduled executors for auto-deploy and status widgets
- **Lifecycle**: `onCreate()` → startsSupervisor → starts dashboard → periodic tasks → `onDestroy()` → cleanup

#### 2. **Supervisor** (referenced in ServerService, not directly seen in source)
- Manages daemon processes for each service
- Handles start/stop/restart of individual services
- Coordinates with Alpine/Linux under PRoot

#### 3. **Alpine** (`app/src/main/java/dev/homedroid/Alpine.kt`)
- **Role**: Provides Alpine Linux userland via PRoot
- **Key capabilities**:
  - Downloads and installs Alpine minirootfs (ARM64, armv7, x86_64)
  - Manages proot execution with namespace isolation
  - Handles seccomp detection and configuration
  - Provides faked /proc and /meminfo for Alpine processes
  - Writes media-stack.sh for media automation apps
  - Manages FFmpeg shim for Jellyfin hardware encoding
  - Supports package management via `apk` (Alpine packages)
  - Mounts Android system directories (/system, /apex, etc.) into Alpine
- **Architecture**: 
  - Version 3.24.2
  - Branch 3.24
  - Uses `proot` for filesystem virtualization
  - Emulates ARM64/x86_64 environments on different phone CPUs
  - Handles TLS trust repair for Alpine packages

#### 4. **Dashboard** (`app/src/main/java/dev/homedroid/Dashboard.kt`)
- **Role**: Web server and JSON API running inside ServerService
- **Key features**:
  - Serves the bundled `dashboard.html` single-page UI
  - Provides REST API endpoints for module management
  - Handles authentication via dashboard password
  - Manages cluster operations between paired phones
  - Routes requests to appropriate handlers (modules, services, deploys, etc.)
  - Supports MCP (Model-Context-Protocol) assistant tools
  - Provides status, modules, services, deploys endpoints
- **Architecture**:
  - Bundled HTML/JS/CSS assets
  - Gzipped page with ETag-based caching
  - JSON API for all dashboard operations
  - Firewall rules for access control
  - Cluster peer-to-peer communication
  - Tailscale integration for remote access

#### 5. **Apps** (`app/src/main/java/dev/homedroid/Apps.kt`)
- **Role**: Parses and manages app definitions from `assets/apps.json`
- **Key capabilities**:
  - Defines installed apps from JSON catalog
  - Manages app installation via Alpine `apk add`
  - Handles app updates and uninstalls
  - Manages service definitions within apps
  - Supports multiple update strategies: apk, oci, stamp, pypi, manual
- **Architecture**:
  - Reads `apps.json` containing ~20 app definitions
  - Each app has: id, name, description, port, size, install script, uninstall script
  - Services defined per app with image, run command, args, env, binds
  - Update kinds: apk (Android packages), oci (container images), stamp (pinned binaries), pypi (Python), manual

#### 6. **Oci** (`app/src/main/java/dev/homedroid/Oci.kt`)
- **Role**: Container image puller without a full Docker daemon
- **Key capabilities**:
  - Pulls OCI/Docker images from registries (Docker Hub, ghcr.io, etc.)
  - Streams layers through gunzip into Tar with whiteouts
  - Verifies layer digests
  - Writes `.homedroid-image.json` (image config) and `.homedroid-image-meta.json` (metadata)
  - Supports architecture-specific pulls (arm64, arm, amd64)
  - Does NOT run containers - only pulls and unpacks images
- **Architecture**:
  - Uses HTTP to Docker registry API v2
  - Supports manifest inspection and layer pulling
  - Integrates with Alpine for subsequent container execution
  - Does not require Docker Engine

#### 7. **Services** (`app/src/main/java/dev/homedroid/Services.kt`)
- **Role**: Builds service specifications for daemon execution
- **Key capabilities**:
  - Creates `Spec` objects for each service to run
  - Handles binds (host-to-guest path mapping)
  - Manages environment variables including {{secret}} substitution
  - Constructs Alpine command lines with proot
  - Supports sysvipc emulation (needed by PostgreSQL)
  - Manages storage directory bindings (@storage, @data/)
- **Architecture**:
  - Each service gets a unique `Spec(name, command, env, workdir)`
  - Binds map host paths to container guest paths
  - Supports "@storage" and "@data/" prefixes for path resolution
  - Integrates with Alpine's command construction

#### 8. **Config** (`app/src/main/java/dev/homedroid/Config.kt`)
- **Role**: Application configuration management
- **Key settings**:
  - SSH enabled/web enabled/tunnel/tailscale
  - Dashboard password and port configuration
  - Port validation and conflict detection
  - Autostart preferences
  - DNS configuration
- **Architecture**:
  - Stored and loaded from app context
  - Validates port availability before changing
  - Integrates with Alpine refresh on DNS changes

#### 9. **Cluster** (referenced across multiple files)
- **Role**: Multi-phone cluster coordination
- **Key capabilities**:
  - Paired phones can share services and move apps
  - Mutual TLS on port 8801
  - Cluster state replication
  - App migration between phones
- **Architecture**:
  - Each phone has a unique ID and name
  - Cluster state exchanged via JSON over TLS
  - Move operations involve stopping on source, copying data, starting on target

### Native Android Services

| Service | Port | Description |
|---------|------|-------------|
| Dashboard | 8800 | Web UI and API |
| SSH & SFTP | 8022 | Shell and file transfer |
| Caddy | 8080 | Web hosting for ~/www |
| Jellyfin | 8096 | Media streaming with hardware encoding |
| qBittorrent | 8081 | Torrent client |
| aria2 | 6800 | Lightweight torrent client |
| Prowlarr | 9696 | Torrent indexer manager |
| Cloudflare solver | 8191 | FlareSolverr-compatible |
| Home Assistant | 8123 | Home automation |
| Immich | 2283 | Photo/video backup |
| AdGuard Home | 3000/1053 | DNS filtering/blocking |
| Mosquitto | 18830 | MQTT broker |
| Mail (Stalwart) | 8825 | Email server |
| Syncthing | 8384 | Peer-to-peer sync |
| Vaultwarden | 8000 | Bitwarden password manager |
| filex | 5212 | File sharing/WebDAV |
| Minecraft (Paper) | 25565 | Minecraft server |
| Wake on LAN | 8800 | Magic packet sender |
| Wi-Fi repeater | 8282-8284 | Wi-Fi Direct network |
| Tailscale | Service-dependent | Private network |
| Cloudflare Tunnel | Service-dependent | Remote publish |

### PRoot + Alpine Linux Environment

Homedroid uses **PRoot** to run Alpine Linux as a userspace filesystem emulator. Key points:

- **No root required**: PRoot runs as the current Android user
- **Bionic libc**: Alpine programs run inside PRoot, but Android's native MediaCodec FFmpeg runs outside
- **Overlay filesystem**: PRoot uses bind mounts to present Android directories into Alpine
- **Package management**: `apk` (Alpine's package manager) installs packages inside the PRoot environment
- **Storage**: App data stored in `appdata/<id>/` under the phone's internal storage
- **Images**: Container images pulled via Oci.kt and unpacked into `images/<app-id>-<key>/`
- **Limitations**:
  - proot fakes hard links (hence `UV_LINK_MODE=copy` for uv/pip)
  - seccomp mode limited; clone(2) available but fork(2) restricted on some ABIs
  - No actual kernel namespaces - proot uses ptrace-based namespace simulation
  - System calls translated through ptrace, adding overhead
  - Not all Linux features available (e.g., sysvipc needs emulation)

### Web Dashboard Architecture

The dashboard is a **single-page application** embedded inside the APK:

- **Assets**: `app/src/main/assets/dashboard.html` + vendor files
- **Server**: Java/Kt-based HTTP server running inside ServerService
- **API**: RESTful JSON endpoints under `/api/*`
- **Authentication**: Dashboard password via cookie or Bearer token
- **Gzip compression**: Page served gzipped when client accepts it
- **ETag**: Last update time of the package for caching
- **Modular**: Dashboard routes to specialized handlers (modules, services, deploys, cluster, etc.)
- **Cluster support**: Peer-to-peer between paired Homedroid phones

### Update Mechanisms

1. **APK updates**: `apk update && apk upgrade --no-cache` via Alpine
2. **OCI images**: Pull via Oci.kt Docker registry API
3. **Stamp files**: SHA-256 checked pinned binaries (media-stack, etc.)
4. **PyPI**: Python packages with `uv` and `UV_LINK_MODE=copy`
5. **Manual**: Explicit escape hatch, reports "unknown"

### Storage Paths

| Path | Purpose |
|------|---------|
| `apps/<id>/` | Installed app marker |
| `appdata/<id>/` | Persistent data outside Alpine |
| `images/<id>-<key>/` | Pulled container images |
| `alpine/` | PRoot rootfs |
| `.homedroid/` | Alpine config and faked /proc |
| `/media` | Shared media library (Jellyfin, qBittorrent, etc.) |
| `/sync` | Syncthing synced folders |
| `/srv/<app>/` | Service-specific data (Minecraft, filex, etc.) |

### Security Model

- **No telemetry**: Homedroid sends nothing about the user
- **SSH**: Public-key only authentication
- **Dashboard**: Generated password, HttpOnly/SameSite sessions, rate-limited attempts
- **MCP**: Separate token, off by default, write access requires approval
- **Desktop**: Plain HTTP to phone, Tailscale for remote, command execution requires local opt-in
- **Port binding**: Apps below port 1024 restricted (AdGuard Home uses 1053, not 53)
- **App sandbox**: Other Android apps can reach localhost
- **Foreground service**: Keeps CPU/radio alive; Android may kill background services

### Build System

- **Gradle**: Kotlin DSL (`build.gradle.kts`)
- **Native builds**: `tools/dev.sh` → `native/build-all.sh`
- **Requirements**: JDK 17+, Go 1.23+, Android SDK with NDK r27+
- **Cross-compilation**: Native build scripts accept ABI arguments (`native/build-ffmpeg.sh arm64-v8a`)
- **CI**: GitHub Actions for building and releasing APKs and desktop binaries
- **Testing**: `./gradlew testDebugUnitTest`, `node --test tests/*.test.cjs`, `cargo test`

### Currently Installed/Supported Services

The Homedroid dashboard currently supports ~25+ services including:
- Home Assistant, ESPHome (via MQTT)
- Jellyfin, Immich (media)
- qBittorrent, aria2 (torrents)
- Prowlarr, Radarr, Sonarr, Jellysearr (media automation)
- AdGuard Home (DNS blocking)
- Mosquitto (MQTT)
- Mail (Stalwart)
- Syncthing (file sync)
- Vaultwarden (password manager)
- Minecraft (Paper)
- filex (file sharing)
- Tailscale, Cloudflare Tunnel (remote access)
- Wi-Fi repeater, Wake on LAN
- IPCam, AI (llama.cpp), Databases

### Key Dependencies

- **Android SDK**: Minimum API 28 (Android 9)
- **Alpine Linux 3.24**: Via PRoot
- **proot**: Filesystem virtualization
- **Caddy**: Web server (Rust)
- **Jellyfin**: Media with MediaCodec hardware encoding
- **Cargo**: For desktop companion (Rust)
- **Git**: For deployment from repositories

---
*This document provides the baseline architectural understanding of Homedroid. All information derived from code inspection as of 7 December 2026.*