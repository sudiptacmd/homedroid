package dev.homedroid

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.ESRCH
import android.system.OsConstants.SIGKILL
import android.system.OsConstants.SIGTERM
import android.util.Log
import java.io.File

/** The Android side of [LeftoversCore]. */
object Leftovers {
    private var swept = false

    fun records(paths: Paths) = LeftoversCore.RecordStore(File(paths.root, "run/supervised"))

    /**
     * Once per app process, before the first daemon starts: stops daemons left by a previous one.
     * Never throws: the server starts either way.
     *
     * Chroot daemons run as root, which the app can't see or signal; their launcher ends them when
     * the `su` client goes, and replaces an older daemon of the same name.
     */
    @Synchronized
    fun sweepOnce(ctx: Context, paths: Paths, specs: () -> List<Spec>) {
        if (swept) return
        swept = true
        val log = { line: String -> Log.w("Homedroid", line); Jobs.line(line) }
        try {
            val filesDirs = listOf(paths.root.path, paths.root.canonicalPath, "/data/data/${ctx.packageName}/files")
            LeftoversCore.sweep(
                procs = { LeftoversCore.readProcs() },
                selfPid = android.os.Process.myPid(),
                store = records(paths),
                paths = LeftoversCore.AppPaths(ctx.packageName, paths.libDir.path, filesDirs),
                commands = { specs().associate { it.name to it.command } },
                signal = { pid, force ->
                    try {
                        Os.kill(pid, if (force) SIGKILL else SIGTERM)
                    } catch (e: ErrnoException) {
                        if (e.errno != ESRCH) throw e // gone since the scan
                    }
                },
                log = log,
            )
        } catch (e: Exception) {
            log("Couldn't clean up leftover services: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
