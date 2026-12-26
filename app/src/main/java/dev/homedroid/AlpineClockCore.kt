package dev.homedroid

/** Check that the clock inside Alpine agrees with the phone's (issues #258, #203). */
object AlpineClockCore {
    /**
     * Plain ptrace sees syscalls, but libc can read the clock entirely in the vDSO.
     * On armv7 only, try hiding it if plain ptrace also fails. Keep the old fallback
     * when nothing passes, including when the shell itself cannot start.
     */
    fun selectFlags(armv7: Boolean, probe: (Map<String, String>) -> Boolean): Map<String, String> {
        if (probe(emptyMap())) return emptyMap()
        val plain = mapOf("PROOT_NO_SECCOMP" to "1")
        if (!armv7 || probe(plain)) return plain
        val syscallOnly = plain + ("PROOT_NO_VDSO" to "1")
        return if (probe(syscallOnly)) syscallOnly else plain
    }

    /** The guest and host clocks are one clock, so they only differ by seconds; a day is generous. */
    const val MAX_SKEW_SECONDS = 24 * 60 * 60L

    /** The epoch seconds on the last line of [output] that is a plain integer, or null. */
    fun parseEpoch(output: String): Long? =
        output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            ?.takeIf { line -> line.all { it in '0'..'9' } && line.length <= 18 }
            ?.toLongOrNull()

    /** Whether [guestEpochSeconds] is within [MAX_SKEW_SECONDS] of [hostMillis]. */
    fun isSane(guestEpochSeconds: Long?, hostMillis: Long): Boolean {
        if (guestEpochSeconds == null) return false
        val skew = guestEpochSeconds - hostMillis / 1000
        return skew in -MAX_SKEW_SECONDS..MAX_SKEW_SECONDS
    }

    /** The probe passes when the shell exited cleanly and the guest clock agrees with the host. */
    fun probePassed(exitCode: Int, output: String, hostMillis: Long): Boolean =
        exitCode == 0 && isSane(parseEpoch(output), hostMillis)
}
