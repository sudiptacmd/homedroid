package dev.homedroid

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import org.json.JSONObject

/**
 * Sends infrared codes through the phone's own emitter (`ConsumerIrManager`, normal permission
 * TRANSMIT_IR; no root, no network of its own). Off until turned on in Modules, and only offered on
 * phones that report an emitter. Behind the dashboard's usual authentication.
 */
class IrBlaster(private val ctx: Context, private val cfg: Config) {
    private val manager: ConsumerIrManager? by lazy {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)) null
        else ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
    }
    private val lock = Any()

    val available: Boolean get() = try { manager?.hasIrEmitter() == true } catch (_: Exception) { false }

    private fun ranges(): List<IntRange> = IrCore.ranges(try {
        manager?.carrierFrequencies?.let { r -> IntArray(r.size * 2) { if (it % 2 == 0) r[it / 2].minFrequency else r[it / 2].maxFrequency } }
    } catch (_: Exception) { null })

    fun status(): JSONObject = IrCore.status(available, cfg.irEnabled, ranges())

    /** Turns the module on or off; null when it worked, otherwise why not. */
    fun setEnabled(on: Boolean): String? {
        if (on && !available) return "This phone has no IR emitter"
        cfg.irEnabled = on
        return null
    }

    fun handle(r: Request, seg: List<String>): Response = when {
        r.method == "GET" && seg.isEmpty() -> Response.json(status())
        r.method == "POST" && seg == listOf("transmit") -> transmit(r.json())
        else -> Response.error(404, "No such endpoint")
    }

    private fun transmit(body: JSONObject): Response {
        if (!cfg.irEnabled) return Response.error(409, "Turn on the IR blaster in Modules first")
        val ir = manager?.takeIf { available } ?: return Response.error(409, "This phone has no IR emitter")
        val signal = IrCore.parseRequest(body, ranges()).getOrElse { return Response.error(400, it.message ?: "Invalid signal") }
        // The emitter sends one signal at a time; later requests wait their turn (2 s at most each).
        synchronized(lock) {
            try { ir.transmit(signal.frequency, signal.pattern) }
            catch (e: Exception) { return Response.error(502, "The emitter refused the signal: ${e.message ?: "unknown error"}") }
        }
        Jobs.line("IR blaster: sent ${signal.pattern.size} values at ${signal.frequency} Hz")
        return Response.json(JSONObject().put("ok", true).put("frequency", signal.frequency)
            .put("values", signal.pattern.size).put("durationUs", signal.totalMicros))
    }
}
