package dev.homedroid

import android.content.Context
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