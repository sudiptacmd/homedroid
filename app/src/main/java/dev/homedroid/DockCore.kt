package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dock mode's logic, kept apart from Android so it can be unit-tested: time formatting, the
 * night-dim schedule, the burn-in pixel-shift path, colour palettes and the vital tiles.
 */
object DockCore {
    // ---- Time ------------------------------------------------------------------------------

    /** The pieces a clock face draws. [suffix] is "AM"/"PM" in 12-hour mode, else empty. */
    data class TimeText(val hours: String, val minutes: String, val seconds: String, val suffix: String)

    fun time(hour24: Int, minute: Int, second: Int, use24h: Boolean): TimeText {
        val h = if (use24h) "%02d".format(Locale.ROOT, hour24) else (if (hour24 % 12 == 0) 12 else hour24 % 12).toString()
        return TimeText(h, "%02d".format(Locale.ROOT, minute), "%02d".format(Locale.ROOT, second),
            if (use24h) "" else if (hour24 < 12) "AM" else "PM")
    }

    /** What TalkBack reads for the clock, e.g. "7:05 PM" or "19:05". */
    fun spoken(hour24: Int, minute: Int, use24h: Boolean): String {
        val t = time(hour24, minute, 0, use24h)
        return if (use24h) "${hour24}:${t.minutes}" else "${t.hours}:${t.minutes} ${t.suffix}"
    }

    // ---- Night dimming ---------------------------------------------------------------------

    const val NIGHT_OFF = "off"
    const val NIGHT_AUTO = "auto"
    const val NIGHT_ALWAYS = "always"

    /**
     * Whether [minuteOfDay] (0..1439) falls in the dim window [start, end). The window may cross
     * midnight (22:00 → 07:00); start == end means no window.
     */
    fun inWindow(minuteOfDay: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> minuteOfDay in start until end
        else -> minuteOfDay >= start || minuteOfDay < end
    }

    fun nightActive(mode: String, minuteOfDay: Int, start: Int, end: Int): Boolean = when (mode) {
        NIGHT_ALWAYS -> true
        NIGHT_AUTO -> inWindow(minuteOfDay, start, end)
        else -> false
    }

    /** "22:00" / "10:00 PM" for a minute of the day. */
    fun clockLabel(minuteOfDay: Int, use24h: Boolean): String {
        val m = ((minuteOfDay % 1440) + 1440) % 1440
        val t = time(m / 60, m % 60, 0, use24h)
        return if (use24h) "${t.hours}:${t.minutes}" else "${t.hours}:${t.minutes} ${t.suffix}"
    }

    // ---- Burn-in protection ----------------------------------------------------------------

    /** Grid positions per axis the content walks through. */
    const val SHIFT_STEPS = 5
    /** One full there-and-back walk, in minutes. */
    const val SHIFT_PERIOD = 2 * (SHIFT_STEPS * SHIFT_STEPS - 1)

    /**
     * The content offset for minute [step]. It walks a 5×5 grid in a serpentine and then back
     * again, so consecutive minutes move by one grid cell only (never a visible jump) and every
     * pixel spends time at every position. Offsets are within ±[amplitude].
     */
    fun burnInOffset(step: Long, amplitude: Int): Pair<Int, Int> {
        val cells = SHIFT_STEPS * SHIFT_STEPS
        val p = Math.floorMod(step, SHIFT_PERIOD.toLong()).toInt()
        val i = if (p < cells) p else SHIFT_PERIOD - p
        val row = i / SHIFT_STEPS
        val col = if (row % 2 == 0) i % SHIFT_STEPS else SHIFT_STEPS - 1 - i % SHIFT_STEPS
        val half = (SHIFT_STEPS - 1) / 2f
        return ((col - half) / half * amplitude).roundToInt() to ((row - half) / half * amplitude).roundToInt()
    }

    // ---- OLED care -------------------------------------------------------------------------

    /** Minutes between layout swaps (clock and tiles trade sides, tiles rotate). */
    const val SWAP_MINUTES = 20

    /** Which arrangement is showing at [epochMinute]: 0, 1, 2, … changing every [period] minutes. */
    fun swapSlot(epochMinute: Long, period: Int = SWAP_MINUTES): Long = Math.floorDiv(epochMinute, period.toLong())

