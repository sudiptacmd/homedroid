# 08_KNOWN_LIMITATIONS.md

## Kiri Integration — Known Limitations and Technical Blockers

### Overview

This document documents all known limitations of Kiri integration into Homedroid. Each limitation is categorized by severity and accompanied by documented workarounds or clarifications. Nothing is faked or claimed to work when it does not.

### 1. Kernel and System Call Limitations

| Limitation | Severity | Description | Workaround |
|------------|----------|-------------|------------|
| **clone3 availability** | **BLOCKER** | Kiri requires `clone3` syscall for container process creation. Android kernel support varies by device/version. Non-standard kernels may lack it entirely. | Report device kernel version; on devices without clone3, Kiri operates in "user-namespace-only" mode with severe limitations, or is unavailable. |
| **User namespace restrictions** | **BLOCKER** | Creating user namespaces requires UID range checks and SELinux policy approval. Regular Android apps cannot create user namespaces. | Kiri runs in default namespace mode only — no process isolation beyond what the kernel provides natively. Container isolation reduced to basic OS-level separation. |
| **PID namespace creation** | **HIGH** | Kiri expects to create PID namespaces to isolate container processes. Android apps cannot create PID namespaces without CAP_SYS_ADMIN. | Container processes share PID namespace with host; no process isolation. Visible process list includes container processes alongside host processes. |
| **Mount namespace creation** | **HIGH** | Kiri needs mount namespaces for overlay filesystem and bind mounts. Android restricts mount syscalls to root or specific UIDs. | No overlayFS support. Bind mounts limited to explicit, pre-configured paths. No dynamic filesystem creation inside containers. |
| **Network namespace creation** | **HIGH** | Kiri uses network namespaces for container networking (docker bridge, custom networks). Android blocks network namespace creation for non-root apps. | Containers share host's network stack. Port mapping via `-p` flags may work if daemon supports it, but custom networks not possible. |
| **Cgroup v2 write access** | **MODERATE** | Kiri assigns processes to cgroups for resource limiting. Android's cgroup layout is phone-specific and often read-only for apps. | Resource limits (CPU, memory) may not be enforced. Report actual cgroup availability per device. |
| **OverlayFS support** | **BLOCKER** | Kiri expects overlayFS for container layering (image layers, writable container fs). Android's partition layout (separate /system, /data, /vendor) makes overlayFS unavailable to apps. | No layered container images. Container writable layer not supported. Images pulled but extracted to flat directory. |
| **Seccomp support** | **MODERATE** | Kiri may use seccomp for syscall filtering. Android's seccomp policy varies; some ABIs (x86_64, armv7) have restrictions. | Seccomp profile may be limited or disabled. Container may have broader syscall access than expected. |

### 2. Android-Specific Limitations

| Limitation | Severity | Description | Workaround |
|------------|----------|-------------|------------|
| **No systemd** | **BLOCKER** | Kiri daemon expects systemd for process supervision. Android uses Foreground Service + custom supervisor. | Kiri daemon started as Android Foreground Service instead of systemd. Feature parity reduced — no systemd units, timers, or socket activation. |
| **UID restrictions** | **BLOCKER** | Android apps run as separate UIDs; namespace creation typically requires root or CAP_SYS_ADMIN. | Kiri operates within app's UID. No namespace creation. Container isolation limited to what kernel provides without namespaces. |
| **Binder IPC** | **LOW** | Android's core comms mechanism; not relevant to container runtime but affects integration. | No impact on Kiri functionality; documented for completeness. |
| **Background execution limits** | **MODERATE** | Android may kill foreground services under memory pressure. Kiri daemon lifespan tied to service. | Daemon restart with exponential backoff. User notification if daemon stops. Configurable restart policy. |
| **Fileystem partition layout** | **BLOCKER** | Android has `/system`, `/vendor`, `/product`, `/data` partitions. Kiri expects single-root filesystem. | Container rootfs limited to `/data` subdirectory. No access to `/system`, `/vendor`, `/product`. Storage paths explicitly configured. |
| **No root by default** | **BLOCKER** (for full features) | Kiri's full feature set requires CAP_SYS_ADMIN and namespace creation. | **Optional mode**: Users with root can enable "Kiri (Root)" in settings. Unrooted devices get limited feature set with clear labeling. |
| **Battery impact** | **LOW-MODERATE** | Kiri daemon running continuously consumes battery. | Daemon can be paused/disabled by user. Default: Kiri off until user enables. |
| **Memory overhead** | **LOW** | Running Kiri daemon + existing PRoot + Alpine adds memory usage. | Typical additional: 15-50 MB depending on device. Configurable limits. |

### 3. Feature Limitations (What Kiri Cannot Do on Standard Android)

