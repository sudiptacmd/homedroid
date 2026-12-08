package dev.homedroid

/**
 * Runtime type for a service.
 * Each service runs under one of these execution environments.
 */
enum class ServiceRuntime {
    /** Native Android service (e.g., SSH, Caddy, Tailscale) — runs as Android process */
    NATIVE_ANDROID,

    /** PRoot + Alpine Linux (e.g., Jellyfin, Home Assistant, qBittorrent) — proot filesystem emulation */
    PROOT_ALPINE,

    /** Kiri container (Docker-compatible) — runs under Kiri daemon via Linux namespaces/cgroups */
    KIRI_CONTAINER,

    /** Linux Virtual Machine (via AVF or similar) — full Linux kernel with systemd */
    LINUX_VM
}

/**
 * Extension functions for ServiceRuntime.
 */
fun ServiceRuntime.displayName(): String = when (this) {
    ServiceRuntime.NATIVE_ANDROID -> "Native Android"
    ServiceRuntime.PROOT_ALPINE -> "PRoot + Alpine"
    ServiceRuntime.KIRI_CONTAINER -> "Kiri Container"
    ServiceRuntime.LINUX_VM -> "Linux VM"
}

fun ServiceRuntime.requiresRoot(): Boolean = when (this) {
    ServiceRuntime.NATIVE_ANDROID -> false
    ServiceRuntime.PROOT_ALPINE -> false
    ServiceRuntime.KIRI_CONTAINER -> true // Full features need root; limited mode works without
    ServiceRuntime.LINUX_VM -> false // AVF doesn't require root
}

fun ServiceRuntime.isAvailableOnStandardAndroid(): Boolean = when (this) {
    ServiceRuntime.NATIVE_ANDROID -> true
    ServiceRuntime.PROOT_ALPINE -> true
    ServiceRuntime.KIRI_CONTAINER -> false // Limited mode only
    ServiceRuntime.LINUX_VM -> false // Requires AVF support
    else -> false
}