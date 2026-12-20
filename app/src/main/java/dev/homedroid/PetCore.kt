package dev.homedroid

import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The dock companion's logic, kept apart from Android so it can be unit-tested: needs that
 * decay with real time, mood and pose choice, colour mapping (night, dimming, accent tint),
 * and the small animation curves. Nothing here runs in the background: the state is brought up
 * to date from timestamps whenever the dock is open.
 */
object PetCore {
    enum class Pose(val id: String) {
        SIT("sit"), LIE("lie"), SLEEP("sleep"), PLAY("play"), HUNGRY("hungry"), WORRIED("worried");
        companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: SIT }
    }

    enum class Mood { HAPPY, CONTENT, MEH, HUNGRY, SLEEPY, WORRIED, SLEEPING }

    /** A coat's colours, as ARGB: base, patch 1, patch 2, shade (belly shadow) and light (paws). */
    enum class Coat(val id: String, val w: Int, val o: Int, val b: Int, val s: Int, val l: Int) {
        CALICO("calico", 0xFFF6ECDD.toInt(), 0xFFF2A24B.toInt(), 0xFF3D3640.toInt(), 0xFFE2D3BC.toInt(), 0xFFFFF8EE.toInt()),
        TABBY("tabby", 0xFFFFE9C7.toInt(), 0xFFE8892F.toInt(), 0xFFB3601F.toInt(), 0xFFE8CFA3.toInt(), 0xFFFFF3DE.toInt()),
        GREY("grey", 0xFFEEF1F5.toInt(), 0xFFAAB3C0.toInt(), 0xFF5D6674.toInt(), 0xFFD5DAE2.toInt(), 0xFFF8FAFC.toInt()),
        BLACK("black", 0xFF6A6470.toInt(), 0xFF4A4452.toInt(), 0xFF2E2934.toInt(), 0xFF575160.toInt(), 0xFF7C7686.toInt());
        companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: CALICO }
    }

    // ---- State -----------------------------------------------------------------------------

    /** Needs run 0..100. [lastUpdateMs] == 0 means "never updated" (a new pet). */
    data class State(
        val hunger: Double = 80.0,
        val mood: Double = 80.0,
        val energy: Double = 80.0,
        val lastUpdateMs: Long = 0L,
        val lastPlayMs: Long = 0L,
        val lastFeedMs: Long = 0L,
        /** Edge detection: the charging bonus applies only when this goes false -> true. */
        val wasCharging: Boolean = false,
    )

    /** What the dock knows about the phone and server right now. */
    data class Inputs(
        val charging: Boolean = false,
        val battery: Int = -1,
        val serverActive: Boolean = false,
        val serverRunning: Boolean = false,
        val attention: Int = 0,
        val night: Boolean = false,
        /** When false the server never affects the pet. */
        val serverTie: Boolean = true,
    )

    const val HUNGER_MIN_PER_POINT = 20.0
    const val MOOD_MIN_PER_POINT = 30.0
    const val ENERGY_MIN_PER_POINT = 45.0
    /** A healthy server lifts the mood by one point per this many minutes, net of the normal decay. */
    const val SERVER_BONUS_MIN_PER_POINT = 20.0
    const val NIGHT_REST_MIN_PER_POINT = 10.0
    const val LOW_BATTERY = 15
    const val CHARGE_FEED = 30.0
    const val SNACK_FEED = 20.0
    const val PLAY_MOOD = 10.0
    const val PLAY_COOLDOWN_MS = 30_000L
    const val FEED_COOLDOWN_MS = 600_000L
    const val MAX_CATCHUP_MIN = 3 * 24 * 60.0
    const val HUNGRY_BELOW = 30.0
    const val SLEEPY_BELOW = 25.0
    const val MEH_BELOW = 40.0
    const val HAPPY_FROM = 70.0
    /** How long a tap keeps the cat playing, and a snack keeps it sitting. */
    const val PLAY_SHOW_MS = 60_000L
    const val FEED_SHOW_MS = 20_000L
    /** Poses are re-picked in slots this long. */
    const val POSE_SLOT_MINUTES = 15L

    private fun c(v: Double) = v.coerceIn(0.0, 100.0)

    fun serverHealthy(i: Inputs) = i.serverTie && i.serverRunning && i.attention == 0

    /** Brings [s] up to [nowMs]: decays the needs by the elapsed time, then applies [i]. Same time and inputs: no change. */
    fun step(s: State, i: Inputs, nowMs: Long): State {
        if (s.lastUpdateMs <= 0L || nowMs < s.lastUpdateMs) return s.copy(lastUpdateMs = nowMs, wasCharging = i.charging)
        val min = ((nowMs - s.lastUpdateMs) / 60_000.0).coerceAtMost(MAX_CATCHUP_MIN)
        var hunger = s.hunger - min / HUNGER_MIN_PER_POINT
        var mood = s.mood - min / MOOD_MIN_PER_POINT
        if (serverHealthy(i)) mood += min / SERVER_BONUS_MIN_PER_POINT
        val lowBattery = i.battery in 0 until LOW_BATTERY && !i.charging
        var energy = when {
            i.night -> s.energy + min / NIGHT_REST_MIN_PER_POINT
            lowBattery -> s.energy - 3 * min / ENERGY_MIN_PER_POINT
            else -> s.energy - min / ENERGY_MIN_PER_POINT
        }
        if (i.charging && !s.wasCharging) hunger += CHARGE_FEED
        return s.copy(hunger = c(hunger), mood = c(mood), energy = c(energy), lastUpdateMs = nowMs, wasCharging = i.charging)
    }

    fun canFeed(s: State, nowMs: Long) = nowMs - s.lastFeedMs >= FEED_COOLDOWN_MS || s.lastFeedMs <= 0L
    fun canPlay(s: State, nowMs: Long) = nowMs - s.lastPlayMs >= PLAY_COOLDOWN_MS || s.lastPlayMs <= 0L

    /** A snack: hunger up, with a cooldown. Returns [s] unchanged while cooling down. */
    fun feed(s: State, nowMs: Long): State =
        if (!canFeed(s, nowMs)) s else s.copy(hunger = c(s.hunger + SNACK_FEED), lastFeedMs = nowMs)

    /** Play: mood up a little, energy down a little, with a cooldown. */
    fun play(s: State, nowMs: Long): State =
        if (!canPlay(s, nowMs)) s else s.copy(mood = c(s.mood + PLAY_MOOD), energy = c(s.energy - 2), lastPlayMs = nowMs)

    fun mood(s: State, i: Inputs): Mood = when {
        i.night || s.energy <= 10.0 || (s.hunger <= 0.0 && s.mood <= 0.0 && s.energy <= 0.0) -> Mood.SLEEPING
        i.serverTie && i.attention > 0 -> Mood.WORRIED
        s.hunger < HUNGRY_BELOW -> Mood.HUNGRY
        s.energy < SLEEPY_BELOW -> Mood.SLEEPY
        s.mood < MEH_BELOW -> Mood.MEH
        s.mood >= HAPPY_FROM -> Mood.HAPPY
        else -> Mood.CONTENT
    }

    /** A number 0..99 that is the same for everyone within one pose slot, so the pose changes every [POSE_SLOT_MINUTES]. */
    fun poseRandom(nowMs: Long): Int {
        val slot = Math.floorDiv(nowMs, POSE_SLOT_MINUTES * 60_000L)
        var x = slot * 0x2545F4914F6CDD1DL
        x = x xor (x ushr 31)
        x *= 0x5DEECE66DL
        x = x xor (x ushr 29)
        return Math.floorMod(x, 100L).toInt()
    }

    /** The idle pose for a mood. [random] is 0..99; [vary] false always sits (or the mood's fixed pose). */
    fun pickPose(mood: Mood, random: Int, vary: Boolean = true): Pose = when (mood) {
        Mood.SLEEPING, Mood.SLEEPY -> Pose.SLEEP
        Mood.HUNGRY -> Pose.HUNGRY
        Mood.WORRIED -> Pose.WORRIED
        Mood.MEH -> if (vary) Pose.LIE else Pose.SIT
        Mood.HAPPY -> if (!vary) Pose.SIT else when { random < 40 -> Pose.SIT; random < 70 -> Pose.PLAY; else -> Pose.LIE }
        Mood.CONTENT -> if (!vary) Pose.SIT else when { random < 50 -> Pose.LIE; random < 90 -> Pose.SIT; else -> Pose.PLAY }
    }

    /** What to show: a recent tap or snack overrides the idle pose while the mood allows it. */
    fun pose(mood: Mood, s: State, nowMs: Long, vary: Boolean): Pose {
        if (mood == Mood.SLEEPING || mood == Mood.SLEEPY) return Pose.SLEEP
        if (s.lastPlayMs > 0 && nowMs - s.lastPlayMs in 0 until PLAY_SHOW_MS) return Pose.PLAY
        if (s.lastFeedMs > 0 && nowMs - s.lastFeedMs in 0 until FEED_SHOW_MS && mood == Mood.HUNGRY) return Pose.SIT
        return pickPose(mood, poseRandom(nowMs), vary)
    }

    // ---- Settings values -------------------------------------------------------------------

    const val MAX_NAME = 16
    const val DEFAULT_NAME = "Mochi"

    /** Trims, drops control characters and cuts to [MAX_NAME]; an empty name becomes [DEFAULT_NAME]. */
    fun cleanName(raw: String?): String {
        val s = (raw ?: "").filter { !it.isISOControl() }.trim()
        return s.take(MAX_NAME).trim().ifEmpty { DEFAULT_NAME }
    }

    // ---- Persistence -----------------------------------------------------------------------

    private fun fmt(d: Double) = String.format(Locale.ROOT, "%.3f", d)

    fun serialize(s: State): String =
        listOf("1", fmt(s.hunger), fmt(s.mood), fmt(s.energy), s.lastUpdateMs, s.lastPlayMs, s.lastFeedMs, if (s.wasCharging) 1 else 0).joinToString(";")

    /** Tolerant: anything unreadable gives the defaults, and numbers are clamped. */
    fun parse(raw: String?): State {
        val p = raw?.split(';') ?: return State()
        if (p.size < 8 || p[0] != "1") return State()
        return try {
            State(
                hunger = c(p[1].toDouble().takeIf { it.isFinite() } ?: 80.0),
                mood = c(p[2].toDouble().takeIf { it.isFinite() } ?: 80.0),
                energy = c(p[3].toDouble().takeIf { it.isFinite() } ?: 80.0),
                lastUpdateMs = p[4].toLong().coerceAtLeast(0), lastPlayMs = p[5].toLong().coerceAtLeast(0),
                lastFeedMs = p[6].toLong().coerceAtLeast(0), wasCharging = p[7] == "1",
            )
        } catch (_: NumberFormatException) { State() }
    }

    // ---- Colour ----------------------------------------------------------------------------

    /**
     * How colours are shown: [night] turns every colour into a red of the same brightness, [level]
     * (1 = full) is the dock's dimming, and with [fullColour] off the pet is tinted with [accent].
     */
    data class Look(val night: Boolean = false, val level: Float = 1f, val fullColour: Boolean = true, val accent: Int = 0xFF4FD1A5.toInt())

    private fun lum(argb: Int): Double =
        (0.3 * ((argb shr 16) and 0xFF) + 0.59 * ((argb shr 8) and 0xFF) + 0.11 * (argb and 0xFF)) / 255.0

    private fun rgb(a: Int, r: Double, g: Double, b: Double): Int =
        (a shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)

    /** [argb] as it should be drawn under [look]. Alpha is kept. */
    fun mapColor(argb: Int, look: Look): Int {
        val a = (argb ushr 24) and 0xFF
        val l = lum(argb)
        val level = look.level.coerceIn(0f, 1f).toDouble()
        return when {
            look.night -> { val v = 28 + l * 118; rgb(a, v * level, v * 0.06 * level, v * 0.05 * level) }
            !look.fullColour -> {
                val k = (0.3 + 0.7 * l) * level
                rgb(a, ((look.accent shr 16) and 0xFF) * k, ((look.accent shr 8) and 0xFF) * k, (look.accent and 0xFF) * k)
            }
            else -> rgb(a, ((argb shr 16) and 0xFF) * level, ((argb shr 8) and 0xFF) * level, (argb and 0xFF) * level)
        }
    }

    // ---- Animation curves (t in seconds) -----------------------------------------------------

    const val BREATH_PERIOD = 4.5
    const val BLINK_PERIOD = 5.0
    const val TAIL_PERIOD = 2.6

    /** Vertical scale of the body: 1.0 .. 1.025, smooth. */
    fun breath(t: Double): Double = 1.0 + 0.0125 * (1 - cos(2 * PI * t / BREATH_PERIOD))

    /** Eye height: 0.1 for 0.3 s at the end of every [BLINK_PERIOD], otherwise 1. */
    fun blink(t: Double): Double = if (Math.floorMod(((t % BLINK_PERIOD + BLINK_PERIOD) % BLINK_PERIOD * 1000).toLong(), 5000L) in 4550L until 4850L) 0.1 else 1.0

    /** Tail swing in degrees, -10 .. 14. */
    fun tail(t: Double): Double = 2.0 + 12.0 * sin(2 * PI * t / TAIL_PERIOD)

    /** Opacity of the n-th "Z" (0..2): breathes between 0.55 and 1, each a little later than the last. */
    fun zAlpha(t: Double, n: Int): Double = 0.775 + 0.225 * cos(2 * PI * (t - 0.6 * n) / 3.0)
}