    /** Odd slots mirror the layout: the clock moves right (landscape) or down (portrait). */
    fun mirrored(slot: Long): Boolean = Math.floorMod(slot, 2L) == 1L

    /** Tiles rotate one place per slot, so no tile sits in the same spot for long. */
    fun <T> rotate(items: List<T>, slot: Long): List<T> {
        if (items.size < 2) return items
        val k = Math.floorMod(slot, items.size.toLong()).toInt()
        return items.drop(k) + items.take(k)
    }

    const val SCREEN_OFF_NONE = "off"
    const val SCREEN_OFF_BLANK = "blank"
    const val SCREEN_OFF_SLEEP = "sleep"

    /** After a tap during "screen off" hours or auto-dim, the dock stays fully awake this long. */
    const val WAKE_MINUTES = 1

    /** OLED-care and night settings, as the display schedule needs them. */
    data class Care(
        val enabled: Boolean = true,
        val dimText: Boolean = false,
        /** Dim after this many minutes without a touch; 0 = never. */
        val autoDimMinutes: Int = 10,
        val night: String = NIGHT_AUTO,
        val nightStart: Int = 22 * 60,
        val nightEnd: Int = 7 * 60,
        val screenOff: String = SCREEN_OFF_NONE,
        val offStart: Int = 1 * 60,
        val offEnd: Int = 6 * 60,
    )

    /**
     * What the screen should do now. [level] scales the clock and tile colours (1 = full);
     * [lowLight] also turns the backlight down; [blank] paints everything black; [mayTimeout]
     * lets the system turn the screen off.
     */
    data class Display(val night: Boolean, val level: Float, val lowLight: Boolean, val blank: Boolean, val mayTimeout: Boolean)

    const val DIM_TEXT_LEVEL = 0.7f
    const val AUTO_DIM_LEVEL = 0.5f

    /** The display state at [minuteOfDay], [idleMinutes] after the last touch. */
    fun display(c: Care, minuteOfDay: Int, idleMinutes: Long): Display {
        val night = nightActive(c.night, minuteOfDay, c.nightStart, c.nightEnd)
        val awake = idleMinutes < WAKE_MINUTES
        val offHours = c.screenOff != SCREEN_OFF_NONE && inWindow(minuteOfDay, c.offStart, c.offEnd)
        val blank = offHours && c.screenOff == SCREEN_OFF_BLANK && !awake
        val mayTimeout = offHours && c.screenOff == SCREEN_OFF_SLEEP
        var level = 1f
        var lowLight = night
        if (c.enabled && c.dimText) level *= DIM_TEXT_LEVEL
        if (c.enabled && c.autoDimMinutes > 0 && idleMinutes >= c.autoDimMinutes) { level *= AUTO_DIM_LEVEL; lowLight = true }
        return Display(night, level, lowLight || blank, blank, mayTimeout)
    }

    /** Labels and tile outlines fade after this long without a touch (OLED care). */
    const val CHROME_FADE_SECONDS = 8

    // ---- Colour ----------------------------------------------------------------------------

    /** A curated accent pair: [primary] for hero elements, [secondary] for supporting ones. */
    data class Palette(val id: String, val name: String, val primary: Int, val secondary: Int)

    val PALETTES = listOf(
        Palette("mint", "Mint", 0xFF78E0C5.toInt(), 0xFF3E9C8A.toInt()),
        Palette("ember", "Ember", 0xFFFF9466.toInt(), 0xFFC4553A.toInt()),
        Palette("iris", "Iris", 0xFFB3A6FF.toInt(), 0xFF7466D6.toInt()),
        Palette("tide", "Tide", 0xFF7FCBFF.toInt(), 0xFF3F86C4.toInt()),
        Palette("citrus", "Citrus", 0xFFE3EE73.toInt(), 0xFF9AA83A.toInt()),
        Palette("bloom", "Bloom", 0xFFFF9EBE.toInt(), 0xFFC95D86.toInt()),
        Palette("paper", "Paper", 0xFFECE6DA.toInt(), 0xFF9C958A.toInt()),
    )
    const val DYNAMIC = "dynamic"

