package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShmCoreTest {
    @Test fun bindsHostDirOntoDevShm() {
        assertEquals(listOf("-b", "/data/files/shm/alpine:/dev/shm"), ShmCore.bindArgs(ShmCore.hostDir("/data/files", "alpine")))
    }

    @Test fun pathIsStableAndPerRootfs() {
        assertEquals(ShmCore.hostDir("/data/files/", "img"), ShmCore.hostDir("/data/files", "img"))
        assertNotEquals(ShmCore.hostDir("/data/files", "a"), ShmCore.hostDir("/data/files", "b"))
    }

    @Test fun rootfsNameCannotEscape() {
        val d = ShmCore.hostDir("/f", "../x/y")
        assertTrue(d.startsWith("/f/shm/"))
        assertEquals("/f/shm/.._x_y", d)
        assertEquals("/f/shm/rootfs", ShmCore.hostDir("/f", ""))
    }

    @Test fun shmBindComesAfterDevBind() {
        // Alpine.command emits the /dev bind first, then these args; proot lets the later, deeper bind win.
        val args = listOf("-b", "/dev", "-b", "/proc", "-b", "/sys") + ShmCore.bindArgs("/h/shm/x")
        assertTrue(args.indexOf("/dev") < args.indexOf("/h/shm/x:/dev/shm"))
    }
}
