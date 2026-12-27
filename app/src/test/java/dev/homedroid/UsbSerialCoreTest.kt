package dev.homedroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UsbSerialCoreTest {
    @Test fun cp210xIsOpenedLikeLinuxDoes() {
        val open = Cp210x.open(0, 115_200)
        assertEquals(listOf(0x00, 0x1E, 0x03, 0x13, 0x07, 0x12), open.map { it.request })
        assertTrue("vendor requests to the interface", open.all { it.requestType == 0x41 && it.index == 0 })
        assertEquals("UART on", 1, open[0].value)
        assertArrayEquals("115200, little-endian", byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00), open[1].data)
        assertEquals("8N1", 0x0800, open[2].value)
        assertArrayEquals("DTR and RTS held on, no handshake, XON/XOFF limits 128",
            byteArrayOf(1, 0, 0, 0, 0x40, 0, 0, 0, 0x80.toByte(), 0, 0, 0, 0x80.toByte(), 0, 0, 0), open[3].data)
        assertEquals("both lines changed in one request", 0x0303, open[4].value)
        assertEquals(ControlRequest(0x41, 0x00, 0, 2), Cp210x.close(2))
        assertEquals(2, Cp210x.open(2, 9600).first().index)
        for (bad in listOf(0, -1, 10_000_000)) assertTrue(runCatching { Cp210x.open(0, bad) }.isFailure)
    }

    @Test fun theResetPulsesOneLineAtATimeAndNeverEndsResetWithTheBootloaderPinHeld() {
        val steps = Cp210x.reset(0)
        val states = steps.map { (r, _) -> assertEquals(0x07, r.request); assertEquals(0x0300, r.value and 0x0300); (r.value and 1 != 0) to (r.value and 2 != 0) }
        assertEquals("ends with both lines on, as Linux leaves an open port", true to true, states.last())
        var prev = true to true
        for (s in states) {
            val changed = (if (s.first != prev.first) 1 else 0) + (if (s.second != prev.second) 1 else 0)
            assertEquals("one line at a time: $prev -> $s", 1, changed)
            if (s.first != s.second) assertEquals("after a pulse, back to both on", true to true, states[states.indexOf(s) + 1])
            prev = s
        }
        assertEquals("both single-line pulses are tried", setOf(true to false, false to true), states.filter { it.first != it.second }.toSet())
        assertTrue("time for the firmware to start", steps.last().second >= 1000)
        assertEquals(Cp210x.lines(0, dtr = true, rts = true), Cp210x.open(0, 115_200).first { it.request == 0x07 })
    }

    @Test fun recognisesAZStackPingAnswer() {
        assertTrue(ZStack.answersPing(byteArrayOf(0xFE.toByte(), 0x02, 0x61, 0x01, 0x59, 0x06, 0x3D)))
        assertTrue("after other bytes", ZStack.answersPing(byteArrayOf(0x00, 0x11, 0xFE.toByte(), 0x02, 0x61, 0x01, 0x59, 0x06, 0x3D, 0x00)))
        assertFalse("bad checksum", ZStack.answersPing(byteArrayOf(0xFE.toByte(), 0x02, 0x61, 0x01, 0x59, 0x06, 0x3E)))
        assertFalse("cut short", ZStack.answersPing(byteArrayOf(0xFE.toByte(), 0x02, 0x61, 0x01, 0x59, 0x06)))
        assertFalse("only the length counts", ZStack.answersPing(byteArrayOf(0xFE.toByte(), 0x02, 0x61, 0x01, 0x59, 0x06, 0x3D), 6))
        assertFalse(ZStack.answersPing(ByteArray(0)))
        assertArrayEquals(byteArrayOf(0xFE.toByte(), 0x00, 0x21, 0x01, 0x20), ZStack.PING)
    }

    @Test fun onlyCp210xSerialChipsAreTaken() {
        assertTrue("Sonoff ZBDongle-P", Cp210x.supported(0x10C4, 0xEA60))
        assertTrue(Cp210x.supported(0x10C4, 0xEA70))
        assertFalse("CP2110 is a HID device", Cp210x.supported(0x10C4, 0xEA80))
        assertFalse("CH9102 (ZBDongle-E) speaks another protocol", Cp210x.supported(0x1A86, 0x55D4))
        assertFalse("the hub's network adapter", Cp210x.supported(0x0B95, 0x1790))
    }

    /** A serial port whose other end the test plays. */
    private class FakePort : SerialPort {
        val toDevice = LinkedBlockingQueue<Byte>()
        val fromDevice = LinkedBlockingQueue<ByteArray>()
        @Volatile var failRead: IOException? = null
        @Volatile var closed = false
        override fun read(buf: ByteArray, timeoutMs: Int): Int {
            failRead?.let { throw it }
            val b = fromDevice.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: return 0
            b.copyInto(buf); return b.size
        }
        override fun write(buf: ByteArray, len: Int) { for (i in 0 until len) toDevice.put(buf[i]) }
        override fun close() { closed = true }
        fun received(n: Int) = ByteArray(n) { toDevice.poll(4, TimeUnit.SECONDS) ?: error("only $it of $n bytes reached the device") }
    }

    private fun connect(bridge: SerialBridge) = Socket(InetAddress.getLoopbackAddress(), bridge.localPort).apply { soTimeout = 4000 }

    @Test fun bytesFlowBothWaysAndANewClientTakesOver() {
        val port = FakePort()
        val bridge = SerialBridge(port, InetAddress.getLoopbackAddress(), 0)
        bridge.start()
        try {
            val first = connect(bridge)
            first.getOutputStream().write(byteArrayOf(0xFE.toByte(), 0x00, 0x21, 0x01, 0x20)) // a Z-Stack SYS_PING
            assertArrayEquals(byteArrayOf(0xFE.toByte(), 0x00, 0x21, 0x01, 0x20), port.received(5))
            port.fromDevice.put(byteArrayOf(0xFE.toByte(), 0x02, 0x61, 0x01))
            assertArrayEquals(byteArrayOf(0xFE.toByte(), 0x02, 0x61, 0x01), first.getInputStream().readNBytes(4))

            // Zigbee2MQTT restarts: its new connection gets the stick, the stale one is closed.
            val second = connect(bridge)
            assertEquals(-1, first.getInputStream().read())
            second.getOutputStream().write(byteArrayOf(7))
            assertArrayEquals(byteArrayOf(7), port.received(1))
            port.fromDevice.put(byteArrayOf(9))
            assertEquals(9, second.getInputStream().read())
            second.close(); first.close()
        } finally { bridge.stop() }
        assertTrue(port.closed)
    }

    @Test fun anUnpluggedStickClosesTheBridgeAndSaysSo() {
        val port = FakePort()
        val why = LinkedBlockingQueue<String>()
        val bridge = SerialBridge(port, InetAddress.getLoopbackAddress(), 0) { why.put(it) }
        bridge.start()
        val client = connect(bridge)
        port.failRead = IOException("unplugged")
        assertEquals("unplugged", why.poll(4, TimeUnit.SECONDS))
        assertEquals("the client sees the line drop", -1, client.getInputStream().read())
        assertTrue(port.closed)
        assertTrue("the port stops listening", runCatching { connect(bridge).getInputStream().read() }.let { it.isFailure || it.getOrNull() == -1 })
    }
}
