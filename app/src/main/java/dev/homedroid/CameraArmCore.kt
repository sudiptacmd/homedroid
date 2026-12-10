package dev.homedroid

/**
 * When IPCam may be armed again without a tap: the person armed it on the phone, has not turned it
 * off since, and the server came back (a restart, a stop and start, or a reboot). Pure, no Android
 * imports; [CameraService.rearm] supplies the device state.
 */
object CameraArmCore {
    /**
     * From Android 11 a camera or microphone foreground service started while no screen of the app
     * is in front gets no camera or microphone (Android 14 refuses to start it at all), so after a
     * reboot on those versions the camera comes back when Homedroid is next opened.
     */
    const val FOREGROUND_REQUIRED_FROM = 30

    fun shouldRearm(
        enabled: Boolean,
        armed: Boolean,
        running: Boolean,
        permitted: Boolean,
        sdk: Int,
        inForeground: Boolean,
    ): Boolean = enabled && armed && !running && permitted && (inForeground || sdk < FOREGROUND_REQUIRED_FROM)
}
