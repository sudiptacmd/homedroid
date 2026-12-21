package dev.homedroid

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * LiteRT-LM runtime built for Android (`native/build-litertlm.sh`): the OpenAI-compatible
 * `litertlm-server` executable linked against Google's prebuilt `liblitert-lm.so`, plus LiteRT's
 * Apache-2.0 NPU dispatch libraries under `dispatch/` (arm64-v8a). Not in the APK; downloaded
 * from this version's GitHub release on first use and accepted only if it matches the hash the
 * APK was built with (`assets/litertlm-runtime.json`).
 *
 * Android won't execve() a file in app storage, so the binary runs through the system's dynamic
 * linker (`/system/bin/linker64 <program>`).
 */
class LiteRtRuntime(context: Context) {
    private val ctx: Context = context.applicationContext
    private val prefs = ctx.getSharedPreferences("ai", Context.MODE_PRIVATE)
    val dir = File(ctx.filesDir, "ai/runtime")
    val cacheDir = File(ctx.cacheDir, "ai/litertlm")
    val stateDir = File(ctx.filesDir, "ai/state")
    val dispatchDir = File(dir, "dispatch")
    private val stamp = File(dir, ".sha256")

    val abi: String = ctx.applicationInfo.nativeLibraryDir.let { File(it).name }.let {
        when (it) { "arm64" -> "arm64-v8a"; "x86_64" -> "x86_64"; else -> it }
    }

    /** Normalized chipset key for NPU companion lookups (e.g. `SM8850`, `Tensor_G6`, `MT6993`). */
    val soc: String? = if (Build.VERSION.SDK_INT >= 31) {
        LiteRtBackendsCore.socKey(Build.SOC_MANUFACTURER, Build.SOC_MODEL)
    } else null

    /** This build's bundle for this phone, or null (32-bit phones, or a build made without it). */
    val bundle: JSONObject? = try {
        JSONObject(ctx.assets.open("litertlm-runtime.json").use { it.readBytes().toString(Charsets.UTF_8) })
            .optJSONObject("abis")?.optJSONObject(abi)
    } catch (_: IOException) { null }

    /** Why models can't run here ([UNSUPPORTED_CPU] or [UNSUPPORTED_ANDROID]), or null when they can. */
    val unsupported: String? get() = unsupportedReason(bundle != null, Build.VERSION.SDK_INT)
    val supported get() = unsupported == null
    val installed get() = File(dir, SERVER_BIN).isFile && stamp.isFile

    /** Installed, but from another app version (or an old llama.cpp runtime): it should be replaced. */
    val outdated get() = installed && bundle != null && stamp.readText().trim() != bundle.optString("sha256")

    // --- install ------------------------------------------------------------------------------

    @Volatile var progress: Pair<Long, Long>? = null; private set

