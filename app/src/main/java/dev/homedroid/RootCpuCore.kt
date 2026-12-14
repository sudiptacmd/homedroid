package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/** Governor names, scan parsing and shell scripts for [RootCpu]; no Android imports. */
object RootCpuCore {
    const val STATE_FILE = "root-cpu.json"
    const val BASE = "/sys/devices/system/cpu/cpufreq"

    /** Governor names the settings accept; whether the phone offers one is checked at apply. */
    fun validGovernor(s: String) = Regex("[a-z0-9_]{1,32}").matches(s)

    /** Policy directory names (`policy0`, `policy4`), so a name from a file never forms an odd path. */
    fun validPolicy(s: String) = Regex("policy[0-9]{1,3}").matches(s)

    /** Validates the posted settings: `governor` is a name, or empty for "leave the phone's own". */
    fun parseSettings(posted: JSONObject, current: JSONObject): JSONObject {
        val g = if (posted.has("governor")) posted.optString("governor", "").trim() else current.optString("governor", "")
        if (g.isNotEmpty() && !validGovernor(g)) throw RootCore.Invalid("invalid_governor", "A governor name is lower case letters, digits and _")
        return JSONObject().put("governor", g)
    }

    data class Policy(val name: String, val available: List<String>, val current: String)

    /** One line per policy: `HD_CPU policy0|schedutil performance|schedutil`. */
    fun scanScript(): String =
        "for p in $BASE/policy*; do [ -d \"\$p\" ] || continue; " +
            "echo \"HD_CPU \$(basename \"\$p\")|\$(cat \"\$p/scaling_available_governors\" 2>/dev/null)|\$(cat \"\$p/scaling_governor\" 2>/dev/null)\"; done"

    fun parseScan(output: String): List<Policy> = output.lines().mapNotNull { line ->
        val m = Regex("^HD_CPU (\\S+)\\|([^|]*)\\|(.*)$").find(line.trim()) ?: return@mapNotNull null
        val name = m.groupValues[1]
        if (!validPolicy(name)) return@mapNotNull null
        val available = m.groupValues[2].trim().split(Regex("\\s+")).filter { validGovernor(it) }
        Policy(name, available, m.groupValues[3].trim())
    }

    /** Every governor any policy offers, in first-seen order. */
    fun governors(policies: List<Policy>): List<String> = policies.flatMap { it.available }.distinct()

    fun offering(policies: List<Policy>, governor: String) = policies.filter { governor in it.available }

    /** What the status shows: the governors, the per-policy state, and the governor in use when every offering policy runs it. */
    fun statusJson(policies: List<Policy>, scannedAt: Long, appliedGovernor: String): JSONObject = JSONObject()
        .put("governors", JSONArray(governors(policies)))
        .put("policies", JSONArray(policies.map { JSONObject().put("name", it.name).put("current", it.current).put("available", JSONArray(it.available)) }))
        .put("scanned", scannedAt / 1000)
        .put("applied", appliedGovernor)

    /** Writes [governor] to each policy in [names] and prints `HD_SET name rc`. Verified by reading back. */
    fun writeScript(names: List<String>, governor: String): String = names.joinToString("\n") { n ->
        val f = RootCore.quote("$BASE/$n/scaling_governor")
        "echo ${RootCore.quote(governor)} > $f 2>/dev/null; [ \"\$(cat $f 2>/dev/null)\" = ${RootCore.quote(governor)} ]; echo \"HD_SET $n \$?\""
    }

    /** Policies whose write did not take, from the output of [writeScript]. */
    fun failedPolicies(output: String): List<String> = output.lines().mapNotNull {
        Regex("^HD_SET (\\S+) (\\d+)$").find(it.trim())?.takeIf { m -> m.groupValues[2] != "0" }?.groupValues?.get(1)
    }

    /** The governors found before the first change, per policy: only the ones apply changed. */
    fun previousJson(prev: Map<String, String>): String = JSONObject(prev as Map<*, *>).toString()

    fun parsePrevious(text: String): Map<String, String> = try {
        val j = JSONObject(text)
        j.keys().asSequence().filter { validPolicy(it) && validGovernor(j.optString(it)) }.associateWith { j.getString(it) }
    } catch (_: Exception) { emptyMap() }

    /** Adds the governors of [changing] that [prev] doesn't know yet, so a second apply never overwrites the originals. */
    fun mergePrevious(prev: Map<String, String>, changing: List<Policy>): Map<String, String> {
        val out = LinkedHashMap(prev)
        for (p in changing) if (p.name !in out && validGovernor(p.current)) out[p.name] = p.current
        return out
    }
}
