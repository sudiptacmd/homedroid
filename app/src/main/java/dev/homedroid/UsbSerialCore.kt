package dev.homedroid

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * A USB serial adapter as Android's USB host API sees it: no kernel driver, so Homedroid speaks
 * the chip's own control requests (see [Cp210x]) and moves the bytes itself (see [UsbBridge]).
 */
interface SerialPort {
    /** Bytes read into [buf], 0 when nothing arrived within [timeoutMs]. */
    fun read(buf: ByteArray, timeoutMs: Int): Int
    fun write(buf: ByteArray, len: Int)
    fun close()
}

/** One USB control transfer, host to device. */
data class ControlRequest(val requestType: Int, val request: Int, val value: Int, val index: Int, val data: ByteArray = ByteArray(0)) {
    override fun equals(other: Any?) = other is ControlRequest && requestType == other.requestType && request == other.request &&
        value == other.value && index == other.index && data.contentEquals(other.data)
    override fun hashCode() = listOf(requestType, request, value, index, data.contentHashCode()).hashCode()
}

/**
 * Silicon Labs CP210x, the USB serial chip on the Sonoff ZBDongle-P and many other Zigbee and
 * Z-Wave sticks. The requests are the ones Linux's cp210x driver sends when a port is opened.
 */
object Cp210x {
    const val VENDOR = 0x10C4
    /** CP2102/CP2104, CP2105 and CP2108 (the CP2110/2114 are HID devices, not serial ports). */
    val PRODUCTS = setOf(0xEA60, 0xEA70, 0xEA71)

    fun supported(vendor: Int, product: Int) = vendor == VENDOR && product in PRODUCTS

    private const val TO_INTERFACE = 0x41 // host to device, vendor request, to an interface
    private const val IFC_ENABLE = 0x00
    private const val SET_LINE_CTL = 0x03
    private const val SET_MHS = 0x07
    private const val PURGE = 0x12
    private const val SET_FLOW = 0x13
    private const val SET_BAUDRATE = 0x1E

    /** 8 data bits, no parity, 1 stop bit. */
    private const val LINE_8N1 = 0x0800

    /** Opens [iface] at [baud], 8N1, without flow control. */
    fun open(iface: Int, baud: Int): List<ControlRequest> {
        require(baud in 300..3_000_000) { "baud rate out of range" }
        return listOf(
            ControlRequest(TO_INTERFACE, IFC_ENABLE, 1, iface),
            ControlRequest(TO_INTERFACE, SET_BAUDRATE, 0, iface, le32(baud)),
            ControlRequest(TO_INTERFACE, SET_LINE_CTL, LINE_8N1, iface),
            // ulControlHandshake: DTR held active, no CTS/DSR/DCD handshake; ulFlowReplace: RTS held
            // active, no XON/XOFF; then the XON and XOFF limits Linux uses.
            ControlRequest(TO_INTERFACE, SET_FLOW, 0, iface, le32(0x01) + le32(0x40) + le32(128) + le32(128)),
            lines(iface, dtr = true, rts = true),
            ControlRequest(TO_INTERFACE, PURGE, 0x0F, iface),
        )
    }

    fun close(iface: Int) = ControlRequest(TO_INTERFACE, IFC_ENABLE, 0, iface)

    /** DTR and RTS set together in one request (both "write" bits set, so they change at the same instant). */
    fun lines(iface: Int, dtr: Boolean, rts: Boolean) =
        ControlRequest(TO_INTERFACE, SET_MHS, 0x0300 or (if (dtr) 1 else 0) or (if (rts) 2 else 0), iface)

    /**
     * Restarts the radio chip behind the stick into its normal firmware. On sticks like the
     * Sonoff ZBDongle-P, DTR and RTS drive the chip's reset and bootloader pins through two
     * transistors that act only while the lines differ: one difference resets the chip, the other
     * holds its bootloader pin. A power blip can leave the chip in its bootloader (it then
     * answers nothing). This pulses one line at a time and always returns to both lines on, so
     * the bootloader pin is never held at the instant reset ends: one pulse restarts the chip
     * normally, the other does nothing, whichever line is wired to which pin.
     * Each step is a request and how long to wait after it, in milliseconds.
     */
    fun reset(iface: Int): List<Pair<ControlRequest, Long>> = listOf(
        lines(iface, dtr = true, rts = false) to 150L,
        lines(iface, dtr = true, rts = true) to 50L,
        lines(iface, dtr = false, rts = true) to 150L,
        lines(iface, dtr = true, rts = true) to 1500L, // the firmware needs about a second to start
    )

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
}