    /** Downloads this version's bundle from GitHub; returns an error, or null. */
    fun download(): String? {
        val b = bundle ?: return "This build has no on-phone AI runtime for this phone's CPU"
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        val url = "https://github.com/$REPO/releases/download/v$version/${b.getString("file")}"
        val tmp = File(ctx.cacheDir, "litertlm-runtime.tar.gz")
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 60_000 }
            try {
                if (conn.responseCode != 200) return "Couldn't download the runtime (HTTP ${conn.responseCode}) from $url"
                val total = conn.contentLengthLong
                conn.inputStream.use { input -> tmp.outputStream().use { out -> copy(input, out, total) } }
            } finally { conn.disconnect() }
            return install(tmp)
        } catch (e: IOException) {
            return "Couldn't download the runtime: ${e.message}"
        } finally { tmp.delete(); progress = null }
    }

    /** Installs a bundle uploaded from the dashboard (for testing before a release exists). */
    fun upload(r: Request): String? {
        if (r.length !in 1..(400L shl 20)) return "Upload the litertlm-runtime-$abi.tar.gz file"
        val tmp = File(ctx.cacheDir, "litertlm-runtime.tar.gz")
        try {
            tmp.outputStream().use { if (!r.bodyTo(it)) return "The upload was cut off" }
            return install(tmp)
        } finally { tmp.delete() }
    }

    private fun copy(input: InputStream, out: java.io.OutputStream, total: Long) {
        val buf = ByteArray(1 shl 16)
        var done = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
            progress = done to total
        }
    }

    /** Checks [tgz] against the hash this APK was built with and unpacks it into [dir]. */
    @Synchronized private fun install(tgz: File): String? {
        val want = bundle?.optString("sha256") ?: return "This build has no runtime hash to check against"
        val got = MessageDigest.getInstance("SHA-256").let { md ->
            tgz.inputStream().use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
            md.digest().joinToString("") { "%02x".format(it) }
        }
        if (got != want) return "That runtime doesn't belong to this version of Homedroid (checksum mismatch)"
        val next = File(dir.parentFile, "runtime.new")
        next.deleteRecursively()
        GZIPInputStream(tgz.inputStream().buffered(), 1 shl 16).use { Tar(next).extract(it) }
        if (!File(next, SERVER_BIN).isFile) { next.deleteRecursively(); return "The runtime archive has no $SERVER_BIN" }
        File(next, ".sha256").writeText(want)
        val old = File(dir.parentFile, "runtime.old")
        old.deleteRecursively()
        if (dir.exists() && !dir.renameTo(old)) return "Couldn't replace the old runtime"
        if (!next.renameTo(dir)) return "Couldn't install the runtime"
        old.deleteRecursively()
        cachedProbe = null
        clearFailed()
        prefs.edit().remove("probe").remove("devices").apply()
        return null
    }

    fun remove() {
        dir.deleteRecursively()
        cachedProbe = null
        clearFailed()
        prefs.edit().remove("probe").remove("devices").apply()
    }

    // --- running ----------------------------------------------------------------------------

    /** argv that runs [program] from the runtime through the system linker; see [argv]. */
    fun command(program: String, args: List<String>) = argv(abi, dir, program, args)

    /** Runs a runtime program to completion; returns its exit code and output. */
    fun run(program: String, args: List<String>, timeoutSeconds: Long = 600): Pair<Int, String> {
        val p = ProcessBuilder(command(program, args)).directory(dir).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val reader = ProcessOutputCore.reader("litertlm-run-out", p.inputStream) {
            synchronized(out) { if (out.length < 200_000) out.append(it).append('\n') }
        }
        if (!p.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)) {
            p.destroyForcibly()
            throw IOException("$program took too long")
        }
        reader.join(2000)
        return p.exitValue() to synchronized(out) { out.toString() }
    }

    // --- backend probe (non-blocking cache + explicit refresh) -----------------------------

    @Volatile private var cachedProbe: LiteRtBackendsCore.ProbeResult? = null

    private fun probeKey(): String = if (installed) "${stamp.readText().trim()}:${soc.orEmpty()}" else ""

    /**
     * Returns the cached hardware probe for this runtime and SoC without running any subprocess.
     * Safe in Supervisor spec building and polled status endpoints.
     */
    fun probe(): LiteRtBackendsCore.ProbeResult? {
        if (!installed) return null
        cachedProbe?.let { return it }
        val key = probeKey()
        val saved = prefs.getString("probe", null)?.let { try { JSONObject(it) } catch (_: Exception) { null } }
            ?: return null
        if (saved.optString("key") != key) return null
        return LiteRtBackendsCore.ProbeResult(
            npu = saved.optBoolean("npu", false),
            npuReason = saved.optString("npuReason", ""),
            gpu = saved.optBoolean("gpu", false),
            gpuReason = saved.optString("gpuReason", ""),
        ).also { cachedProbe = it }
    }

    /**
     * Runs `litertlm-server --probe-backends` (fast, loads no model) to check whether NPU dispatch
     * / vendor runtime libraries and OpenCL/Vulkan GPU libraries can be opened on this phone.
     */
    fun refreshProbe(): LiteRtBackendsCore.ProbeResult {
        if (!installed) return LiteRtBackendsCore.ProbeResult(false, "Runtime not installed", false, "Runtime not installed")
        val args = mutableListOf("--probe-backends", "--dispatch-dir", dispatchDir.absolutePath)
        soc?.let { args += listOf("--soc", it) }
        val result = try {
            val (rc, out) = run(SERVER_BIN, args, 30)
            if (rc == 0) LiteRtBackendsCore.parseProbe(out)
                ?: LiteRtBackendsCore.ProbeResult(false, "Couldn't read probe output", false, "Couldn't read probe output")
            else LiteRtBackendsCore.ProbeResult(false, "Probe failed (exit $rc)", false, "Probe failed (exit $rc)")
        } catch (e: Exception) {
            LiteRtBackendsCore.ProbeResult(false, e.message ?: "Probe failed", false, e.message ?: "Probe failed")
        }
        cachedProbe = result
        prefs.edit().putString("probe", JSONObject()
            .put("key", probeKey())
            .put("npu", result.npu)
            .put("npuReason", result.npuReason)
            .put("gpu", result.gpu)
            .put("gpuReason", result.gpuReason)
            .toString()).apply()
        return result
    }

    /** Ensures a background probe runs once when the runtime is installed and unprobed. */
    private fun scheduleProbeIfNeeded() {
        if (!installed || probe() != null) return
        if (refreshing.compareAndSet(false, true)) {
            Thread({ try { refreshProbe() } finally { refreshing.set(false) } }, "litertlm-probe").apply { isDaemon = true; start() }
        }
    }

    val npuReady: Boolean get() = probe()?.npu == true
    val gpuReady: Boolean get() = probe()?.gpu == true

    /** Available backends from the cached probe (never blocks on a subprocess). */
    fun devices(): List<Pair<String, String>> {
        val p = probe()
        if (p == null) {
            scheduleProbeIfNeeded()
            return if (installed) listOf("cpu" to "CPU") else emptyList()
        }
        return buildList {
            if (p.npu) add("npu" to if (soc != null) "NPU ($soc)" else "NPU")
            if (p.gpu) add("gpu" to "GPU")
            add("cpu" to "CPU")
        }
    }

    // --- backend preference, failure guard & fallback order ---------------------------------

    /** Where the model runs: `"auto"` (fixed NPU → GPU → CPU), `"npu"`, `"gpu"`, or `"cpu"`. */
    var device: String
        get() = prefs.getString("device", "auto")!!
        set(v) = prefs.edit().putString("device", v).apply()

    /** The last benchmark: `{"model", "bytes", "at", "cpu": {pp, tg}, "gpu"?: {pp, tg}, "npu"?: {pp, tg}, "failed"?: [...]}`. */
    var benchmark: JSONObject?
        get() = prefs.getString("benchmark", null)?.let { try { JSONObject(it) } catch (_: Exception) { null } }
        set(v) = prefs.edit().putString("benchmark", v?.toString()).apply()

    fun failed(): Set<String> = LiteRtBackendsCore.readFailed(File(stateDir, LiteRtBackendsCore.FAILED_FILE))

    fun clearFailed() = LiteRtBackendsCore.clearFailed(stateDir)

    /** Fixed fallback order passed to `--backends`. Always non-empty and ends with `"cpu"`. */
    fun order(hasNpuModel: Boolean): List<String> =
        LiteRtBackendsCore.order(device, npuReady && hasNpuModel, gpuReady, failed())

    /** Benchmark writing speed (tokens/s) for the highest-priority available backend under [device]. */
    fun measuredSpeed(): Double? {
        val b = benchmark ?: return null
        fun tg(k: String) = b.optJSONObject(k)?.optDouble("tg")?.takeIf { it > 0 }
        return when (device) {
            "cpu" -> tg("cpu")
            "gpu" -> tg("gpu") ?: tg("cpu")
            "npu" -> tg("npu") ?: tg("cpu")
            else -> tg("npu") ?: tg("gpu") ?: tg("cpu")
        }
    }

    // --- benchmark ---------------------------------------------------------------------------

    /**
     * Measures prompt reading and writing speed with [model] on CPU, GPU (if available), and NPU
     * (if available and [npuModel] is present). The model server must be stopped first for memory.
     */
    fun bench(model: File, npuModel: File?, log: (String) -> Unit): JSONObject {
        val p = refreshProbe()
        clearFailed()
        val result = JSONObject().put("model", model.name).put("bytes", model.length()).put("at", System.currentTimeMillis())

        fun one(backend: String, label: String, modelFile: File): JSONObject? {
            log("Benchmarking on $label…")
            val args = listOf(
                "--bench", backend,
                "--model", modelFile.absolutePath,
                "--threads", AiConfig(ctx).effectiveThreads.toString(),
                "--max-tokens", AiConfig(ctx).contextSize.toString(),
                "--cache-dir", cacheDir.absolutePath,
                "--dispatch-dir", dispatchDir.absolutePath,
            )
            val (rc, out) = run(SERVER_BIN, args, 900)
            if (rc != 0) {
                log("  $label failed (exit $rc):")
                out.lines().filter { it.isNotBlank() }.takeLast(8).forEach { log("    $it") }
                return null
            }
            val parsed = LiteRtBackendsCore.parseBench(out)
            if (parsed == null) {
                log("  couldn't read the results")
                return null
            }
            val (pp, tg) = parsed
            log("  %s: reads %.1f tokens/s, writes %.1f tokens/s".format(label, pp, tg))
            return JSONObject().put("pp", pp).put("tg", tg)
        }

        one("cpu", "the CPU", model)?.let { result.put("cpu", it) }
        if (p.gpu) {
            val r = one("gpu", "GPU", model)
            if (r != null) result.put("gpu", r)
            else result.put("failed", (result.optJSONArray("failed") ?: JSONArray()).put(JSONObject().put("device", "gpu").put("name", "GPU")))
        } else {
            log("GPU skipped: ${p.gpuReason}")
        }
        if (p.npu && npuModel != null && npuModel.isFile) {
            val label = if (soc != null) "NPU ($soc)" else "NPU"
            val r = one("npu", label, npuModel)
            if (r != null) result.put("npu", r)
            else result.put("failed", (result.optJSONArray("failed") ?: JSONArray()).put(JSONObject().put("device", "npu").put("name", label)))
        } else if (p.npu && npuModel == null) {
            log("NPU available, but no NPU version is downloaded for this model.")
        }
        return result
    }

    companion object {
        private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)
        private const val REPO = "sudiptacmd/homedroid"
        const val SERVER_BIN = "litertlm-server"

        const val UNSUPPORTED_CPU = "cpu"
        const val UNSUPPORTED_ANDROID = "android"
        /**
         * Running a program through the linker (see [argv]) only works on Android 10 (API 29)
         * and newer: older linkers print helper usage and exit 0 (#175).
         */
        const val MIN_SDK = 29

        fun unsupportedReason(hasBundle: Boolean, sdk: Int): String? = when {
            !hasBundle -> UNSUPPORTED_CPU
            sdk < MIN_SDK -> UNSUPPORTED_ANDROID
            else -> null
        }

        /**
         * argv that runs [program] from [dir] through the system linker, with the runtime and
         * NPU dispatch libraries first, then vendor/system libraries (OpenCL/QNN live there).
         */
        fun argv(abi: String, dir: File, program: String, args: List<String>): List<String> =
            listOf(
                "/system/bin/env",
                "LD_LIBRARY_PATH=" + listOf(
                    dir.absolutePath,
                    File(dir, "dispatch").absolutePath,
                    "/vendor/lib64",
                    "/system/lib64",
                ).joinToString(":"),
                if (abi == "x86_64" || abi == "arm64-v8a") "/system/bin/linker64" else "/system/bin/linker",
                File(dir, program).absolutePath,
            ) + args
    }
}
