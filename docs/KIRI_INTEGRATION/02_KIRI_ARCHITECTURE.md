# 02_KIRI_ARCHITECTURE.md

## Kiri Container Runtime — Technical Investigation

### Official Repository and Project Identity

- **Repository**: `kiri-ngrok-alternative/kiri` (GitHub)
- **Description**: "A small, fast container runtime for macOS, Windows and Linux"
- **Primary programming language**: Rust
- **Project focus**: Container runtime that speaks the Docker Engine API

### Core Technical Characteristics

#### Architecture and Design

1. **Daemon-based design**: Kiri operates as a persistent daemon process that manages container lifecycle
2. **Docker Engine API compatibility**: The kiri daemon implements the Docker Remote API, ensuring compatibility with:
   - `docker` CLI
   - `docker compose`
   - `docker buildx`
3. **Namespace and cgroup management**: Containers created via `clone3` system call into Linux namespaces and cgroups
4. **No runc dependency**: Unlike Docker, kiri does NOT use runc as a shim; it directly uses kernel features
5. **Custom minimal kernel**: References a "custom 10 MB kernel" — likely a minimal embedded kernel, not general-purpose

#### Runtime Specifications

| Specification | Value |
|--------------|-------|
| **Memory footprint** | ~15 MB while sleeping after 60 seconds idle |
| **Wake time** | ~0.15 seconds from idle to responding |
| **Supported OS** | macOS 14+ (Apple silicon or Intel), Windows 10/11 with WSL 2, Linux (Ubuntu, Fedora, etc.) |
| **Installation requirements** | macOS 14+, Windows 10/11+Wsl2, Linux with compatible kernel |
| **CLI compatibility** | docker, docker compose, docker buildx |
| **API compatibility** | Docker Engine API v1.25+ |

#### Technical Implementation

1. **Container creation**: Uses `clone3` system call to create processes in Linux namespaces
2. **cgroup management**: Assigns processes to cgroups for resource limiting
3. **No runc/shim**: Bypasses the standard Docker runc binary entirely
4. **Custom namespace setup**: Direct kernel interaction for network, mount, PID namespaces
5. **Storage driver**: Likely uses simple overlay or direct filesystem operations

### Android Compatibility Analysis

#### Why Kiri May NOT Run natively on Android

1. **Systemd dependency**: Kiri daemon likely expects systemd-like process supervision
   - Android uses its own init system, not systemd
   - Foreground Service could potentially substitute, but architecture mismatch

2. **Clone3 system call**: 
   - Kiri requires `clone3` for container creation
   - Android kernel may support clone3, but availability depends on device
   - Older Android versions may lack this syscall

3. **Namespace requirements**:
   - PID namespaces, mount namespaces, network namespaces
   - Android application UID restrictions limit namespace creation
   - SELinux enforcement varies by device/ROM

4. **No native Docker daemon on Android**:
   - Homedroid already uses PRoot + Alpine as its container approach
   - Kiri would compete with existing architecture
   - PRoot already provides namespace emulation

5. **Storage and filesystem**:
   - Kiri expects standard Linux filesystem layout
   - Android has partitioned filesystem (separate /data, /system, etc.)
   - Media mtp/blobs handling differs

6. **Daemon supervision**:
   - Kiri daemon needs persistent background process
   - Android Foreground Service has restrictions
   - Background execution limits on modern Android

#### Potential Integration Strategies

##### Strategy A: Kiri as Replacement for PRoot
- **Approach**: Replace Homedroid's PRoot+Alpine with Kiri daemon
- **Pros**: Docker API compatibility, smaller footprint potentially
- **Cons**: 
  - Would need to rewrite Homedroid's service execution model
  - Loss of existing Alpine package management (`apk`)
  - PRoot-specific features (faked /proc, bind mounts from Android) would be lost
  - Android native service lifecycle mismatch

##### Strategy B: Kiri Running Inside PRoot
- **Approach**: Run kiri daemon inside the existing PRoot Alpine environment
- **Pros**:
  - Preserves existing Homedroid architecture
  - Adds Docker API compatibility on top of PRoot
  - No need to modify Android-level operations
- **Cons**:
  - Double layer of virtualization (PRoot + Kiri daemon)
  - Performance overhead from two emulation layers
  - Kiri may not function correctly nested inside PRoot
  - Storage path conflicts likely

