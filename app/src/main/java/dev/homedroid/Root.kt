package dev.homedroid

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Opt-in features for rooted phones. Off by default; `su` is never run until the user turns the
 * master switch on, and then only the `su` the user installed (Magisk, KernelSU, APatch).
 *
 * Every root call runs on the one [worker] thread through one [RootShell] session, so features
 * never race and the root manager asks once. Status reads ([json]) never touch root.
 */
class Root private constructor(context: Context) {
    private val ctx: Context = context.applicationContext
    private val cfg = Config(ctx)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "root").apply { isDaemon = true } }
    @Volatile private var shell: RootShell? = null

    /** The open session, for code that runs outside the [worker] (the Supervisor's hooks). Never opens one; check [ready] first. */
    val session: RootShell? get() = shell

    /** Result of the last grant attempt while enabled; null while none finished. */
    @Volatile private var granted: Boolean? = null
    @Volatile private var grantDetail = ""
    private val last = ConcurrentHashMap<String, Pair<Long, RootCore.Outcome>>()

    val features: List<RootFeature> get() = RootFeatures.all

    fun feature(id: String): RootFeature? = features.firstOrNull { it.id == id }

    fun suFound(): Boolean = RootCore.SU_PATHS.any { File(it).exists() }

    fun state(): RootCore.State = RootCore.state(suFound(), cfg.rootEnabled, granted)

    /** True when root is on and granted: features may use [run]. */
    val ready: Boolean get() = cfg.rootEnabled && granted == true

    fun settingsOf(id: String): JSONObject = try { JSONObject(cfg.rootFeatureSettings(id)) } catch (_: Exception) { JSONObject() }

    // --- running commands ----------------------------------------------------------------------

    /** Opens the session if needed and checks it is uid 0. Worker thread only. */
    private fun connect(): RootShell? {
        if (!cfg.rootEnabled) return null
        shell?.takeIf { it.alive && granted == true }?.let { return it }
        val argv = RootCore.SU_PATHS.firstOrNull { File(it).exists() } ?: RootCore.SU_PATHS.first()
        // The same session reopened rather than a second one: others may hold it (see [session]).
        val s = shell?.also { it.close() } ?: RootShell(listOf(argv))
        val id = s.run("id", RootCore.GRANT_TIMEOUT_MS)
        val ok = id.ok && RootCore.isRootId(id.output)
        granted = ok
        grantDetail = if (ok) "" else id.outcome.detail.ifEmpty { "su answered: ${id.output.take(120)}" }
        if (!ok) { s.retire(); shell = null; return null }
        shell = s
        return s
    }

    /** Runs [script] as root on the worker and waits for it. Returns a no-root result when root is off or refused. */
    fun run(script: String, timeoutMs: Long = RootCore.COMMAND_TIMEOUT_MS): RootShell.Result {
        if (!cfg.rootEnabled) return RootShell.Result(RootCore.NO_SHELL_CODE, "")
        return onWorker(timeoutMs + RootCore.GRANT_TIMEOUT_MS) {
            connect()?.run(script, timeoutMs) ?: RootShell.Result(RootCore.NO_SHELL_CODE, "")
        } ?: RootShell.Result(RootCore.TIMEOUT_CODE, "")
    }

    private fun <T> onWorker(waitMs: Long, task: () -> T): T? {
        val f: Future<T> = try { worker.submit<T> { task() } } catch (_: Exception) { return null }
        return try { f.get(waitMs, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { null } catch (_: Exception) { null }
    }

    private fun record(id: String, o: RootCore.Outcome) {
        last[id] = System.currentTimeMillis() to o
        if (!o.ok) Jobs.line("Root: $id: ${o.code}${if (o.detail.isEmpty()) "" else " (${o.detail})"}")
    }

    private fun applyOne(s: RootShell, f: RootFeature): RootCore.Outcome {
        val o = try { f.apply(ctx, s, settingsOf(f.id)) } catch (e: Exception) { RootCore.Outcome.failed(e.message ?: e.javaClass.simpleName) }
        record(f.id, o); return o
    }

    private fun revertOne(s: RootShell, f: RootFeature): RootCore.Outcome {
        val o = try { f.revert(ctx, s, settingsOf(f.id)) } catch (e: Exception) { RootCore.Outcome.failed(e.message ?: e.javaClass.simpleName) }
        record(f.id, o); return o
    }

    // --- lifecycle -----------------------------------------------------------------------------

    /** The server started, or something changed that features depend on: re-apply the enabled ones in the background. */
    fun refresh() {
        if (!cfg.rootEnabled) return
        try {
            worker.execute {
                val s = connect() ?: return@execute
                for (f in features) if (cfg.rootFeatureEnabled(f.id)) applyOne(s, f) else runCatching { f.settle(ctx, s) }
            }
        } catch (_: Exception) {}
    }

    /** The server is stopping: revert features that must not outlive it. Waits briefly. */
    fun stop() {
        if (!ready) return
        onWorker(RootCore.COMMAND_TIMEOUT_MS) {
            val s = shell ?: return@onWorker
            for (f in features) if (f.revertOnStop && cfg.rootFeatureEnabled(f.id)) revertOne(s, f)
        }
    }

    /** The master switch. Turning it on asks the root manager (in the background); off reverts every feature first. */
    fun setEnabled(on: Boolean) {
        if (on == cfg.rootEnabled && (!on || granted == true)) return
        if (on) {
            granted = null; grantDetail = ""
            cfg.rootEnabled = true
            refresh()
        } else {
            // The shell closes below: the battery guard resumes charging first if it held it back.
            // Called on this thread, not the worker: it runs its own root command through [run].
            if (granted == true) BatteryGuard.beforeRootOff()
            onWorker(RootCore.COMMAND_TIMEOUT_MS * 2) {
                val s = shell?.takeIf { granted == true }
                if (s != null) for (f in features) if (cfg.rootFeatureEnabled(f.id)) revertOne(s, f)
                shell?.retire(); shell = null
                // Still on the worker: a refresh queued behind this task must see root off, or it would open su again.
                cfg.rootEnabled = false; granted = null
            }
            cfg.rootEnabled = false
            granted = null
        }
    }

    // --- the API (/api/root) -------------------------------------------------------------------

    fun json(): JSONObject {
        val list = JSONObject()
        for (f in features) {
            val settings = settingsOf(f.id)
            val l = last[f.id]
            list.put(f.id, JSONObject()
                .put("enabled", cfg.rootFeatureEnabled(f.id))
                .put("settings", settings)
                .put("status", try { f.status(ctx, settings) } catch (_: Exception) { JSONObject() })
                .put("last", l?.let { it.second.json(it.first) } ?: JSONObject.NULL))
        }
        return JSONObject()
            .put("state", state().id)
            .put("enabled", cfg.rootEnabled)
            .put("suFound", suFound())
            .put("detail", grantDetail)
            .put("features", list)
    }

    private fun error(status: Int, code: String, message: String) = Response.json(JSONObject().put("error", message).put("code", code), status)

    /** [fromPeer]: the request came from another phone in the cluster, which may read but never change root features. */
    fun handle(r: Request, seg: List<String>, fromPeer: Boolean): Response {
        if (r.method == "GET" && seg.isEmpty()) return Response.json(json())
        if (r.method != "POST") return error(404, "not_found", "No such root endpoint")
        if (fromPeer) return error(403, "peer", "Root features can only be changed on this phone")
        val body = r.json()
        if (seg.isEmpty()) {
            if (!body.has("enabled")) return error(400, "invalid", "Send \"enabled\"")
            setEnabled(body.optBoolean("enabled"))
            return Response.json(json())
        }
        val f = feature(seg[0]) ?: return error(404, "no_feature", "No such root feature")
        if (seg.size == 1) {
            val current = settingsOf(f.id)
            if (body.has("settings")) {
                val next = try { f.settings(body.optJSONObject("settings") ?: JSONObject(), current) } catch (e: RootCore.Invalid) {
                    return error(400, e.code, e.message ?: "Invalid settings")
                }
                cfg.setRootFeatureSettings(f.id, next.toString())
            }
            val wasOn = cfg.rootFeatureEnabled(f.id)
            val on = if (body.has("enabled")) body.optBoolean("enabled") else wasOn
            if (on && !ready) return error(409, "no_root", "Turn on root features and grant root access first")
            cfg.setRootFeatureEnabled(f.id, on)
            if (!ready) return Response.json(json())
            val o = onWorker(RootCore.COMMAND_TIMEOUT_MS * 3) {
                val s = connect() ?: return@onWorker RootCore.Outcome.NO_ROOT
                when {
                    on -> applyOne(s, f)
                    wasOn -> revertOne(s, f)
                    else -> null
                }
            }
            // A phone that can't do it at all keeps the switch off, so it isn't retried on every refresh.
            if (on && o?.code == "unsupported") cfg.setRootFeatureEnabled(f.id, false)
            val out = json()
            if (o != null && !o.ok) return Response.json(out.put("error", o.detail.ifEmpty { o.code }).put("code", o.code), 502)
            return Response.json(out)
        }
        if (seg.size == 2) {
            if (!ready) return error(409, "no_root", "Turn on root features and grant root access first")
            val o = onWorker(RootCore.COMMAND_TIMEOUT_MS * 3) {
                val s = connect() ?: return@onWorker RootCore.Outcome.NO_ROOT
                f.action(ctx, s, settingsOf(f.id), seg[1], body)?.also { record(f.id, it) } ?: UNKNOWN_ACTION
            } ?: RootCore.Outcome(false, "timeout", "The command did not finish in time")
            if (o === UNKNOWN_ACTION) return error(404, "not_found", "No such action")
            val out = json()
            if (!o.ok) return Response.json(out.put("error", o.detail.ifEmpty { o.code }).put("code", o.code), 502)
            return Response.json(out)
        }
        return error(404, "not_found", "No such root endpoint")
    }

    companion object {
        private val UNKNOWN_ACTION = RootCore.Outcome(false, "not_found")
        @Volatile private var instance: Root? = null
        fun get(ctx: Context): Root = instance ?: synchronized(this) { instance ?: Root(ctx).also { instance = it } }
    }
}
