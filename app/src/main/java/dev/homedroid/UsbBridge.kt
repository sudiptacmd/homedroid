package dev.homedroid

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A Zigbee (or other CP210x) USB stick on the phone, offered to apps in Alpine as
 * `tcp://127.0.0.1:20108` (see [SerialBridge]). Phone kernels rarely have the cp210x driver, so
 * there is no /dev/ttyUSB0: Homedroid drives the chip through Android's USB host API instead.
 * The stick is looked for every few seconds; Android asks once per plug-in whether Homedroid
 * may use it (with "Always" offered when it was the stick that opened the app).
 */
class UsbBridge(private val ctx: Context) {
    private val usb: UsbManager? = ctx.getSystemService(UsbManager::class.java)
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "usb-bridge").apply { isDaemon = true } }
    private var active: Active? = null
    /** Sticks already asked about, or whose failure was already logged, while they stay plugged in. */
    private val asked = HashSet<String>()
    private val logged = HashSet<String>()
    /**
     * Sticks attached at the previous scan. One is opened only once it is still there a scan
     * later: when its charger's power changes, a USB-C hub drops and re-adds everything on it
     * several times in a few seconds, and opening the stick in the middle of that does no good.
     */
    private var lastSeen = emptySet<String>()

    private class Active(val device: String, val bridge: SerialBridge)

    /**
     * Which stick this is: its USB address and Android's device id, which is new at every attach. A hub
     * that drops and re-adds a stick between two scans often gives it the same address back; by the
     * address alone the bridge would keep its connection to the gone device and pass nothing on.
     */
    private fun key(d: UsbDevice) = "${d.deviceName}#${d.deviceId}"

    fun start() {
        if (usb == null) return
        timer.scheduleWithFixedDelay({ runCatching { scan() } }, 1, 3, TimeUnit.SECONDS)
    }

    fun stop() {
        timer.shutdownNow()
        synchronized(this) { active?.bridge?.stop(); active = null }
    }

    @Synchronized private fun scan() {
        val usb = usb ?: return
        val sticks = usb.deviceList.values.filter { Cp210x.supported(it.vendorId, it.productId) }
        val present = sticks.map(::key).toSet()
        asked.retainAll(present); logged.retainAll(present)
        val settled = present intersect lastSeen
        lastSeen = present
        active?.let {
            if (it.device in present) return
            it.bridge.stop(); active = null
            note("USB serial: the stick was unplugged; tcp://127.0.0.1:${SerialBridge.PORT} is closed")
        }
        val dev = sticks.firstOrNull() ?: return
        if (!usb.hasPermission(dev)) {
            if (asked.add(key(dev))) {
                note("USB serial: ${label(dev)} found; allow Homedroid to use it on the phone")
                val reply = PendingIntent.getBroadcast(ctx, 0, Intent(ACTION_PERMISSION).setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE)
                usb.requestPermission(dev, reply)
            }
            return
        }
        if (key(dev) !in settled) return // the hub may still be settling; next scan
        try {
            active = Active(key(dev), open(usb, dev))
            logged.remove(key(dev))
            note("USB serial: ${label(dev)} is at tcp://127.0.0.1:${SerialBridge.PORT} (${SerialBridge.BAUD} baud)")
        } catch (e: Exception) {
            if (logged.add(key(dev))) note("USB serial: ${label(dev)} couldn't be opened: ${e.message}")
        }
    }

    private fun open(usb: UsbManager, dev: UsbDevice): SerialBridge {
        val conn = usb.openDevice(dev) ?: throw IOException("Android didn't open it")
        try {
            val iface = dev.getInterface(0)
            if (!conn.claimInterface(iface, true)) throw IOException("its interface is in use")
            val bulk = (0 until iface.endpointCount).map(iface::getEndpoint).filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: throw IOException("no input endpoint")
            val output = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: throw IOException("no output endpoint")
            for (r in Cp210x.open(iface.id, SerialBridge.BAUD)) control(conn, r)
            val port = Port(conn, iface, input, output)
            note("USB serial: ${label(dev)}: " + wake(conn, iface, port))
            val bridge = SerialBridge(port, NetworkCore.LOOPBACK_V4, SerialBridge.PORT) { why ->
                note("USB serial: the bridge stopped: $why")
                synchronized(this) { if (active?.device == key(dev)) active = null }
            }
            bridge.start()
            return bridge
        } catch (e: Exception) {
            conn.close()
            throw e
        }
    }

    /**
     * Makes sure a Z-Stack stick (the ZBDongle-P) is running its firmware before anyone uses it:
     * a power blip can leave its chip in the bootloader, where it answers nothing until it is
     * restarted (see [Cp210x.reset]). A stick that answers is left alone. Another kind of stick
     * won't answer the ping either; the restart does it no harm. Says what happened, for the log.
     */
    private fun wake(conn: UsbDeviceConnection, iface: UsbInterface, port: Port): String {
        if (ping(port)) return "the radio chip answers"
        for ((r, wait) in Cp210x.reset(iface.id)) { control(conn, r); Thread.sleep(wait) }
        return if (ping(port)) "the radio chip didn't answer, so it was restarted, and it answers now"
            else "the radio chip doesn't answer, even after a restart (fine for a stick that isn't Z-Stack; otherwise unplug it for a few seconds)"
    }

    /** Asks Z-Stack's bootloader to start the firmware, then sends SYS_PING: true if it answered within 1.5 s. */
    private fun ping(port: Port): Boolean {
        val chunk = ByteArray(64)
        while (port.read(chunk, 50) > 0) { /* drop anything left over */ }
        port.write(ZStack.SKIP_BOOTLOADER, ZStack.SKIP_BOOTLOADER.size)
        Thread.sleep(1000)
        while (port.read(chunk, 50) > 0) { }
        port.write(ZStack.PING, ZStack.PING.size)
        val got = ByteArray(256)
        var n = 0
        val until = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < until && n < got.size) {
            val k = port.read(chunk, 200)
            if (k <= 0) continue
            val take = minOf(k, got.size - n)
            chunk.copyInto(got, n, 0, take)
            n += take
            if (ZStack.answersPing(got, n)) return true
        }
        return false
    }

    private class Port(val conn: UsbDeviceConnection, val iface: UsbInterface, val input: UsbEndpoint, val output: UsbEndpoint) : SerialPort {
        private val writing = Any()

        // A timeout and an unplugged stick look the same here (-1); unplugging is noticed by [scan].
        override fun read(buf: ByteArray, timeoutMs: Int) = conn.bulkTransfer(input, buf, buf.size, timeoutMs).coerceAtLeast(0)

        override fun write(buf: ByteArray, len: Int) = synchronized(writing) {
            var done = 0
            while (done < len) {
                val n = conn.bulkTransfer(output, buf, done, len - done, 2000)
                if (n <= 0) throw IOException("the stick took no data")
                done += n
            }
        }

        override fun close() {
            runCatching { control(conn, Cp210x.close(iface.id)) }
            runCatching { conn.releaseInterface(iface) }
            conn.close()
        }
    }

    /** A line for the job log, and for adb logcat (tag "Homedroid"): what the stick and the bridge did. */
    private fun note(s: String) { Jobs.line(s); android.util.Log.i("Homedroid", s) }

    companion object {
        const val ACTION_PERMISSION = "dev.homedroid.USB_SERIAL_PERMISSION"

        private fun control(conn: UsbDeviceConnection, r: ControlRequest) {
            val n = conn.controlTransfer(r.requestType, r.request, r.value, r.index, r.data.takeIf { it.isNotEmpty() }, r.data.size, 1000)
            if (n < 0) throw IOException("the stick refused setup request 0x%02x".format(r.request))
        }

        private fun label(d: UsbDevice) = d.productName?.trim()?.takeIf { it.isNotEmpty() } ?: "%04x:%04x".format(d.vendorId, d.productId)
    }
}
