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
