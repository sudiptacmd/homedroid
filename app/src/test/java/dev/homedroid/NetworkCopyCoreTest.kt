package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class NetworkCopyCoreTest {
    @Test fun requiresNamedAccountsAndPasswordsForRemoteCopies() {
        val accepted = NetworkCopyCore.credentials(" media-user ", "secret pass")!!
        assertEquals("media-user", accepted.username)
        assertEquals("secret pass", accepted.password)
        assertNull(NetworkCopyCore.credentials("", "password"))
        assertNull(NetworkCopyCore.credentials("guest", "password"))
        assertNull(NetworkCopyCore.credentials("Guest", "password"))
        assertNull(NetworkCopyCore.credentials("user", ""))
        assertNull(NetworkCopyCore.credentials("user", "bad\u0000secret"))
    }

    @Test fun onlyPrivateLanAddresses() {
        for (ip in listOf("10.0.0.1", "172.16.2.3", "172.31.0.1", "192.168.0.1")) {
            val target = NetworkCopyCore.parse("$ip/My USB/Phone_1")!!
            assertEquals(ip, target.host)
            assertEquals("hdd:My USB/Phone_1", target.remote)
        }
        for (bad in listOf("localhost", "127.0.0.1", "169.254.1.1", "172.15.0.1", "172.32.0.1",
            "8.8.8.8", "10.0.0.256", "10.0.0.-1", "10.0.0", "010.0.0.1", "10.0.0.1:445"))
            assertNull(NetworkCopyCore.parse("$bad/disk/device"))
    }

    @Test fun rejectsAmbiguousOrUnsafeNames() {
        for (path in listOf("disk", "disk/", "/folder", "disk/..", "../folder", "disk/one/two",
            "disk/f:ile", "disk/--flag", "disk/x\\y", "disk/abc.", "disk/a\nb"))
            assertNull(NetworkCopyCore.parse("10.0.0.1/$path"))
    }

    @Test fun copyIsOneWayAndLimitedToSharedFolders() {
        val target = NetworkCopyCore.parse("10.0.0.1/disk/device")!!
        for (folder in listOf("Homedroid", "Homedroid backups")) {
            val args = NetworkCopyCore.copy(target, folder)
            assertEquals(listOf("copy", "/mnt/source", "hdd:disk/device/$folder"), args.take(3))
            assertTrue("--min-age" in args)
            assertEquals(folder == "Homedroid backups", "*.hdmove" in args)
            assertFalse(args.any { it.contains("delete") })
        }
        assertThrows(IllegalArgumentException::class.java) { NetworkCopyCore.copy(target, "../DCIM") }
    }
}
