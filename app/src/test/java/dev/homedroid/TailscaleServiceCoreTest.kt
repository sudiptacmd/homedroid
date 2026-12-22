package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleServiceCoreTest {
    @Test
    fun serviceNamesComeFromModuleIds() {
        assertEquals("svc:homeassistant", TailscaleServiceCore.serviceName("homeassistant"))
        assertEquals("svc:node-red", TailscaleServiceCore.serviceName("node-red"))
        assertNull(TailscaleServiceCore.serviceName("Home Assistant"))
        assertNull(TailscaleServiceCore.serviceName("-bad"))
        assertNull(TailscaleServiceCore.serviceName("a".repeat(64)))
        assertFalse(TailscaleServiceCore.isServiceName("homeassistant"))
        assertTrue(TailscaleServiceCore.isServiceName("svc:homeassistant-2"))
    }

    @Test
    fun anExistingNameAlwaysGetsTheNextSuffix() {
        assertEquals("svc:jellyfin", TailscaleServiceCore.allocateName("jellyfin", emptySet()))
        assertEquals("svc:jellyfin-2", TailscaleServiceCore.allocateName("jellyfin", listOf("svc:jellyfin")))
        assertEquals(
            "svc:jellyfin-3",
            TailscaleServiceCore.allocateName("jellyfin", listOf("svc:jellyfin", "svc:jellyfin-2")),
        )
        // Name normalization accepts MagicDNS hostnames and svc: prefixes alike.
        assertEquals("svc:jellyfin-2", TailscaleServiceCore.allocateName("jellyfin", listOf("JELLYFIN.tail1234.ts.net.")))
        assertNull(TailscaleServiceCore.allocateName("Bad Id", emptySet()))
    }

    @Test
    fun servicesAndDeviceNamesAreParsedForCollisionChecks() {
        val services = TailscaleServiceCore.parseServices(
            """{"vipServices":[{"name":"svc:jellyfin","ports":["tcp:443"]},{"name":"bad"},{"name":"svc:filex-2"}]}""",
        )
        assertEquals(listOf("svc:jellyfin", "svc:filex-2"), services)
        assertEquals(emptyList<String>(), TailscaleServiceCore.parseServices("{}"))
        assertEquals(emptyList<String>(), TailscaleServiceCore.parseServices("not json"))
        val devices = TailscaleServiceCore.parseDevices(
            """{"devices":[{"id":"123","nodeId":"nABC","name":"homedroid","hostname":"homedroid.tail1234.ts.net","addresses":["100.101.102.103"],"tags":["tag:server"]},"bad"]}""",
        )
        assertEquals(1, devices.size)
        assertEquals("nABC", devices[0].approvalId)
        assertEquals(listOf("tag:server"), devices[0].tags)
        val taken = TailscaleServiceCore.takenNames(services, devices)
        assertEquals("svc:jellyfin-2", TailscaleServiceCore.allocateName("jellyfin", taken))
        assertEquals("svc:homedroid-2", TailscaleServiceCore.allocateName("homedroid", taken))
    }

    @Test
    fun thisPhoneIsFoundByHostnameOrTailnetAddress() {
        val devices = TailscaleServiceCore.parseDevices(
            """{"devices":[{"id":"1","nodeId":"n1","hostname":"other.tail1.ts.net","addresses":["100.1.1.1"]},""" +
                """{"id":"2","nodeId":"n2","hostname":"homedroid.tail1.ts.net","addresses":["100.1.1.2"]}]}""",
        )
        assertEquals("n2", TailscaleServiceCore.findDevice(devices, "homedroid", emptyList())?.approvalId)
        assertEquals("n2", TailscaleServiceCore.findDevice(devices, "unknown", listOf("100.1.1.2"))?.approvalId)
        assertNull(TailscaleServiceCore.findDevice(devices, "unknown", emptyList()))
    }

    @Test
    fun approvalAndServiceBodiesMatchTheApi() {
        assertEquals("""{"name":"svc:jellyfin","ports":["tcp:443"]}""", TailscaleServiceCore.createBody("svc:jellyfin"))
        assertEquals("""{"approved":true}""", TailscaleServiceCore.approvalBody())
        assertEquals(true, TailscaleServiceCore.parseApproved("""{"approved":true,"autoApproved":true}"""))
        assertEquals(false, TailscaleServiceCore.parseApproved("""{"approved":false}"""))
        assertNull(TailscaleServiceCore.parseApproved("{}"))
    }

    @Test
    fun localHostCommandsConfigureAdvertiseAndDrain() {
        assertEquals(
            listOf("serve", "--bg", "--yes", "--service=svc:jellyfin", "--https=443", "127.0.0.1:8096"),
            TailscaleServiceCore.configureCommand("svc:jellyfin", 8096),
        )
        assertEquals(listOf("serve", "advertise", "svc:jellyfin"), TailscaleServiceCore.advertiseCommand("svc:jellyfin"))
        assertEquals(listOf("serve", "drain", "svc:jellyfin"), TailscaleServiceCore.drainCommand("svc:jellyfin"))
        // Personal API keys authenticate with Basic (token as user, empty password); OAuth with Bearer.
        assertEquals("Basic dHNrZXktYXBpLWRlbW86", TailscaleServiceCore.authorization("tskey-api-demo"))
        assertEquals("Bearer eyJhbGci", TailscaleServiceCore.authorization(" eyJhbGci "))
        assertEquals("""{"svc:filex":"pending"}""", TailscaleServiceCore.pruneApprovals("""{"svc:jellyfin":"approved","svc:filex":"pending"}""", setOf("svc:filex")))
        assertEquals("{}", TailscaleServiceCore.pruneApprovals("not json", setOf("svc:filex")))
    }

    @Test
    fun serviceUrlUsesTheTailnetMagicDnsSuffix() {
        assertEquals(
            "https://jellyfin.tail1234.ts.net",
            TailscaleServiceCore.serviceUrl("svc:jellyfin", "tail1234.ts.net"),
        )
        assertEquals(
            "https://jellyfin-2.tail1234.ts.net",
            TailscaleServiceCore.serviceUrl("svc:jellyfin-2", "tail1234.ts.net."),
        )
        assertEquals(
            "https://jellyfin.tail1234.ts.net:8443",
            TailscaleServiceCore.serviceUrl("svc:jellyfin", "tail1234.ts.net", 8443),
        )
        assertNull(TailscaleServiceCore.serviceUrl("not-a-service", "tail1234.ts.net"))
        assertNull(TailscaleServiceCore.serviceUrl("svc:jellyfin", ""))
    }
}