/**
 * Just enough of Texas Instruments' Z-Stack serial protocol (as on the ZBDongle-P) to ask whether
 * the chip is running its firmware: SYS_PING, which any Z-Stack coordinator answers at once.
 */
object ZStack {
    /** Tells Z-Stack's own serial bootloader, if it is waiting, to start the firmware now. */
    val SKIP_BOOTLOADER = byteArrayOf(0xEF.toByte())
    /** SOF, length 0, SYS_PING (0x21 0x01), checksum. */
    val PING = byteArrayOf(0xFE.toByte(), 0x00, 0x21, 0x01, 0x20)

    /** Whether [b] holds a well-formed SYS_PING answer: FE 02 61 01 <two bytes> <checksum>. */
    fun answersPing(b: ByteArray, n: Int = b.size): Boolean {
        for (i in 0..n - 7) {
            if (b[i] != 0xFE.toByte() || b[i + 1] != 0x02.toByte() || b[i + 2] != 0x61.toByte() || b[i + 3] != 0x01.toByte()) continue
            var fcs = 0
            for (j in i + 1..i + 5) fcs = fcs xor (b[j].toInt() and 0xFF)
            if (fcs == (b[i + 6].toInt() and 0xFF)) return true
        }
        return false
    }
}

/**
 * A serial port as a TCP port on loopback, for software that takes `tcp://host:port` in place of
 * a serial device (Zigbee2MQTT, Home Assistant's ZHA). One client at a time: a new connection
 * replaces the old one, as after a restart of the client. Nothing here may throw out of its
 * threads: on Android that would end the whole app.
 */
class SerialBridge(
    private val port: SerialPort,
    private val bind: InetAddress,
    private val tcpPort: Int,
    private val onClosed: (String) -> Unit = {},
) {
    private val server = ServerSocket()
    @Volatile private var client: Socket? = null
    @Volatile private var open = true

    val localPort get() = server.localPort
    val connected get() = client != null

    fun start() {
        server.reuseAddress = true
        server.bind(InetSocketAddress(bind, tcpPort), 1)
        thread("serial-usb") { fromPort() }
        thread("serial-accept") { accept() }
    }

    private fun accept() {
        while (open) {
            val s = try { server.accept() } catch (_: IOException) { break }
            runCatching { s.tcpNoDelay = true }
            client?.let { runCatching { it.close() } }
            client = s
            thread("serial-tcp") { toPort(s) }
        }
    }

    private fun toPort(s: Socket) {
        val buf = ByteArray(4096)
        try {
            val input = s.getInputStream()
            while (open) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) port.write(buf, n)
            }
        } catch (_: IOException) {
        } finally {
            if (client === s) client = null
            runCatching { s.close() }
        }
    }

    private fun fromPort() {
        val buf = ByteArray(4096)
        while (open) {
            val n = try { port.read(buf, 200) } catch (e: IOException) {
                if (open) { stop(); onClosed(e.message ?: "the device stopped answering") }
                break
            }
            if (n <= 0) continue
            // Bytes with no client to take them are dropped, as a serial line would.
            val c = client ?: continue
            try { c.getOutputStream().write(buf, 0, n) } catch (_: IOException) { runCatching { c.close() } }
        }
    }

    fun stop() {
        open = false
        runCatching { server.close() }
        client?.let { runCatching { it.close() } }
        client = null
        runCatching { port.close() }
    }

    private fun thread(name: String, body: () -> Unit) = Thread({
        try { body() } catch (e: VirtualMachineError) { throw e } catch (_: Throwable) {}
    }, name).apply { isDaemon = true; start() }

    companion object {
        /** Where Zigbee2MQTT finds the stick: `serial.port: tcp://127.0.0.1:20108`. */
        const val PORT = 20108
        const val BAUD = 115_200
    }
}
