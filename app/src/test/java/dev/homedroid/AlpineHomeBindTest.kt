package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Test

class AlpineHomeBindTest {
    @Test fun homeIsMountedOnlyWhenAskedFor() {
        assertEquals(listOf("-b", "/data/home:/mnt/homedroid"), Alpine.homeBind("/data/home", true))
        // Modules, images and deployments never get the SSH home (authorized_keys, shell history).
        assertEquals(emptyList<String>(), Alpine.homeBind("/data/home", false))
    }
}