| Feature | Status | Description |
|---------|--------|-------------|
| **Docker Compose full support** | ❌ NOT IMPLEMENTED | Kiri's compose support verified on desktop Linux only. On Android: only basic compose file parsing; `deploy.replicas`, advanced networking, GPU not supported. |
| **Privileged containers** | ❌ NOT IMPLEMENTED | Requires CAP_SYS_ADMIN and kernel capabilities unavailable to apps. | Explicitly disabled. Attempting privileged mode returns error. |
| **Custom bridge networks** | ❌ NOT IMPLEMENTED | Requires network namespace creation. | Containers use host network stack; port mapping only. |
| **GPU/accelerator support** | ❌ NOT IMPLEMENTED | Requires device-specific kernel modules and syscalls. | Container runs without GPU acceleration. Software-only. |
| **Secret management (swarm mode)** | ❌ NOT IMPLEMENTED | Requires overlay networking and elevated privileges. | Not applicable — single-host container only. |
| **Remote API (TCP listener)** | ❌ NOT IMPLEMENTED | Kiri daemon typically listens on TCP socket. | Local-only Unix socket or 127.0.0.1:9000. No network binding. |
| **Image building (buildx)** | ❌ NOT IMPLEMENTED | Requires Docker build engine with Linux filesystem access. | Images can only be pulled, not built on device. |
| **Volume driver support** | ❌ NOT IMPLEMENTED | Requires container runtime extensions. | Bind mounts only; no custom volume drivers. |
| **User namespace delegation** | ❌ NOT IMPLEMENTED | Allows containers to run as different UID. | Not available on Android without root. |
| **cgroup mediated access (CMA)** | ❌ NOT IMPLEMENTED | For shared GPU/accelerator resources. | Not applicable — no GPU support. |

### 4. Operational Limitations

| Limitation | Severity | Description |
|------------|----------|-------------|
| **Image tag `:latest`** | **HIGH** (recommended avoid) | Using `:latest` tags in production is discouraged. | Dashboard warns user; pins images to digests or specific tags. |
| **Container restart policy** | **MODERATE** | Kiri default restart policy may not suit all use cases. | Configurable via dashboard; defaults to "no" (manual restart). |
| **Timeout defaults** | **LOW** | Container exec timeouts, pull timeouts have defaults. | User-configurable via Kiri settings page. |
| **Log retention** | **LOW** | Container logs may be lost on daemon restart. | Configurable retention; recommended external logging for important data. |
| **Concurrent containers** | **MODERATE** | Number of simultaneous containers limited by cgroup/memory. | Dashboard shows resource usage; limits configurable. |
| **Image digest verification** | **MODERATE** | Not all registries provide digests; some images may lack verification. | Dashboard verifies when available; warns when digest not obtainable. |
| **Cross-device containers** | ❌ NOT POSSIBLE | Containers tied to device's Alpine/PRoot environment. | Move container to different phone not supported. |

### 5. User Experience Limitations

| Limitation | Description |
|------------|-------------|
| **No "one-click" setup** | Kiri integration requires multiple steps: compatibility check, opt-in, configuration, verification. |
| **Limited Docker API** | Only subset of Docker Engine API endpoints implemented. Full `docker` CLI compatibility not guaranteed. |
| **Image selection restricted** | User can only pull from allowed registries (configurable whitelist). Cannot add arbitrary registries without config change. |
| **Container names must be valid** | Names must conform to Docker naming conventions (alphanumeric, dashes, underscores, max 128 chars). |
| **Port conflicts must be resolved manually** | If desired port is in use, user must choose different port or stop conflicting service. |
| **No GUI for advanced config** | Basic settings via dashboard; advanced knobs (cgroup paths, seccomp profiles) not exposed UI. |
| **Upgrade path from "off" to "on"** | First-time enablement runs compatibility checks; may show "unsupported" message if device incompatible. |

### 6. Integration-Specific Limitations

| Limitation | Description |
|------------|-------------|
| **Does not replace PRoot** | Kiri runs as optional addition; existing PRoot+Alpine services continue uninterrupted. |
| **Does not support all 25+ services** | Some services may conflict with Kiri's resource requirements or namespace needs. |
| **Dashboard reflects real status only** | When Kiri unavailable, dashboard shows "Kiri not available" — does not fake RUNNING status. |
| **Backward compatible** | All changes opt-in; existing installations unchanged until user enables Kiri. |
| **Clear documentation required** | All limitations clearly communicated in UI and documentation; user makes informed decision. |

### 7. When Kiri IS Available (Specific Conditions)

Kiri may provide limited functionality when ALL of the following are true:

- [ ] Device ARM664 (AArch64) architecture — most modern phones
- [ ] Android kernel version 4.14+ (recommended 5.4+)
- [ ] `clone3` syscall available and accessible (check `/proc/sys/kernel/clones` or runtime test)
- [ ] Cgroup v2 filesystem readable at `/sys/fs/cgroup/`
- [ ] SELinux policy allows the required syscalls (varies by ROM)
- [ ] User explicitly enables Kiri integration via dashboard
- [ ] Sufficient memory available (>= 512 MB free RAM recommended)
- [ ] Device remains powered (not in aggressive power save)

**If any condition is false**, Kiri operates in degraded mode or is unavailable. User shown appropriate message.

### 8. Deferred / Future Considerations

These limitations may be addressed in future versions:

1. **AVF (Android Virtualization Framework)**: If device supports hardware VM, Kiri could run in lightweight VM — significant research required.
2. **Kernel module for clone3 emulation**: hypothetical; would require system-level modification.
3. **SELinux policy updates**: ROM-specific; would need per-device testing.
4. **Binder-based daemon communication**: alternative to Unix socket; may work within Android restrictions.
5. **Graceful degradation scripts**: automatic feature disabling when capability unavailable.

---
*All limitations documented based on technical investigation as of 7 December 2026. No feature is claimed to work when it does not. User always informed of actual capabilities.*