package dev.homedroid

/**
 * Pure rules for the resource guard: how full the phone's RAM and storage may get before Homedroid
 * warns about it, how often the warning repeats, how often it re-checks, and which work is refused
 * once it is critically full. A phone that runs out of RAM or storage mid-write can die and take the
 * server with it, so installs and updates stop at [CRITICAL_PCT]. It also decides when the RAM panic
 * restart restarts the modules the user marked, with hysteresis and a cooldown so a phone hovering at
 * the threshold cannot restart them in a loop. No Android imports; [ServerService] ticks it and
 * notifies, [Dashboard] refuses batch updates with it, and the dashboard banner shows the same
 * shares. RAM and storage share one set of thresholds because both kill the phone the same way:
 * by having no room left for the write that is already in flight.
 */
object ResourceGuardCore {
    /** Used share (percent) from which the dashboard banner and the phone notification warn. */
    const val WARN_PCT = 90

    /** Used share (percent) at which new installs and updates are refused. */
    const val CRITICAL_PCT = 95

    /** The notification repeats at most this often while the level stays WARN or CRITICAL. */
    const val REPEAT_MS = 30 * 60_000L

    /**
     * The panic restart triggers at most once per this window, so a module that needs more memory than
     * it frees is not cycled over and over while RAM stays critically full.
     */
    const val PANIC_COOLDOWN_MS = 5 * 60_000L

    enum class Level { OK, WARN, CRITICAL }

    /**
     * Percent of [totalMb] that is used, clamped to 0–100; null when the reading is not usable
     * (no total, or a negative free share from a quirk of the storage reporting).
     */
    fun usedPct(freeMb: Long, totalMb: Long): Double? =
        if (totalMb > 0 && freeMb >= 0) 100.0 * (totalMb - freeMb).coerceIn(0, totalMb) / totalMb else null

    fun level(freeMb: Long, totalMb: Long): Level {
        val pct = usedPct(freeMb, totalMb) ?: return Level.OK
        return when {
            pct >= CRITICAL_PCT -> Level.CRITICAL
            pct >= WARN_PCT -> Level.WARN
            else -> Level.OK
        }
    }

    /**
     * Whether to notify now: on any change of level inside the warning range (including the first
     * warning), and at most once per [REPEAT_MS] while the level stays the same. Never at OK.
     * A clock set back counts as due, like [BatteryGuardCore.due].
     */
    fun shouldNotify(level: Level, last: Level?, lastAt: Long, now: Long): Boolean {
        if (level == Level.OK) return false
        if (last != level) return true
        return now - lastAt >= REPEAT_MS || now < lastAt
    }

    /** Whether new installs and updates are refused at this level. */
    fun blocksNewWork(level: Level) = level == Level.CRITICAL

    /**
     * How long until the next guard check, in seconds. RAM at WARN or CRITICAL is re-checked every 15 s
     * because a 10 GB phone at 90–95% used can OOM within 15–30 s, and the panic restart must land
     * before then; [storageLevel] only matters for warning cadence, not for imminent death, so it
     * keeps the ordinary 60 s.
     */
    fun nextCheckSeconds(ramLevel: Level, storageLevel: Level): Long = when {
        ramLevel != Level.OK -> 15L
        else -> 60L
    }

    /**
     * Where the panic restart stands: [armed] while it may still fire, and [lastAt] (elapsed realtime)
     * of the last firing, kept for [PANIC_COOLDOWN_MS].
     */
    data class PanicState(val armed: Boolean = true, val lastAt: Long = 0L)

    data class PanicDecision(val trigger: Boolean, val next: PanicState)

    /**
     * Whether this tick restarts the marked modules, and the state to remember afterwards.
     *
     * Only CRITICAL reaches here armed: WARN deliberately does not re-arm, so a phone oscillating
     * between 94.5% and 95.1% cannot restart its modules on every crossing. OK re-arms for a new
     * episode. CRITICAL with nothing to restart leaves the state alone, so marking a module while RAM
     * is still critically full triggers on the next tick instead of waiting for the level to drop first.
     * A clock set back counts as due, like [shouldNotify].
     */
    fun decidePanicRestart(level: Level, state: PanicState, hasTargets: Boolean, now: Long): PanicDecision = when {
        level == Level.OK -> PanicDecision(false, state.copy(armed = true))
        level == Level.WARN -> PanicDecision(false, state)
        !hasTargets -> PanicDecision(false, state)
        !state.armed -> PanicDecision(false, state)
        state.lastAt == 0L || now - state.lastAt >= PANIC_COOLDOWN_MS || now < state.lastAt ->
            PanicDecision(true, PanicState(armed = false, lastAt = now))
        else -> PanicDecision(false, state)
    }

    /**
     * The modules the panic restart may cycle: installed, marked by the user, not switched off, not
     * paused by a running job, and — when [runningServices] is given — actually running at least one
     * of its services (a stopped module holds no memory to free).
     *
     * Pure filtering so "which modules does the panic restart cycle" is testable without Android;
     * [ServerService] supplies [servicesOf] from each app's `serviceNames`, restarts the surviving
     * services and notifies.
     */
    fun panicStopTargets(
        installed: Collection<String>,
        disabled: Set<String>,
        marked: Set<String>,
        paused: Set<String> = emptySet(),
        runningServices: Set<String>? = null,
        servicesOf: (String) -> Collection<String> = { emptyList() },
    ): List<String> = installed.filter { id ->
        id in marked && id !in disabled && id !in paused &&
            (runningServices == null || servicesOf(id).any(runningServices::contains))
    }

    /**
     * The refusal message shared by single jobs, batch updates and the dashboard endpoint when
     * [blocksNewWork] pauses new installs and updates, naming whichever resources are critically
     * full so the user knows which one to free.
     */
    fun blockedMessage(memoryCritical: Boolean, storageCritical: Boolean): String {
        val what = when {
            memoryCritical && storageCritical -> "Memory and storage are"
            memoryCritical -> "Memory is"
            else -> "Storage is"
        }
        return "$what at least $CRITICAL_PCT% used: new installs and updates are paused until you free space"
    }
}
