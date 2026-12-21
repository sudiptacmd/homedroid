package dev.homedroid

import org.json.JSONObject
import java.io.File

/**
 * Pure backend selection, SoC identification, and output parsing helpers for LiteRT-LM.
 * Kept free of Android imports so it can be unit-tested on the JVM.
 */
object LiteRtBackendsCore {
    const val ATTEMPT_FILE = "attempt.txt"
    const val FAILED_FILE = "failed.txt"
    const val ACTIVE_FILE = "active.json"

    /** Result of running `litertlm-server --probe-backends`. */
    data class ProbeResult(
        val npu: Boolean,
        val npuReason: String,
        val gpu: Boolean,
        val gpuReason: String,
    )

    private val QUALCOMM_SOC = Regex("""\b(SM\d{4}|QCS\d{4})\b""", RegexOption.IGNORE_CASE)
    private val MEDIATEK_SOC = Regex("""\b(MT\d{4})\b""", RegexOption.IGNORE_CASE)
    private val TENSOR_SOC = Regex("""TENSOR\s*_?\s*(G\d+)""", RegexOption.IGNORE_CASE)

    /**
     * Normalizes Android SoC manufacturer/model strings to the keys used by [LocalModel.npu],
     * e.g. `"SM8850"`, `"MT6993"`, `"Tensor_G6"`. Returns null when unrecognized.
     */
    fun socKey(manufacturer: String?, model: String?): String? {
        val m = model?.trim().orEmpty()
        if (m.isEmpty()) return null
        QUALCOMM_SOC.find(m)?.let { return it.groupValues[1].uppercase() }
        MEDIATEK_SOC.find(m)?.let { return it.groupValues[1].uppercase() }
        TENSOR_SOC.find(m)?.let { return "Tensor_${it.groupValues[1].uppercase()}" }
        val combined = listOfNotNull(manufacturer?.trim(), m).filter { it.isNotEmpty() }.joinToString(" ")
        TENSOR_SOC.find(combined)?.let { return "Tensor_${it.groupValues[1].uppercase()}" }
        QUALCOMM_SOC.find(combined)?.let { return it.groupValues[1].uppercase() }
        MEDIATEK_SOC.find(combined)?.let { return it.groupValues[1].uppercase() }
        return null
    }

    /** Vendor identifier for the LiteRT dispatch library matching [soc], or null. */
    fun npuVendor(soc: String?): String? {
        val s = soc?.trim()?.uppercase().orEmpty()
        if (s.isEmpty()) return null
        return when {
            s.startsWith("SM") || s.startsWith("QCS") -> "qualcomm"
            s.startsWith("MT") -> "mediatek"
            s.contains("TENSOR") -> "google_tensor"
            else -> null
        }
    }

    /** Filename of the LiteRT NPU dispatch shared library for [vendor], or null. */
    fun dispatchLib(vendor: String?): String? = when (vendor) {
        "qualcomm" -> "libLiteRtDispatch_Qualcomm.so"
        "mediatek" -> "libLiteRtDispatch_MediaTek.so"
        "google_tensor" -> "libLiteRtDispatch_GoogleTensor.so"
        else -> null
    }

    /**
     * Fixed backend fallback order passed to `litertlm-server --backends`.
     * Auto always tries `NPU → GPU → CPU` in that fixed order, skipping unavailable or
     * previously crashed backends. The returned list is never empty and always ends with `"cpu"`.
     */
    fun order(device: String, npuReady: Boolean, gpuReady: Boolean, failed: Set<String>): List<String> {
        val out = mutableListOf<String>()
        when (device) {
            "cpu" -> {}
            "gpu" -> if (gpuReady && "gpu" !in failed) out.add("gpu")
            "npu" -> if (npuReady && "npu" !in failed) out.add("npu")
            else -> {
                if (npuReady && "npu" !in failed) out.add("npu")
                if (gpuReady && "gpu" !in failed) out.add("gpu")
            }
        }
        out.add("cpu")
        return out
    }

    /** Parses the JSON line printed by `litertlm-server --probe-backends`. */
    fun parseProbe(out: String): ProbeResult? {
        val line = out.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("{") && it.endsWith("}") } ?: return null
        return try {
            val o = JSONObject(line)
            if (!o.has("npu") || !o.has("gpu")) return null
            ProbeResult(
                npu = o.optBoolean("npu", false),
                npuReason = o.optString("npuReason", ""),
                gpu = o.optBoolean("gpu", false),
                gpuReason = o.optString("gpuReason", ""),
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Reads the active backend (`"npu"`, `"gpu"`, `"cpu"`) from `/health` JSON. */
    fun parseHealth(json: String): String? = try {
        JSONObject(json).optString("backend").takeIf { it in setOf("npu", "gpu", "cpu") }
    } catch (_: Exception) {
        null
    }

    /** Parses `(prefillTokPerSec, decodeTokPerSec)` from `litertlm-server --bench` stdout. */
    fun parseBench(out: String): Pair<Double, Double>? {
        val line = out.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("{") && it.endsWith("}") } ?: return null
        return try {
            val o = JSONObject(line)
            if (!o.has("pp") || !o.has("tg")) return null
            val pp = o.optDouble("pp", Double.NaN)
            val tg = o.optDouble("tg", Double.NaN)
            if (pp.isNaN() || tg.isNaN() || pp < 0.0 || tg < 0.0) return null
            pp to tg
        } catch (_: Exception) {
            null
        }
    }

    /** Reads backend names that previously crashed or failed to initialize from [file]. */
    fun readFailed(file: File): Set<String> {
        if (!file.isFile) return emptySet()
        return try {
            file.readLines()
                .map { it.trim() }
                .filter { it in setOf("npu", "gpu", "cpu") }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    /** Removes failure and in-progress attempt markers inside [stateDir]. */
    fun clearFailed(stateDir: File) {
        if (!stateDir.exists()) return
        File(stateDir, FAILED_FILE).delete()
        File(stateDir, ATTEMPT_FILE).delete()
    }
}
