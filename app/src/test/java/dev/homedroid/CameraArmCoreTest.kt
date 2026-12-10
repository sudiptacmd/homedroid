package dev.homedroid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraArmCoreTest {
    private fun rearm(
        enabled: Boolean = true, armed: Boolean = true, running: Boolean = false,
        permitted: Boolean = true, sdk: Int = 35, inForeground: Boolean = true,
    ) = CameraArmCore.shouldRearm(enabled, armed, running, permitted, sdk, inForeground)

    @Test fun armedCameraComesBackWhenTheServerStartsFromTheApp() {
        assertTrue(rearm())
        assertTrue(rearm(sdk = 26))
    }

    @Test fun turnedOffDisabledOrUnpermittedCameraStaysOff() {
        assertFalse(rearm(armed = false))
        assertFalse(rearm(enabled = false))
        assertFalse(rearm(permitted = false))
    }

    @Test fun aRunningCameraIsNotStartedTwice() {
        assertFalse(rearm(running = true))
    }

    @Test fun inTheBackgroundOnlyOlderAndroidCanRearm() {
        assertTrue(rearm(sdk = 29, inForeground = false))
        assertFalse(rearm(sdk = CameraArmCore.FOREGROUND_REQUIRED_FROM, inForeground = false))
        assertFalse(rearm(sdk = 34, inForeground = false))
    }
}