##### Strategy C: Kiri CLI Only (No Daemon)
- **Approach**: Use kiri as a one-shot container creator without persistent daemon
- **Pros**:
  - Could invoke for specific container operations
  - No persistent daemon needed
- **Cons**:
  - Kiri's value proposition is the persistent daemon + API
  - Without daemon, loses most functionality
  - Still faces namespace/cgroup limitations

##### Strategy D: Native Android Port (Not Recommended)
- **Approach**: Port kiri to Android's native execution model
- **Pros**: Full compatibility if successful
- **Cons**:
  - Extremely complex: Android Linux != desktop Linux
  - SELinux, SEAndroid, UID restrictions
  - Requires root or system-level modifications
  - Not the stated mission objective

### Kiri Feature Set (from Investigation)

#### Mandatory/Built-in Features
1. **Docker Engine API** - Full compatibility for docker CLI
2. **Container lifecycle** - Create, start, stop, remove containers
3. **Namespaces** - PID, mount, network, IPC namespaces
4. **Cgroups** - Resource limiting and accounting
5. **clone3** - System call for container process creation
6. **Docker Compose** - Basic compose file support
7. **Buildx** - Multi-architecture image building

#### Optional/Feature Dependent
1. **OverlayFS** - Filesystem layering for container layers
2. **Seccomp** - System call filtering
3. **Privileged mode** - Full container privileges (requires root)
4. **GPU acceleration** - NVIDIA/AMD GPU support
5. **Remote API** - TCP socket listener for daemon access
6. **TLS authentication** - Certificate-based API security

### Comparison: Kiri vs Homedroid Current Approach

| Aspect | Kiri | Homedroid Current |
|--------|------|-------------------|
| **Language** | Rust | Kotlin + shell scripts |
| **Runtime** | Native binary | PRoot + Alpine Linux |
| **Docker API** | Yes (primary feature) | No (custom Alpine apk) |
| **Container exec** | clone3 + namespaces | proot bind mounts |
| **Memory footprint** | ~15 MB idle | ~75 MB Homedroid + per-app |
| **Wake time** | ~0.15 s | Instant (service already running) |
| **OS support** | macOS 14+, Win10+WSL2, Linux | Android 9+ with PRoot |
| **Package mgmt** | Not specified | Alpine apk |
| **Filesystem** | OverlayFS likely | Bind mounts from Android |
| **Namespace model** | Kernel namespaces | PR ptrace-based emulation |
| **Daemon model** | Persistent daemon | Foreground Service + Supervisor |

### Key Technical Blockers for Android Integration

1. **clone3 availability**: Unknown if arbitrary Android device's kernel has clone3 enabled and accessible to non-root processes

2. **SELinux/SEAndroid**: Android's mandatory access control may block namespace creation and cgroup manipulation

3. **UID restrictions**: Android apps run as specific UIDs; creating namespaces typically requires root or CAP_SYS_ADMIN

4. **No systemd**: Kiri daemon likely expects systemd process tracking; Android uses different mechanisms

5. **Storage model mismatch**: Kiri expects standard Linux filesystem; Android has partitioned storage

6. ** competing with PRoot**: Homedroid's existing PRoot+Alpine workflow is deeply integrated; replacing it risks breaking 25+ services

### Recommended Approach for Homedroid

Given the technical blockers, the recommended integration approach is:

**Strategy B (modified): Run Kiri Inside PRoot as Optional Enhancement**

1. **Keep existing PRoot+Alpine foundation**: Do not replace the working container system
2. **Add Kiri as supplementary daemon**: Run kiri as an additional process inside the existing Alpine environment
3. **Expose Docker API locally**: Provide Docker-compatible API endpoints for apps that request them
4. **Optional module integration**: Allow individual apps to opt into Kiri-managed containers
5. **Fallback preservation**: If Kiri fails or is unavailable, apps continue using Alpine `apk` packages

This approach:
- Preserves all existing 25+ services
- Adds Docker API compatibility where desired
- Minimizes risk of breaking existing installations
- Allows gradual adoption by users
- Documents limitations clearly

---
*Investigation based on GitHub repository kiri-ngrok-alternative/kiri. Current as of 7 December 2026.*