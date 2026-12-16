package dev.homedroid

import org.json.JSONObject

/**
 * Decisions and text handling for [Root], kept free of Android so they can be tested.
 *
 * Root is opt-in: nothing here or in [Root] runs `su` until the user turns root features on,
 * because the first `su` call is what makes Magisk, KernelSU or APatch ask the user. Homedroid
 * never ships an `su` binary or anything that roots a phone; it only uses the `su` the user
 * already installed.
 */
object RootCore {
    /**
     * Where root managers put `su`. KernelSU and APatch intercept exec of /system/bin/su even when no
     * file is there, so a missing file doesn't prove a phone has no root; [State.UNAVAILABLE] is
     * only a hint and the switch stays usable.
     */
    val SU_PATHS = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/su/bin/su", "/vendor/bin/su")

    /** Wait this long for the first `su` call: long enough for the user to answer the root manager's prompt. */
    const val GRANT_TIMEOUT_MS = 30_000L
    /** Default wait for one command in the root shell. */
    const val COMMAND_TIMEOUT_MS = 20_000L
    /** Exit code [RootShell] reports when a command did not finish in time (the shell is then closed). */
    const val TIMEOUT_CODE = 124
    /** Exit code [RootShell] reports when the shell could not be started or died. */
    const val NO_SHELL_CODE = 125

    enum class State(val id: String) {
        /** No `su` file found. The switch still works: KernelSU and APatch need no file. */
        UNAVAILABLE("unavailable"),
        /** Root features are off (the default). */
        OFF("off"),
        /** Turned on; waiting for the root manager's answer. */
        PENDING("pending"),
        /** `su` answered as uid 0. */
        GRANTED("granted"),
        /** `su` refused, timed out or answered as another user. */
        DENIED("denied"),
    }

    /** What the status shows, from whether `su` was found, the user's switch and the last grant attempt (null: none yet). */
    fun state(suFound: Boolean, enabled: Boolean, granted: Boolean?): State = when {
        !enabled -> if (suFound) State.OFF else State.UNAVAILABLE
        granted == null -> State.PENDING
        granted -> State.GRANTED
        else -> State.DENIED
    }

    /** Whether `id` output says uid 0, e.g. "uid=0(root) gid=0(root) groups=0(root) context=u:r:magisk:s0". */
    fun isRootId(output: String): Boolean = Regex("""(^|\s)uid=0(\(|\s|$)""").containsMatchIn(output)

    /** [s] as one single-quoted shell word: `it's` becomes `'it'\''s'`. Safe for any text, including newlines. */
    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** A random-enough marker that ends each command's output in [RootShell]. Only letters, digits and `_`. */
    fun marker(seed: Long): String = "__HD_END_" + java.lang.Long.toHexString(seed and Long.MAX_VALUE) + "__"

    /** The text [RootShell] writes for [script]: runs it in a subshell (so `exit` can't end the session), then prints the marker and its status. */
    fun wrap(script: String, marker: String): String = "(\n$script\n) </dev/null 2>&1\necho \"$marker \$?\"\n"

    /** The exit status if [line] is the end marker line, else null. Output may precede the marker on the same line. */
    fun endStatus(line: String, marker: String): Pair<String, Int>? {
        val at = line.lastIndexOf("$marker ")
        if (at < 0) return null
        val code = line.substring(at + marker.length + 1).trim().toIntOrNull() ?: return null
        return line.substring(0, at) to code
    }

    /** Ids are what the API and settings use: lower case letters and dashes. */
    fun validId(id: String) = Regex("[a-z][a-z0-9-]{0,31}").matches(id)

    /** A rejected form. [code] is what the dashboard translates; the message is the English fallback. */
    class Invalid(val code: String, message: String) : IllegalArgumentException(message)

    /**
     * How applying or reverting a feature went. [code] is a short id the UIs translate ("ok",
     * "unsupported", "failed", "timeout", "no_root" or a feature's own); [detail] is English
     * text for the log and as a fallback, never secrets.
     */
    class Outcome(val ok: Boolean, val code: String, val detail: String = "") {
        fun json(atMs: Long): JSONObject = JSONObject().put("ok", ok).put("code", code).put("detail", detail).put("time", atMs / 1000)

        companion object {
            val OK = Outcome(true, "ok")
            fun failed(detail: String) = Outcome(false, "failed", detail.take(MAX_DETAIL))
            fun unsupported(detail: String) = Outcome(false, "unsupported", detail.take(MAX_DETAIL))
            val NO_ROOT = Outcome(false, "no_root", "Root access isn't granted")

            /** From a shell result: ok on status 0, else the tail of the output. */
            fun of(code: Int, output: String): Outcome = when (code) {
                0 -> OK
                TIMEOUT_CODE -> Outcome(false, "timeout", "The command did not finish in time")
                NO_SHELL_CODE -> NO_ROOT
                else -> failed(output.trim().lines().takeLast(3).joinToString(" ").ifEmpty { "Exit status $code" })
            }
        }
    }

    const val MAX_DETAIL = 300
}
