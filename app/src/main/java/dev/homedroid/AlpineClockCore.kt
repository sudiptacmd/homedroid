package dev.homedroid

/**
 * Pure helpers for checking that the clock inside Alpine agrees with the phone's (issue #258).
 *
 * On some 32-bit phones the guest's time syscalls came back wrong under proot's seccomp
 * acceleration: `date` printed "Jan 0 1900", apk rejected every certificate and every download
 * timed out. The seccomp probe runs `date +%s` in Alpine and compares it with Android's clock, so
 * a phone whose guest clock is broken falls back to proot's plain ptrace mode instead.
 */
object AlpineClockCore {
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
