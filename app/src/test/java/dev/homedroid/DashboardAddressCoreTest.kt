package dev.homedroid

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardAddressCoreTest {
    private fun network(active: Boolean, vararg addresses: String) =
        DashboardAddressCore.LanLink(active, addresses.map { InetAddress.getByName(it) })

    @Test fun lanAddressTakesPriorityOverInterfaceEnumeration() {
        val links = listOf(network(true, "192.168.10.139"))
        assertEquals("192.168.10.139", DashboardAddressCore.preferredIpv4(links) { listOf("192.168.10.214") })
    }

    @Test fun activeLanTakesPriorityOverOtherLanLinks() {
        val links = listOf(network(false, "192.168.0.3"), network(true, "10.0.0.9"))
        assertEquals("10.0.0.9", DashboardAddressCore.preferredIpv4(links) { error("fallback called") })
    }

    @Test fun ipv6OnlyActiveLinkDoesNotHideAnIpv4LanAddress() {
        val links = listOf(network(true, "fd00::1"), network(false, "192.168.0.3"))
        assertEquals("192.168.0.3", DashboardAddressCore.preferredIpv4(links) { error("fallback called") })
    }

    @Test fun preservesLegacyAddressWhenConnectivityManagerHasNoSuitableLan() {
        val links = listOf(network(false, "fe80::1", "127.0.0.1"))
        assertEquals("192.168.43.1", DashboardAddressCore.preferredIpv4(links) { listOf("192.168.43.1") })
    }

    @Test fun noNetworkDoesNotProduceAnAddress() {
        assertNull(DashboardAddressCore.preferredIpv4(emptyList()) { emptyList() })
    }
}
