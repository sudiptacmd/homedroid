package dev.homedroid

import org.json.JSONObject

/**
 * Commands and parsing for [RootKeepAlive]: no Android imports. The feature stops Android from
 * killing Homedroid's child processes (the phantom process limit, Android 12+) and the app itself
 * (doze, background limits, standby buckets). What was there before is recorded once ([Snapshot])
 * so turning the feature off restores exactly that.
 */
object RootKeepAliveCore {
    const val STATE_FILE = "root-keep-alive.json"
    const val PHANTOM_MAX = "2147483647"
    const val PHANTOM_KEY = "max_phantom_processes"
    const val MONITOR_KEY = "settings_enable_monitor_phantom_procs"
    const val SDK_PHANTOM = 31

    /** Package names are letters, digits, `_` and `.`; anything else never reaches a shell. */
    fun validPackage(pkg: String) = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+").matches(pkg)

    /** Whether this Android has the phantom process limit: 12 and newer. */
    fun hasPhantomLimit(sdk: Int) = sdk >= SDK_PHANTOM

    /** Values found before the first apply. Null means "not set" (revert deletes the key). */
    data class Snapshot(
        val sync: String?, val phantom: String?, val monitor: String?,
        /** The package was not on the doze whitelist, so apply added it and revert removes it again. */
        val addedToWhitelist: Boolean,
        /** The package's own RUN_ANY_IN_BACKGROUND mode, or null when it follows the default. */
        val appOp: String?,
    ) {
        fun json(): JSONObject = JSONObject().put("sync", sync ?: JSONObject.NULL).put("phantom", phantom ?: JSONObject.NULL)
            .put("monitor", monitor ?: JSONObject.NULL).put("addedToWhitelist", addedToWhitelist).put("appOp", appOp ?: JSONObject.NULL)

        companion object {
            fun fromJson(text: String): Snapshot? = try {
                val j = JSONObject(text)
                fun s(k: String) = if (j.isNull(k)) null else j.getString(k)
                // The file sits in the app's files: only values the settings can really hold are ever handed back to root.
                fun ok(v: String?, re: Regex) = v == null || re.matches(v)
                val snap = Snapshot(s("sync"), s("phantom"), s("monitor"), j.optBoolean("addedToWhitelist"), s("appOp"))
                if (ok(snap.sync, Regex("[a-z_]{1,32}")) && ok(snap.phantom, Regex("[0-9]{1,10}")) &&
                    ok(snap.monitor, Regex("true|false|[0-9]{1,10}")) && ok(snap.appOp, Regex("[a-z_]{1,32}"))) snap else null
            } catch (_: Exception) { null }
        }
    }

    /** What `device_config get` and `settings get` print for a missing value is "null"; blank and "null" both mean unset. */
    fun unset(v: String?): String? = v?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    /** Prints the current values, one `KA_x=value` line each. */
    fun snapshotScript(sdk: Int, pkg: String): String = buildString {
        if (hasPhantomLimit(sdk)) {
            appendLine("echo \"KA_SYNC=\$(device_config get_sync_disabled_for_tests 2>/dev/null)\"")
            appendLine("echo \"KA_PHANTOM=\$(device_config get activity_manager $PHANTOM_KEY 2>/dev/null)\"")
            appendLine("echo \"KA_MONITOR=\$(settings get global $MONITOR_KEY 2>/dev/null)\"")
        }
        appendLine("if dumpsys deviceidle whitelist 2>/dev/null | grep -F ${RootCore.quote(",$pkg,")} >/dev/null; then echo KA_IDLE=1; else echo KA_IDLE=0; fi")
        appendLine("echo \"KA_APPOP=\$(cmd appops get ${RootCore.quote(pkg)} RUN_ANY_IN_BACKGROUND 2>/dev/null | grep -m1 '^RUN_ANY_IN_BACKGROUND:')\"")
    }

