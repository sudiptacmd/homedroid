# 03_ANDROID_COMPATIBILITY.md

## Android Kernel and Runtime Compatibility Analysis for Kiri

### Executive Summary

**Kiri cannot run natively on standard Android devices without significant modifications.** The technical blockers are fundamental to Android's security model and kernel design. This document documents the specific capabilities, restrictions, and a compatibility matrix for informed decision-making.

### 5.1 Kernel Capabilities — Compatibility Matrix

| Capability | Kernel Support | App Access | Kiri Requirement | Result |
|------------|---------------|------------|------------------|--------|
| **ARM64 (AArch64)** | Yes, all modern Android devices | Yes, native instruction set | Required | **SUPPORTED** |
| **clone3 system call** | Varies by kernel version | Restricted — depends on UID and SELinux | Required for container creation | **RESTRICTED** |
| **User namespaces** | Configurable (CONFIG_USER_NS) | Restricted — limited by UID ranges | Container isolation | **RESTRICTED** |
| **PID namespaces** | CONFIG_PID_NS | Restricted — requires CAP_SYS_ADMIN | Container process isolation | **RESTRICTED** |
| **Mount namespaces** | CONFIG_MOUNT_NS | Restricted — chmod/mknod limited | Container filesystem | **RESTRICTED** |
| **Network namespaces** | CONFIG_NET | Restricted — port binding limitations | Container networking | **RESTRICTED** |
| **Cgroups v1/v2** | Most Android kernels | Restricted — cgroup filesystem access | Process resource limiting | **RESTRICTED** |
| **OverlayFS** | Configurable (CONFIG_OVERLAY_FS) | Typically no — Android partition layout | Container layering | **UNSUPPORTED** |
| **Seccomp** | CONFIG_SECCOMP | Mixed — some filters allowed, some blocked | Syscall filtering | **VARIABLE** |
| **KVM / hardware virt** | Some devices (Intel AMX, etc.) | No — not accessible to apps | VM-based execution | **NOT TESTED/UNLIKELY** |
| **Android UID restrictions** | Always active | **Cannot create namespaces** as non-root | Namespace creation | **BLOCKER** |

### Critical Analysis

#### kernel feature ≠ app-accessible feature

The existence of a kernel configuration option does **not** prove that an ordinary Android application can access it. Two distinct barriers exist:

1. **Configuration**: Kernel must have feature enabled (`make defconfig` choices)
2. **Permission**: App must have capability to use the feature

On Android, **permission is the primary blocker**. Even if the kernel supports clone3, user namespaces, etc., Android applications cannot typically:

- Create new user namespaces (protected by `secmark` and UID checks)
- Manipulate cgroups outside their assigned scope
- Create network namespaces without special permissions
- Mount filesystems outside `/data` sandbox

#### Android's Security Model vs Kiri's Requirements

| Android Security Feature | Kiri Requirement | Conflict |
|-------------------------|------------------|----------|
| **UID-based isolation** | Each app runs as separate UID | Kiri needs unified namespace view |
| **SELinux/SEAndroid** | Enforces mandatory access controls | Kiri needs broad filesystem/node access |
| **No CAP_SYS_ADMIN for apps** | Requires CAP_SYS_ADMIN for namespaces/cgroups | App cannot obtain this capability |
| **Filesystem boundaries** | `/`, `/dev`, `/proc`, `/sys` access | Android partitions `/system`, `/vendor`, `/product` separate |
| **Background process limits** | Daemon needs persistent background process | Foreground Service required; limitations apply |
| **Binder IPC** | Android core comms mechanism | Not relevant to container runtime |
| **File-based restriction** | `chmod`, `mknod`, `mount` syscalls | Restricted to app's own data partition |

### 5.2 Runtime Compatibility Decision

After analyzing the technical constraints, three strategies were evaluated:

#### Strategy A: Native Kiri Daemon on Android
- **Feasibility**: ❌ **Not viable** for standard Android applications
- **Reasons**:
  - Requires `clone3` + user namespaces + cgroups — all restricted by Android UID model
  - SELinux policies would block most container operations
  - No CAP_SYS_ADMIN available to regular apps
  - Would require framework-level modifications, not app-level
  - Kernel version dependency: only newer Android versions may support needed features
- **Risk**: High — attempting this would break Android security model

#### Strategy B: Linux Virtual Machine via AVF
- **Feasibility**: ⚠️ **Conditionally possible but device-dependent**
- **Assessment**:
  - Android Virtualization Framework (AVF) available on some newer devices
  - Would need ARM64 Linux VM with systemd + kiri daemon
  - Memory/CPU/storage overhead significant on phones
  - Startup time: VM boot + kiri daemon startup
  - Battery impact: VM keeps CPU running
  - Device compatibility: Not available on most phones
- **Resource estimates**:
  - Minimum: 512 MB RAM for minimal VM
  - Recommended: 2+ GB RAM for comfortable operation
  - Storage: 2+ GB for VM image + containers
  - CPU: 2+ cores for decent performance
- **Verdict**: Only for high-end devices with AVF support; not general-purpose

#### Strategy C: Root-Enabled Execution (Optional Advanced Mode)
- **Feasibility**: 🟡 **Possible on rooted devices only**
- **Assessment**:
  - Root provides CAP_SYS_ADMIN and namespace creation
  - SELinux can be permissive or disabled
  - cgroup access becomes available
  - Still need to manage Android-specific concerns
- **Security implications**:
  - Void's warranty, security risks
  - User must explicitly opt-in
  - Clearly document differences from unrooted mode
- **Verdict**: Advanced mode only, clearly documented as "optional"

### 5.3 Architecture Decision Record

**Recommendation**: **None of the above strategies works for general-purpose Kiri integration on unrooted Android devices.**

**Decision**: Pursue **Strategy C (Root-enabled as optional advanced mode)** only, while preserving full functionality on unrooted devices using the existing PRoot+Alpine approach.

**Rationale**:
1. Standard Android apps cannot create the namespaces and cgroups that kiri requires
2. The technical blockers are fundamental to Android's security model, not temporary limitations
3. Rooted devices represent a small minority of Homedroid's user base
4. Preserving the existing PRoot+Alpine workflow protects 25+ existing services
5. Any Kiri integration would be optional and clearly marked as "advanced/root required"

**Architecture Decision Record (ADR) summary**:
- **Status**: Rejected native integration; root mode as optional add-on
- **Context**: Homedroid must work on Android 9+ without root
- **Decision**: Do not attempt native Kiri daemon; offer root-enabled optional mode only
- **Consequences**: Kiri container management not available on standard devices; users with root can opt-in
- **Alternatives**: Existing PRoot+Alpine continues to work; Kiri adds Docker API compatibility only for rooted devices

---
*Compatibility analysis based on Android kernel documentation, Kiri repository investigation, and Android security model. Current as of 7 December 2026.*