    fun palette(id: String): Palette = PALETTES.firstOrNull { it.id == id } ?: PALETTES[0]

    /** Low-light colours: deep reds keep night vision and barely light the room. */
    const val NIGHT_INK = 0xFFB3261E.toInt()
    const val NIGHT_MUTED = 0xFF5C1610.toInt()
    const val NIGHT_ACCENT = 0xFFD0372A.toInt()
    const val NIGHT_SECONDARY = 0xFF7A1D15.toInt()

    /** Mixes [a] into [b] by [t] (0 = b, 1 = a), keeping full opacity. */
    fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int) = ((a shr shift and 0xFF) * t + (b shr shift and 0xFF) * (1 - t)).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** WCAG relative luminance, for checking text contrast. */
    fun luminance(c: Int): Double {
        fun lin(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin(c shr 16 and 0xFF) + 0.7152 * lin(c shr 8 and 0xFF) + 0.0722 * lin(c and 0xFF)
    }

    fun contrast(a: Int, b: Int): Double {
        val (hi, lo) = luminance(a).let { la -> luminance(b).let { lb -> if (la > lb) la to lb else lb to la } }
        return (hi + 0.05) / (lo + 0.05)
    }

    // ---- Weather ---------------------------------------------------------------------------

    /** A city for the weather tile: looked up once, then kept on the phone. */
    data class Place(val name: String, val lat: Double, val lon: Double)

    /**
     * Tracks the weather-city dialog's lookups: opening another dialog supersedes the previous
     * one, and dismissing a dialog invalidates its session, so a delayed lookup cannot overwrite
     * a newer selection or touch a closed dialog.
     */
    class CityLookup {
        private var current = 0
        @Synchronized fun begin(): Int { current += 1; return current }
        @Synchronized fun cancel(session: Int) { if (session == current) current += 1 }
        @Synchronized fun isCurrent(session: Int): Boolean = session == current
        /** Accepts a successful answer once, invalidating the session. */
        @Synchronized fun claim(session: Int): Boolean {
            if (session != current) return false
            current += 1
            return true
        }
    }

    /** What the weather tile shows, from one Open-Meteo forecast. Missing numbers are NaN / -1. */
    data class WeatherInfo(
        val code: Int, val tempC: Double, val humidity: Int, val windKmh: Double,
        val precipMm: Double, val rainChance: Int, val highC: Double, val lowC: Double, val day: Boolean,
    )

    /** A weather condition, named so the screen can show it in the reader's language. */
    enum class Sky {
        CLEAR, MOSTLY_CLEAR, PARTLY_CLOUDY, OVERCAST, FOG, DRIZZLE, RAIN, SNOW, SHOWERS, SNOW_SHOWERS,
        THUNDERSTORM, UNKNOWN,
    }

    /** The condition for a WMO weather code, as short as a tile line allows. */
    fun sky(code: Int): Sky = when (code) {
        0 -> Sky.CLEAR; 1 -> Sky.MOSTLY_CLEAR; 2 -> Sky.PARTLY_CLOUDY; 3 -> Sky.OVERCAST
        45, 48 -> Sky.FOG
        51, 53, 55, 56, 57 -> Sky.DRIZZLE
        61, 63, 65, 66, 67 -> Sky.RAIN
        71, 73, 75, 77 -> Sky.SNOW
        80, 81, 82 -> Sky.SHOWERS
        85, 86 -> Sky.SNOW_SHOWERS
        95, 96, 99 -> Sky.THUNDERSTORM
        else -> Sky.UNKNOWN
    }

    // ---- Tiles -----------------------------------------------------------------------------

    enum class Tile(val id: String, val title: String) {
        SERVER("server", "Server"), BATTERY("battery", "Battery"), CPU("cpu", "CPU"), RAM("ram", "Memory"),
        STORAGE("storage", "Storage"), NETWORK("network", "Network"), WEATHER("weather", "Weather"),
        UPTIME("uptime", "Uptime"), ADDRESS("address", "Dashboard"), TAILSCALE("tailscale", "Tailscale"),
        ALARM("alarm", "Next alarm"), DATE("date", "Date");

        companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
    }

    const val MAX_TILES = 6
    val DEFAULT_TILES = listOf(Tile.SERVER, Tile.BATTERY, Tile.CPU, Tile.RAM, Tile.NETWORK, Tile.ALARM)

    /** Reads a saved "server,battery,…" order: unknown and repeated ids are dropped, at most [MAX_TILES]. */
    fun parseTiles(saved: String?): List<Tile> {
        if (saved == null) return DEFAULT_TILES
        return saved.split(',').mapNotNull { Tile.of(it.trim()) }.distinct().take(MAX_TILES)
    }

    fun saveTiles(tiles: List<Tile>): String = tiles.distinct().take(MAX_TILES).joinToString(",") { it.id }

    /** Moves [tile] one place up ([delta] = -1) or down (+1); out-of-range moves change nothing. */
    fun move(tiles: List<Tile>, tile: Tile, delta: Int): List<Tile> {
        val i = tiles.indexOf(tile)
        val j = i + delta
        if (i < 0 || j !in tiles.indices) return tiles
        return tiles.toMutableList().apply { this[i] = this[j]; this[j] = tile }
    }

    /** Turns [tile] on (appended, if there's room) or off. */
    fun toggle(tiles: List<Tile>, tile: Tile, on: Boolean): List<Tile> = when {
        on && tile !in tiles && tiles.size < MAX_TILES -> tiles + tile
        !on -> tiles - tile
        else -> tiles
    }

    // ---- Storage tiles (any drive or folder) ---------------------------------------------

    /** Free and total space in MB. */
    data class Space(val freeMb: Long, val totalMb: Long)

    /** A tile for one drive or folder: [id] is stable, [label] is shown, [path] is what is measured. */
    data class StorageTile(val id: String, val label: String, val path: String)

    enum class PathProblem { EMPTY, NOT_ABSOLUTE, INVALID }

    /** [path] is the cleaned path when it is usable, else [problem] says why not. */
    class PathCheck(val path: String?, val problem: PathProblem?)

    const val MAX_PATH = 512

    /**
     * Cleans a typed path: trims it, collapses repeated and trailing slashes, and refuses relative
     * paths, "." and ".." segments and control characters. That the folder exists is checked by the
     * caller, off the main thread.
     */
    fun checkPath(raw: String): PathCheck {
        val t = raw.trim()
        if (t.isEmpty()) return PathCheck(null, PathProblem.EMPTY)
        if (!t.startsWith("/")) return PathCheck(null, PathProblem.NOT_ABSOLUTE)
        if (t.length > MAX_PATH || t.any { it.isISOControl() || it == '\\' }) return PathCheck(null, PathProblem.INVALID)
        val parts = t.split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) return PathCheck(null, PathProblem.INVALID)
        return PathCheck("/" + parts.joinToString("/"), null)
    }

    /** The last folder name of [path] ("/storage/ABCD-1234/Media" gives "Media"), or "/" for the root. */
    fun pathLabel(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

    const val MAX_STORAGE_TILES = 4
    const val MAX_LABEL = 40

    /** The tile for [t]: label in capitals, free space, "free of total", in the same three lines as the built-in one. */
    fun storageTile(t: StorageTile, space: Space?, freeOf: (String) -> String, unavailable: String): TileText {
        val label = t.label.take(MAX_LABEL).uppercase(Locale.ROOT)
        if (space == null || space.totalMb <= 0) return TileText(label, "—", unavailable, Tone.NEUTRAL)
        val used = (1f - space.freeMb.toFloat() / space.totalMb).coerceIn(0f, 1f)
        return TileText(label, size(space.freeMb.coerceAtLeast(0)), freeOf(size(space.totalMb)), if (space.freeMb < 2048) Tone.WARN else Tone.OK, used)
    }

    /** Reads the saved storage tiles: malformed entries, bad paths and repeated ids or paths are dropped. */
    fun parseStorageTiles(saved: String?): List<StorageTile> {
        if (saved.isNullOrBlank()) return emptyList()
        val array = try { JSONArray(saved) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<StorageTile>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { Regex("[A-Za-z0-9_-]{1,16}").matches(it) } ?: continue
            val path = checkPath(o.optString("path")).path ?: continue
            if (out.any { it.id == id || it.path == path }) continue
            out += StorageTile(id, o.optString("label").trim().take(MAX_LABEL).ifEmpty { pathLabel(path) }, path)
            if (out.size == MAX_STORAGE_TILES) break
        }
        return out
    }

    fun saveStorageTiles(tiles: List<StorageTile>): String = JSONArray().also { a ->
        for (t in tiles.take(MAX_STORAGE_TILES)) a.put(JSONObject().put("id", t.id).put("label", t.label).put("path", t.path))
    }.toString()

    enum class AddProblem { DUPLICATE, FULL }

    /** The result of [addStorageTile]: the new list, or why nothing was added. */
    class Added(val tiles: List<StorageTile>, val problem: AddProblem?)

    /**
     * Adds a tile for [path] (already cleaned by [checkPath]). [otherTiles] is how many built-in tiles
     * are on; together they stay within [MAX_TILES]. A folder that already has a tile is not added twice.
     */
    fun addStorageTile(tiles: List<StorageTile>, otherTiles: Int, label: String, path: String): Added {
        if (tiles.any { it.path == path }) return Added(tiles, AddProblem.DUPLICATE)
        if (tiles.size >= MAX_STORAGE_TILES || tiles.size + otherTiles >= MAX_TILES) return Added(tiles, AddProblem.FULL)
        val id = generateSequence(1) { it + 1 }.map { "s$it" }.first { n -> tiles.none { it.id == n } }
        return Added(tiles + StorageTile(id, label.trim().take(MAX_LABEL).ifEmpty { pathLabel(path) }, path), null)
    }

    fun removeStorageTile(tiles: List<StorageTile>, id: String) = tiles.filter { it.id != id }

    /** Moves the tile one place up ([delta] = -1) or down (+1); out-of-range moves change nothing. */
    fun moveStorageTile(tiles: List<StorageTile>, id: String, delta: Int): List<StorageTile> {
        val i = tiles.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in tiles.indices) return tiles
        return tiles.toMutableList().apply { this[i] = this[j]; this[j] = tiles[i] }
    }

    /** How many storage tiles fit beside [otherTiles] built-in ones. */
    fun storageRoom(otherTiles: Int, shown: List<StorageTile>): List<StorageTile> =
        shown.take((MAX_TILES - otherTiles).coerceIn(0, MAX_STORAGE_TILES))

    /** Whether two paths name the same folder, ignoring trailing slashes. */
    fun samePath(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')

    enum class Tone { OK, WARN, BAD, NEUTRAL }

    /**
     * One tile as drawn: small caps [label], big [value], a [detail] line, an optional [extra]
     * line (the weather tile fits wind and rain there) and an optional 0..1 bar.
     */
    data class TileText(
        val label: String, val value: String, val detail: String, val tone: Tone,
        val progress: Float = -1f, val extra: String = "",
    )

    /**
     * The weather tile's words, already resolved from the app's resources (and formatted with
     * their arguments), so this file needs no Android resources.
     */
    data class WeatherWords(
        val label: String = "", val chooseCity: String = "", val waitingFor: String = "",
        val condition: String = "", val rain: String = "", val wind: String = "", val precip: String = "",
    )

    /** Everything the tiles show, sampled off the main thread. Unknown values are -1 / null. */
    data class Snapshot(
        val serverActive: Boolean = false,
        val serverRunning: Boolean = false,
        val servicesRunning: Int = 0,
        val servicesTotal: Int = 0,
        val attention: Int = 0,
        val battery: Int = -1,
        val charging: Boolean = false,
        val batteryTempC: Float = Float.NaN,
        val cpuPercent: Double = -1.0,
        val cores: Int = 0,
        val cpuTempC: Double? = null,
        val ramFreeMb: Long = -1,
        val ramTotalMb: Long = -1,
        val storageFreeMb: Long = -1,
        val storageTotalMb: Long = -1,
        /** Free and total space of each [StorageTile], by [StorageTile.id]; a missing entry means unreadable. */
        val storageTiles: Map<String, Space> = emptyMap(),
        val rxBps: Long = -1,
        val txBps: Long = -1,
        val uptimeS: Long = -1,
        val ip: String? = null,
        val port: Int = 8800,
        val tailscaleEnabled: Boolean = false,
        val tailscaleState: String? = null,
        val tailscalePeersOnline: Int = 0,
        val alarmLabel: String? = null,
        val alarmDetail: String? = null,
        val dateValue: String = "",
        val dateDetail: String = "",
        val weatherPlace: String = "",
        val weather: WeatherInfo? = null,
    )

    fun tile(t: Tile, s: Snapshot, words: WeatherWords = WeatherWords()): TileText = when (t) {
        Tile.SERVER -> when {
            s.serverRunning && s.attention > 0 -> TileText("SERVER", "Online", "${s.attention} need${if (s.attention == 1) "s" else ""} attention", Tone.WARN)
            s.serverRunning -> TileText("SERVER", "Online",
                if (s.servicesTotal == 0) "No services on" else "${s.servicesRunning} of ${s.servicesTotal} running", Tone.OK)
            s.serverActive -> TileText("SERVER", "Starting", "Bringing services up", Tone.WARN)
            else -> TileText("SERVER", "Stopped", "Open the app to start", Tone.NEUTRAL)
        }
        Tile.BATTERY -> if (s.battery < 0) TileText("BATTERY", "—", "Unavailable", Tone.NEUTRAL) else {
            val temp = if (s.batteryTempC.isNaN() || s.batteryTempC <= 0f) "" else " · ${s.batteryTempC.roundToInt()} °C"
            val state = when { s.charging && s.battery >= 100 -> "Full"; s.charging -> "Charging"; else -> "On battery" }
            val tone = when {
                !s.batteryTempC.isNaN() && s.batteryTempC >= 45f -> Tone.BAD
                s.battery <= 15 && !s.charging -> Tone.WARN
                else -> Tone.OK
            }
            TileText("BATTERY", "${s.battery}%", state + temp, tone, s.battery / 100f)
        }
        Tile.CPU -> if (s.cpuPercent < 0) TileText("CPU", "—", "Measuring…", Tone.NEUTRAL) else {
            val temp = s.cpuTempC?.let { " · ${it.roundToInt()} °C" }.orEmpty()
            TileText("CPU", "${s.cpuPercent.roundToInt()}%", "${s.cores} cores$temp",
                if (s.cpuPercent >= 85 || (s.cpuTempC ?: 0.0) >= 70) Tone.WARN else Tone.OK, (s.cpuPercent / 100).toFloat())
        }
        Tile.RAM -> if (s.ramTotalMb <= 0) TileText("MEMORY", "—", "Unavailable", Tone.NEUTRAL) else {
            val used = (s.ramTotalMb - s.ramFreeMb).coerceAtLeast(0)
            val pct = used * 100 / s.ramTotalMb
            TileText("MEMORY", "$pct%", "${size(used)} of ${size(s.ramTotalMb)}", if (pct >= 90) Tone.WARN else Tone.OK, pct / 100f)
        }
        Tile.STORAGE -> if (s.storageTotalMb <= 0) TileText("STORAGE", "—", "Unavailable", Tone.NEUTRAL) else {
            val used = 1f - s.storageFreeMb.toFloat() / s.storageTotalMb
            TileText("STORAGE", size(s.storageFreeMb), "free of ${size(s.storageTotalMb)}",
                if (s.storageFreeMb < 2048) Tone.WARN else Tone.OK, used)
        }
        Tile.NETWORK -> if (s.rxBps < 0) TileText("NETWORK", "—", "Measuring…", Tone.NEUTRAL)
            else TileText("NETWORK", "↓ ${rate(s.rxBps)}", "↑ ${rate(s.txBps)}", Tone.NEUTRAL)
        Tile.WEATHER -> {
            val w = s.weather
            when {
                w == null && s.weatherPlace.isBlank() -> TileText(words.label, "—", words.chooseCity, Tone.NEUTRAL)
                w == null -> TileText(words.label, "—", words.waitingFor, Tone.NEUTRAL)
                else -> TileText(
                    if (s.weatherPlace.isBlank()) words.label else s.weatherPlace.uppercase(Locale.ROOT),
                    "${w.tempC.roundToInt()}°",
                    if (words.condition.isEmpty()) "${w.humidity}%" else "${words.condition} · ${w.humidity}%",
                    if (w.code >= 95 || w.tempC >= 35 || w.tempC <= -20) Tone.WARN else Tone.NEUTRAL,
                    extra = listOfNotNull(
                        words.wind.ifEmpty { null },
                        when {
                            words.rain.isNotEmpty() -> words.rain
                            words.precip.isNotEmpty() -> words.precip
                            else -> null
                        },
                    ).joinToString(" · "),
                )
            }
        }
        Tile.UPTIME -> if (s.uptimeS < 0) TileText("UPTIME", "—", "", Tone.NEUTRAL) else TileText("UPTIME", uptime(s.uptimeS), "since last boot", Tone.NEUTRAL)
        Tile.ADDRESS -> if (s.ip == null) TileText("DASHBOARD", "Offline", "No network connection", Tone.WARN)
            else TileText("DASHBOARD", s.ip, "port ${s.port}", if (s.serverRunning) Tone.OK else Tone.NEUTRAL)
        Tile.TAILSCALE -> when {
            !s.tailscaleEnabled -> TileText("TAILSCALE", "Off", "Not set up", Tone.NEUTRAL)
            s.tailscaleState == "Running" -> TileText("TAILSCALE", "Connected",
                "${s.tailscalePeersOnline} peer${if (s.tailscalePeersOnline == 1) "" else "s"} online", Tone.OK)
            s.tailscaleState == "NeedsLogin" || s.tailscaleState == "NeedsMachineAuth" -> TileText("TAILSCALE", "Sign in", "Approve this phone", Tone.WARN)
            s.tailscaleState == null -> TileText("TAILSCALE", "—", "Checking…", Tone.NEUTRAL)
            else -> TileText("TAILSCALE", s.tailscaleState.ifEmpty { "Stopped" }, if (s.serverRunning) "Starting" else "Server stopped", Tone.NEUTRAL)
        }
        Tile.ALARM -> if (s.alarmLabel == null) TileText("NEXT ALARM", "None", "No alarm set", Tone.NEUTRAL)
            else TileText("NEXT ALARM", s.alarmLabel, s.alarmDetail.orEmpty(), Tone.NEUTRAL)
        Tile.DATE -> TileText("TODAY", s.dateValue, s.dateDetail, Tone.NEUTRAL)
    }

    /** "512 MB", "3.4 GB", "1.2 TB". */
    fun size(mb: Long): String = when {
        mb >= 1024L * 1024 -> "%.1f TB".format(Locale.ROOT, mb / 1048576.0)
        mb >= 10 * 1024 -> "${(mb / 1024.0).roundToInt()} GB"
        mb >= 1024 -> "%.1f GB".format(Locale.ROOT, mb / 1024.0)
        else -> "$mb MB"
    }

    /** "0 B/s", "820 B/s", "14 KB/s", "1.2 MB/s". */
    fun rate(bps: Long): String = when {
        bps >= 10L shl 20 -> "${bps shr 20} MB/s"
        bps >= 1L shl 20 -> "%.1f MB/s".format(Locale.ROOT, bps / 1048576.0)
        bps >= 1024 -> "${bps shr 10} KB/s"
        else -> "${bps.coerceAtLeast(0)} B/s"
    }

    /** "42m", "5h 12m", "3d 4h". */
    fun uptime(s: Long): String {
        val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
        return when { d > 0 -> "${d}d ${h}h"; h > 0 -> "${h}h ${m}m"; else -> "${m}m" }
    }

    /** Server line for faces that summarise it (Mono, Ring). */
    fun serverLine(s: Snapshot): String = tile(Tile.SERVER, s).let { "${it.value.lowercase()} · ${it.detail.lowercase()}" }

    /** Tile grid shape: columns × rows for [n] tiles in a [landscape] or portrait area. */
    fun grid(n: Int, landscape: Boolean): Pair<Int, Int> {
        if (n <= 0) return 0 to 0
        val cols = if (landscape) (if (n <= 3) 1 else 2) else (if (n <= 2) n else if (n <= 4) 2 else 3)
        return cols to (n + cols - 1) / cols
    }
}
