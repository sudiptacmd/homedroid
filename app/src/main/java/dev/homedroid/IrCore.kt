package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Parsing and validation for the IR blaster ([IrBlaster]), kept free of Android so it can be tested.
 * A signal is a carrier frequency plus alternating on/off durations in microseconds, starting with "on",
 * exactly what `ConsumerIrManager.transmit` takes.
 */
object IrCore {
    /** Carrier frequency range assumed when the emitter doesn't report its ranges. */
    val DEFAULT_RANGE = 30_000..60_000
    const val MAX_PATTERN = 1024
    const val MIN_US = 1
    const val MAX_US = 1_000_000
    /** Longest whole signal, in microseconds (2 s). */
    const val MAX_TOTAL_US = 2_000_000L
    private const val MAX_PRONTO_CHARS = 24_000
    /** Pronto counts carrier cycles in units of this many microseconds per clock tick. */
    private const val PRONTO_CLOCK_US = 0.241246

    class Signal(val frequency: Int, val pattern: IntArray) {
        override fun equals(other: Any?) = other is Signal && frequency == other.frequency && pattern.contentEquals(other.pattern)
        override fun hashCode() = 31 * frequency + pattern.contentHashCode()
        val totalMicros: Long get() = pattern.sumOf { it.toLong() }
    }

    private fun fail(message: String): Result<Signal> = Result.failure(IllegalArgumentException(message))

    /** The emitter's ranges as flat (min, max) pairs, or the default range when none are reported. */
    fun ranges(flat: IntArray?): List<IntRange> {
        val list = if (flat == null) emptyList() else (0 until flat.size / 2).map { flat[2 * it]..flat[2 * it + 1] }.filter { !it.isEmpty() }
        return list.ifEmpty { listOf(DEFAULT_RANGE) }
    }

    fun inRanges(frequency: Int, ranges: List<IntRange>) = ranges.any { frequency in it }

    /** Checks a signal against the limits; null when it can be sent, otherwise what is wrong. */
    fun check(frequency: Int, pattern: IntArray, ranges: List<IntRange>): String? {
        if (!inRanges(frequency, ranges)) {
            return "The frequency must be within the emitter's range: " + ranges.joinToString(", ") { "${it.first}–${it.last} Hz" }
        }
        if (pattern.isEmpty()) return "The pattern is empty"
        if (pattern.size > MAX_PATTERN) return "The pattern can have at most $MAX_PATTERN values"
        if (pattern.any { it < MIN_US || it > MAX_US }) return "Each pattern value must be $MIN_US–$MAX_US microseconds"
        if (pattern.sumOf { it.toLong() } > MAX_TOTAL_US) return "The whole signal can last at most ${MAX_TOTAL_US / 1_000_000} seconds"
        return null
    }

    /**
     * A learned Pronto hex code ("0000 006D 0022 0002 …"): four-digit hex words separated by spaces.
     * Only the learned format (0000) is supported. The signal is the "once" sequence; a code that has
     * only a "repeat" sequence sends that sequence once. The frequency is rounded to whole hertz.
     */
    fun parsePronto(text: String): Result<Signal> {
        if (text.length > MAX_PRONTO_CHARS) return fail("The Pronto code is too long")
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size < 6) return fail("A Pronto code needs a header and at least one on/off pair")
        val values = IntArray(words.size)
        for ((i, w) in words.withIndex()) {
            if (!Regex("[0-9a-fA-F]{4}").matches(w)) return fail("Pronto words are four hex digits, like 006D")
            values[i] = w.toInt(16)
        }
        if (values[0] != 0) return fail("Only learned Pronto codes (starting with 0000) are supported")
        if (values[1] == 0) return fail("The Pronto frequency word can't be 0000")
        val once = values[2]
        val repeat = values[3]
        if (words.size != 4 + 2 * (once + repeat)) return fail("The Pronto code's length doesn't match its header")
        if (once + repeat == 0) return fail("The Pronto code has no pulses")
        val period = values[1] * PRONTO_CLOCK_US
        val frequency = Math.round(1_000_000.0 / period).toInt()
        val count = if (once > 0) 2 * once else 2 * repeat
        val pattern = IntArray(count) { Math.round(values[4 + it] * period).toInt().coerceAtLeast(1) }
        return Result.success(Signal(frequency, pattern))
    }

    /** The signal from a request body: {"frequency", "pattern"} or {"pronto"}, validated against [ranges]. */
    fun parseRequest(body: JSONObject, ranges: List<IntRange>): Result<Signal> {
        val hasPronto = body.has("pronto")
        val hasRaw = body.has("frequency") || body.has("pattern")
        if (hasPronto && hasRaw) return fail("Send either a Pronto code or a frequency and pattern, not both")
        val signal: Signal = if (hasPronto) {
            val code = body.opt("pronto") as? String ?: return fail("pronto must be a string")
            parsePronto(code).getOrElse { return Result.failure(it) }
        } else {
            val f = body.opt("frequency")
            val p = body.opt("pattern")
            if (f == null || p == null) return fail("Send a Pronto code, or a frequency and a pattern")
            val frequency = integer(f) ?: return fail("The frequency must be a whole number of hertz")
            if (p !is JSONArray) return fail("The pattern must be a list of microsecond durations")
            if (p.length() > MAX_PATTERN) return fail("The pattern can have at most $MAX_PATTERN values")
            val pattern = IntArray(p.length()) { integer(p.opt(it)) ?: return fail("Pattern values must be whole numbers of microseconds") }
            Signal(frequency, pattern)
        }
        check(signal.frequency, signal.pattern, ranges)?.let { return fail(it) }
        return Result.success(signal)
    }

    private fun integer(v: Any?): Int? = when (v) {
        is Int -> v
        is Long -> if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else null
        is Number -> v.toDouble().let { d -> if (d == Math.floor(d) && Math.abs(d) < 2.0e9) d.toInt() else null }
        else -> null
    }

    fun status(available: Boolean, enabled: Boolean, ranges: List<IntRange>): JSONObject = JSONObject()
        .put("available", available).put("enabled", enabled)
        .put("frequencies", JSONArray(ranges.map { JSONObject().put("min", it.first).put("max", it.last) }))
        .put("limits", JSONObject().put("maxPattern", MAX_PATTERN).put("maxValueUs", MAX_US).put("maxTotalUs", MAX_TOTAL_US))
}