    fun parseSnapshot(output: String): Snapshot {
        val v = HashMap<String, String>()
        for (line in output.lines()) {
            val m = Regex("^KA_([A-Z]+)=(.*)$").find(line.trim()) ?: continue
            v[m.groupValues[1]] = m.groupValues[2].trim()
        }
        val op = Regex("^RUN_ANY_IN_BACKGROUND:\\s*([a-z_]+)").find(v["APPOP"] ?: "")?.groupValues?.get(1)
        return Snapshot(unset(v["SYNC"]), unset(v["PHANTOM"]), unset(v["MONITOR"]), v["IDLE"] == "0", op)
    }

    /** Steps that never make an apply fail (some ROMs lack `am set-standby-bucket`). */
    val OPTIONAL = setOf("bucket")

    /** One command that prints `KA_STEP name rc`, so a failing step can be named. */
    private fun step(name: String, cmd: String) = "$cmd >/dev/null 2>&1; echo \"KA_STEP $name \$?\"\n"

    fun applyScript(sdk: Int, pkg: String): String {
        val p = RootCore.quote(pkg)
        return buildString {
            if (hasPhantomLimit(sdk)) {
                append(step("sync", "device_config set_sync_disabled_for_tests persistent"))
                append(step("phantom", "device_config put activity_manager $PHANTOM_KEY $PHANTOM_MAX"))
                append(step("monitor", "settings put global $MONITOR_KEY false"))
            }
            append(step("idle", "dumpsys deviceidle whitelist ${RootCore.quote("+$pkg")}"))
            append(step("appops", "cmd appops set $p RUN_ANY_IN_BACKGROUND allow"))
            append(step("bucket", "am set-standby-bucket $p active"))
        }
    }

    /** Names of the steps that failed in the output of [applyScript] or [revertScript], not counting [OPTIONAL] ones. */
    fun failedSteps(output: String): List<String> = output.lines().mapNotNull {
        Regex("^KA_STEP (\\w+) (\\d+)$").find(it.trim())?.takeIf { m -> m.groupValues[2] != "0" }?.groupValues?.get(1)
    }.filter { it !in OPTIONAL }

    private fun restoreKey(name: String, prev: String?, put: String, delete: String) =
        step(name, if (prev == null) delete else "$put ${RootCore.quote(prev)}")

    /** Puts [s] back: values first (while syncing is still off), then the sync mode. */
    fun revertScript(sdk: Int, pkg: String, s: Snapshot): String {
        val p = RootCore.quote(pkg)
        return buildString {
            if (hasPhantomLimit(sdk)) {
                append(restoreKey("phantom", s.phantom, "device_config put activity_manager $PHANTOM_KEY", "device_config delete activity_manager $PHANTOM_KEY"))
                append(restoreKey("monitor", s.monitor, "settings put global $MONITOR_KEY", "settings delete global $MONITOR_KEY"))
                append(step("sync", "device_config set_sync_disabled_for_tests ${RootCore.quote(s.sync ?: "none")}"))
            }
            if (s.addedToWhitelist) append(step("idle", "dumpsys deviceidle whitelist ${RootCore.quote("-$pkg")}"))
            append(step("appops", "cmd appops set $p RUN_ANY_IN_BACKGROUND ${RootCore.quote(s.appOp ?: "default")}"))
        }
    }

    /** The commands an unrooted user runs from a computer; the same ones [applyScript] runs. */
    fun adbCommands(sdk: Int, pkg: String): List<String> = buildList {
        if (hasPhantomLimit(sdk)) {
            add("adb shell device_config set_sync_disabled_for_tests persistent")
            add("adb shell device_config put activity_manager $PHANTOM_KEY $PHANTOM_MAX")
            add("adb shell settings put global $MONITOR_KEY false")
        }
        add("adb shell dumpsys deviceidle whitelist +$pkg")
        add("adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
        add("adb shell am set-standby-bucket $pkg active")
    }
}
