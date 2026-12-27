package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class PortsCoreTest {
    private val reserved = PortsCore.reservedPorts(
        """[
            {"port":4533},
            {"port":8384,"gate":{"internalPort":18384}},
            {"port":25565},
            {"port":0}
        ]""",
    )

    @Test fun reservesCatalogListenersAndInternalGatesAlongsideCoreServices() {
        for (port in listOf(4533, 8384, 18384, 25565, 2019, 8800)) {
            assertFalse(PortsCore.available(port, previous = null, reserved = reserved))
        }
        assertFalse(0 in reserved)
        assertTrue(PortsCore.available(8022, previous = null, reserved = reserved))
    }

    @Test fun aModuleSecondListenerIsReservedToo() {
        // Engram's Postgres and Cloud daemon, gentle-shell's Phone access, Repeater and the solver.
        for (port in listOf(5434, 18080, 8443, 47471, 47472, 8282, 8283, 8284, 8191, 1053, 1055)) {
            assertFalse("port $port must be reserved", PortsCore.available(port, previous = null, reserved = reserved))
        }
    }

    @Test fun aSavedListenerCanKeepItsOwnReservedPort() {
        assertTrue(PortsCore.available(4533, previous = 4533, reserved = reserved))
        assertFalse(PortsCore.available(18384, previous = 4533, reserved = reserved))
        assertTrue(PortsCore.available(4097, previous = 4533, reserved = reserved))
    }

    @Test fun deployChoicesAlsoCheckTheCurrentSshAndOtherDeployPorts() {
        val deployReserved = reserved + 8022
        val occupied = setOf(2222, 3020)
        assertFalse(PortsCore.available(8022, previous = null, reserved = deployReserved, occupied = occupied))
        assertFalse(PortsCore.available(2222, previous = null, reserved = deployReserved, occupied = occupied))
        assertFalse(PortsCore.available(3020, previous = 3020, reserved = deployReserved, occupied = occupied))
        assertTrue(PortsCore.available(3021, previous = null, reserved = deployReserved, occupied = occupied))
    }
}
