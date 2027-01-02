package dev.homedroid

import android.content.Context
import java.io.File

/** The root steps noted on this phone; shown in the diagnostics report. */
object RootAudit {
    fun log(ctx: Context) = RootAuditCore(File(ctx.filesDir, "logs/root-audit.log"))
}
