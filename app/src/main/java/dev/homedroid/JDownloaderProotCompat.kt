package dev.homedroid

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Adapts the D-Bus readiness probe shipped by jlesage's GUI base image for PRoot.
 *
 * The upstream probe searches /proc/net/unix for the guest path "/tmp/dbus.base".
 * PRoot translates guest filesystem paths to host paths for kernel syscalls, while
 * /proc/net/unix is a host-kernel view. Checking the socket through the guest filesystem
 * avoids depending on the host-side path printed by procfs.
 *
 * This does not hide a real D-Bus failure: the service is ready only if the socket file
 * actually exists and is a Unix-domain socket.
 */
object JDownloaderProotCompat {
    enum class PatchResult {
        PATCHED,
        ALREADY_PATCHED,
        NOT_FOUND,
        UNRECOGNIZED,
        OUTSIDE_ROOTFS,
    }

    private const val DBUS_READY_PATH = "etc/services.d/dbus/is_ready"
    private const val UPSTREAM_PROBE = "grep -q \"/tmp/dbus.base\" /proc/net/unix"
    private const val GUEST_SOCKET_PROBE = "[ -S /tmp/dbus.base ]"

    private val replacement = """#!/bin/sh
set -u

# Check the guest socket directly; /proc/net/unix may show its host-side PRoot path.
[ -S /tmp/dbus.base ]
"""

    @Throws(IOException::class)
    fun patchDbusReadiness(rootfs: File): PatchResult {
        val root = rootfs.canonicalFile.toPath()
        val probe = File(rootfs, DBUS_READY_PATH).canonicalFile
        if (!probe.toPath().startsWith(root)) return PatchResult.OUTSIDE_ROOTFS
        if (!probe.isFile) return PatchResult.NOT_FOUND

        val current = probe.readText()
        if (GUEST_SOCKET_PROBE in current) return PatchResult.ALREADY_PATCHED
        if (UPSTREAM_PROBE !in current) return PatchResult.UNRECOGNIZED

        // The upstream file is mode 0755. Java's new-file default is usually 0600,
        // so preserve its POSIX mode before the atomic replacement.
        val permissions = runCatching { Files.getPosixFilePermissions(probe.toPath()) }.getOrNull()
        val wasExecutable = probe.canExecute()
        val temp = File(probe.parentFile, "${probe.name}.homedroid-tmp")
        try {
            temp.writeText(replacement)
            if (permissions != null) {
                Files.setPosixFilePermissions(temp.toPath(), permissions)
            } else if (wasExecutable && !temp.setExecutable(true, false)) {
                throw IOException("could not preserve the readiness script's executable bit")
            }
            if (wasExecutable && !temp.canExecute()) {
                throw IOException("replacement readiness script is not executable")
            }
            try {
                Files.move(
                    temp.toPath(),
                    probe.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), probe.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
        return PatchResult.PATCHED
    }
}
