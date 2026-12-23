package dev.homedroid

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Crash recorder for phones you can't reach with adb: the last stack trace goes to
 * homedroid-crash.log in the app's files folder, and the next launch shows it in a
 * dialog you can select, copy and send.
 */
object CrashLog {
    private const val FILE = "homedroid-crash.log"

    /** Installs the handler; call from the entry activity's [android.app.Activity.onCreate]. */
    fun install(context: Context) {
        val ctx = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                File(ctx.filesDir, FILE).writeText(
                    "homedroid crash (${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n" +
                        "thread: ${thread.name}\n\n" +
                        android.util.Log.getStackTraceString(throwable)
                )
            } catch (_: Exception) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Shows the recorded crash once, in a dialog with copyable text, then clears the file. */
    fun maybeShow(activity: android.app.Activity) {
        val file = File(activity.filesDir, FILE)
        val text = try {
            if (file.exists()) file.readText() else null
        } catch (_: Exception) {
            null
        } ?: return
        try {
            file.delete()
        } catch (_: Exception) {
        }
        val view = android.widget.TextView(activity).apply {
            setTextIsSelectable(true)
            setText(text)
            textSize = 12f
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(activity)
            .setTitle("Homedroid closed unexpectedly")
            .setMessage("The recorded crash is below; press it, select all, copy, and send it to the developer.\n\n")
            .setView(android.widget.ScrollView(activity).apply { addView(view) })
            .setPositiveButton("Close") { d, _ -> d.dismiss() }
            .show()
    }
}
