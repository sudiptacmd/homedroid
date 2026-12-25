package dev.homedroid

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * "Scheduled reboot": one timer inside the app checks every minute whether the schedule is due
 * and reboots the phone through root. It only runs while the server runs ([revertOnStop]; [Root.refresh]
 * starts it again), and never reboots a phone that has been up for less than the minimum uptime.
 */
object RootReboot : RootFeature {
    override val id = "reboot"
    override val revertOnStop = true

    private val lock = Any()
    private var timer: ScheduledExecutorService? = null
    @Volatile private var lastRequest = 0L

    override fun settings(posted: JSONObject, current: JSONObject): JSONObject = RootRebootCore.parse(posted, current)

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val app = ctx.applicationContext
        synchronized(lock) {
            if (timer == null) {
                timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "root-reboot").apply { isDaemon = true } }.also {
                    it.scheduleWithFixedDelay({ tick(app) }, 60, 60, TimeUnit.SECONDS)
                }
            }
        }
        return RootCore.Outcome.OK
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        synchronized(lock) { timer?.shutdownNow(); timer = null }
        return RootCore.Outcome.OK
    }

    /** Reads the saved settings each time, so a changed schedule needs no restart of the timer. */
    private fun tick(ctx: Context) {
        try {
            val s = RootRebootCore.lenient(Root.get(ctx).settingsOf(id))
            val now = System.currentTimeMillis()
            if (!RootRebootCore.due(now, SystemClock.elapsedRealtime(), lastRequest, s, TimeZone.getDefault())) return
            val root = Root.get(ctx)
            if (!root.ready) return
            lastRequest = now
            Jobs.line("Scheduled reboot: restarting the phone now")
            val r = root.run(RootRebootCore.REBOOT_SCRIPT)
            if (!r.ok) Jobs.line("Scheduled reboot: the reboot command failed (${r.output.trim().take(120).ifEmpty { "status ${r.code}" }})")
        } catch (e: Exception) {
            Jobs.line("Scheduled reboot: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject {
        val s = RootRebootCore.lenient(settings)
        val next = RootRebootCore.nextRun(System.currentTimeMillis(), TimeZone.getDefault(), s)
        return s.json()
            .put("nextRun", if (next == null) JSONObject.NULL else next / 1000)
            .put("running", synchronized(lock) { timer != null })
            .put("autostart", Config(ctx).autostart)
    }
}
