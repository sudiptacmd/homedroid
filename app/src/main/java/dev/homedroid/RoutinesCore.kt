package dev.homedroid

import org.json.JSONObject
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

/** When a routine runs: daily or on weekdays at a time, or every few hours. */
class Schedule(val type: String, val time: LocalTime, val hours: Int) {
    /** The first run strictly after [after]. */
    fun next(after: ZonedDateTime): ZonedDateTime {
        if (type == "interval") return after.plusHours(hours.toLong()).withSecond(0).withNano(0)
        var t = after.toLocalDate().atTime(time).atZone(after.zone)
        while (!t.isAfter(after) || type == "weekdays" && t.dayOfWeek in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)) {
            t = t.toLocalDate().plusDays(1).atTime(time).atZone(after.zone)
        }
        return t
    }

    fun toJson(): JSONObject = JSONObject().put("type", type).put("time", "%02d:%02d".format(time.hour, time.minute)).put("hours", hours)

    companion object {
        fun from(o: JSONObject): Schedule {
            val type = o.optString("type", "daily")
            require(type in setOf("daily", "weekdays", "interval")) { "Pick when it runs" }
            val m = Regex("([01]?\\d|2[0-3]):([0-5]\\d)").matchEntire(o.optString("time", "07:00"))
            require(m != null) { "Enter a time like 07:00" }
            val hours = o.optInt("hours", 3)
            require(type != "interval" || hours in 1..24) { "Run every 1 to 24 hours" }
            return Schedule(type, LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()), hours)
        }
    }
}

/**
 * Per-briefing tuning (issue #222). A routine saved before these options existed has none, and
 * [from] then returns exactly the earlier behaviour: 12 articles per feed, 400 characters each,
 * intermediate summaries on, the built-in prompts and the HTTP read timeouts.
 */
class BriefingOptions(
    val maxArticles: Int = DEFAULT_ARTICLES,
    val maxChars: Int = DEFAULT_CHARS,
    val skipIntermediate: Boolean = false,
    /** Empty means the built-in prompt. */
    val systemPrompt: String = "",
    val intermediatePrompt: String = "",
    /** Seconds for the whole run; 0 means no overall limit (each model call keeps its own read timeout). */
    val timeoutSec: Int = 0,
) {
    /** True when nothing differs from the earlier behaviour. */
    val isDefault get() = maxArticles == DEFAULT_ARTICLES && maxChars == DEFAULT_CHARS && !skipIntermediate &&
        systemPrompt.isEmpty() && intermediatePrompt.isEmpty() && timeoutSec == 0

    fun toJson(): JSONObject = JSONObject().put("maxArticles", maxArticles).put("maxChars", maxChars).put("skipIntermediate", skipIntermediate)
        .put("systemPrompt", systemPrompt).put("intermediatePrompt", intermediatePrompt).put("timeoutSec", timeoutSec)

    /** The system message of the final step. The date is always added, also to a custom prompt. */
    fun finalSystem(now: String) =
        if (systemPrompt.isEmpty()) "$DEFAULT_SYSTEM Now is $now. $DEFAULT_FORMAT" else "$systemPrompt Now is $now."

    /** The system message of the condensing step. */
    fun summarySystem() = intermediatePrompt.ifEmpty { DEFAULT_INTERMEDIATE }

    companion object {
        const val DEFAULT_ARTICLES = 12
        const val DEFAULT_CHARS = 400
        const val MAX_PROMPT = 4000
        const val MIN_TIMEOUT = 30
        const val MAX_TIMEOUT = 1800
        const val DEFAULT_SYSTEM = "You write short personal briefings from the material given. Use only that material and say when something is missing."
        const val DEFAULT_FORMAT = "Write plain text: short paragraphs or bullet points, no tables."
        const val DEFAULT_INTERMEDIATE = "You condense source material for a personal briefing. Keep names, numbers and dates. Use only what is given."

        /** Reads saved options; absent or null means the earlier behaviour. Throws [IllegalArgumentException] with a message for the user. */
        fun from(o: JSONObject?): BriefingOptions {
            if (o == null) return BriefingOptions()
            fun int(key: String, default: Int, message: String, ok: (Int) -> Boolean): Int {
                if (!o.has(key) || o.isNull(key)) return default
                val raw = o.opt(key)
                val v = (if (raw is Number) raw.takeIf { it.toDouble() == it.toInt().toDouble() }?.toInt() else raw.toString().trim().toIntOrNull())
                    ?: throw IllegalArgumentException(message)
                require(ok(v)) { message }
                return v
            }
            fun prompt(key: String, label: String): String {
                val v = o.optString(key).trim()
                require(v.length <= MAX_PROMPT) { "$label can be up to $MAX_PROMPT characters" }
                require(v.none { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) { "$label has invalid characters" }
                return v
            }
            return BriefingOptions(
                int("maxArticles", DEFAULT_ARTICLES, "Use 1 to 50 articles per feed") { it in 1..50 },
                int("maxChars", DEFAULT_CHARS, "Use 200 to 20000 characters per article") { it in 200..20000 },
                o.optBoolean("skipIntermediate"),
                prompt("systemPrompt", "The prompt"),
                prompt("intermediatePrompt", "The summary prompt"),
                int("timeoutSec", 0, "Use a timeout of 30 seconds to 30 minutes") { it == 0 || it in MIN_TIMEOUT..MAX_TIMEOUT },
            )
        }
    }
}

/** How much material the model is given, from the options and the model's context size. */
class BriefingPlan(
    /** A source longer than this is condensed first (never when intermediate summaries are skipped). */
    val summarizeAbove: Int,
    /** How much of a source the condensing step reads. */
    val summarizeInput: Int,
    /** The most one section keeps in the final step under the legacy cut. */
    val perSection: Int,
    /** The most the final step receives in all. */
    val total: Int,
    /** Share [total] between sections instead of cutting the last ones off. */
    val fair: Boolean,
) {
    companion object {
        const val LEGACY_TOTAL = 12000
        private const val UNKNOWN_CONTEXT_TOTAL = 48000
        /** Tokens kept for the answer and the instruction around the material. */
        private const val RESERVED_TOKENS = 1200
        private const val CHARS_PER_TOKEN = 3

        /**
         * [contextTokens] is the model's context window where it is known (the local model's), else null.
         * With default options the earlier fixed limits apply, so existing briefings behave as before.
         */
        fun of(o: BriefingOptions, contextTokens: Int?): BriefingPlan {
            if (o.isDefault) return BriefingPlan(2500, 9000, 3000, LEGACY_TOTAL, false)
            val total = if (contextTokens != null) ((contextTokens - RESERVED_TOKENS) * CHARS_PER_TOKEN).coerceAtLeast(2000) else UNKNOWN_CONTEXT_TOTAL
            return BriefingPlan(maxOf(2500, o.maxChars), minOf(total, 30000), total, total, true)
        }
    }
}

object BriefingText {
    /**
     * Cuts each text to fit [total] characters in all: a text that fits keeps all of it, the rest share
     * what remains equally. Order is kept, and nothing is cut when everything fits.
     */
    fun fit(texts: List<String>, total: Int): List<String> {
        if (texts.sumOf { it.length } <= total) return texts
        val limits = IntArray(texts.size)
        var left = total.coerceAtLeast(0)
        val open = texts.indices.sortedBy { texts[it].length }.toMutableList()
        while (open.isNotEmpty()) {
            val share = left / open.size
            val i = open.first()
            if (texts[i].length <= share) { limits[i] = texts[i].length; left -= texts[i].length; open.removeAt(0) }
            else { open.forEach { limits[it] = share }; break }
        }
        return texts.mapIndexed { i, t -> t.take(limits[i]) }
    }

    /** The material for the final step: each section under its title, within the plan's total. */
    fun material(sections: List<Pair<String, String>>, plan: BriefingPlan): String {
        val headers = sections.map { "## ${it.first}\n" }
        val texts = if (plan.fair) fit(sections.map { it.second }, plan.total - headers.sumOf { it.length + 2 })
            else sections.map { it.second.take(plan.perSection) }
        return headers.indices.joinToString("\n\n") { headers[it] + texts[it] }.take(plan.total)
    }
}

/** An item from an RSS or Atom feed. */
class FeedItem(val title: String, val link: String, val summary: String, val date: String)

/** Readers for what routines collect, kept free of Android so they can be tested. */
object RoutineText {
    /** Items of an RSS 2.0 or Atom feed, newest first as the feed lists them; empty if it isn't one. */
    fun feed(xml: ByteArray, limit: Int = BriefingOptions.DEFAULT_ARTICLES, summaryChars: Int = BriefingOptions.DEFAULT_CHARS): List<FeedItem> {
        val doc = try {
            val f = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isExpandEntityReferences = false
                // No DOCTYPEs: no external entities, no entity expansion bombs.
                try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
            }
            if (String(xml, 0, minOf(xml.size, 2048), Charsets.ISO_8859_1).contains("<!DOCTYPE", ignoreCase = true)) return emptyList()
            f.newDocumentBuilder().parse(xml.inputStream())
        } catch (_: Exception) { return emptyList() }
        fun Element.text(tag: String) = getElementsByTagName(tag).let { if (it.length > 0) it.item(0).textContent.orEmpty().trim() else "" }
        val items = doc.getElementsByTagName("item").takeIf { it.length > 0 } ?: doc.getElementsByTagName("entry")
        return (0 until minOf(items.length, limit)).map { i ->
            val e = items.item(i) as Element
            val link = e.text("link").ifEmpty {
                (e.getElementsByTagName("link").item(0) as? Element)?.getAttribute("href").orEmpty()
            }
            FeedItem(
                clean(e.text("title")), link,
                clean(html(e.text("description").ifEmpty { e.text("summary").ifEmpty { e.text("content") } })).let { short ->
                    // Longer excerpts: feeds that carry the whole article keep it in content:encoded.
                    if (summaryChars > BriefingOptions.DEFAULT_CHARS) clean(html(e.text("content:encoded"))).takeIf { it.length > short.length } ?: short else short
                }.take(summaryChars),
                e.text("pubDate").ifEmpty { e.text("updated").ifEmpty { e.text("published") } },
            )
        }
    }

    private val ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "#39" to "'",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“")

    /** The readable text of an HTML page or fragment: main content if marked, no scripts or menus. */
    fun html(s: String): String {
        var h = s
        Regex("(?is)<(article|main)\\b[^>]*>(.*?)</\\1>").find(h)?.let { h = it.groupValues[2] }
        h = h.replace(Regex("(?is)<(script|style|noscript|svg|nav|header|footer|form|aside|template)\\b.*?</\\1>"), " ")
            .replace(Regex("(?is)<!--.*?-->"), " ")
            .replace(Regex("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)\\b[^>]*>"), "\n")
            .replace(Regex("<[^>]*>"), " ")
        h = Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);").replace(h) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                e.startsWith("#") -> e.substring(1).toIntOrNull()?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
                else -> ENTITIES[e] ?: m.value
            }
        }
        return h.lines().map { it.replace(Regex("[ \\t\\u00a0]+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** The page's title, if it has one. */
    fun title(html: String) = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.let { clean(html(it)) }.orEmpty()

    private val WEATHER = mapOf(0 to "clear sky", 1 to "mainly clear", 2 to "partly cloudy", 3 to "overcast", 45 to "fog", 48 to "freezing fog",
        51 to "light drizzle", 53 to "drizzle", 55 to "heavy drizzle", 56 to "freezing drizzle", 57 to "freezing drizzle",
        61 to "light rain", 63 to "rain", 65 to "heavy rain", 66 to "freezing rain", 67 to "freezing rain", 71 to "light snow", 73 to "snow",
        75 to "heavy snow", 77 to "snow grains", 80 to "rain showers", 81 to "rain showers", 82 to "violent rain showers", 85 to "snow showers",
        86 to "heavy snow showers", 95 to "thunderstorm", 96 to "thunderstorm with hail", 99 to "thunderstorm with heavy hail")

    /** An Open-Meteo forecast as one paragraph. */
    fun weather(place: String, o: JSONObject): String {
        val now = o.optJSONObject("current") ?: JSONObject()
        val day = o.optJSONObject("daily") ?: JSONObject()
        fun first(k: String) = day.optJSONArray(k)?.opt(0)
        val code = now.optInt("weather_code", -1)
        return buildString {
            append("Weather in $place now: ${WEATHER[code] ?: "unknown conditions"}, ${now.optDouble("temperature_2m")} °C, wind ${now.optDouble("wind_speed_10m")} km/h. ")
            append("Today: ${WEATHER[(first("weather_code") as? Number)?.toInt() ?: -1] ?: "mixed"}, ")
            append("${first("temperature_2m_min")} to ${first("temperature_2m_max")} °C, ")
            append("chance of rain ${first("precipitation_probability_max")}%.")
        }
    }

    // --- email --------------------------------------------------------------------------------

    /** Decodes RFC 2047 encoded words (=?UTF-8?B?…?=) in a header value. */
    fun header(value: String): String = Regex("=\\?([^?]+)\\?([bBqQ])\\?([^?]*)\\?=(\\s+(?==\\?))?").replace(value) { m ->
        val cs = charset(m.groupValues[1])
        val data = m.groupValues[3]
        try {
            if (m.groupValues[2].equals("B", true)) String(Base64.getMimeDecoder().decode(data), cs)
            else String(qp(data.replace('_', ' ').toByteArray(Charsets.ISO_8859_1)), cs)
        } catch (_: Exception) { m.value }
    }.let(::clean)

    fun charset(name: String?): Charset = try { Charset.forName(name?.trim('"', ' ') ?: "UTF-8") } catch (_: Exception) { Charsets.UTF_8 }

    /** Quoted-printable bytes to bytes; lenient about broken escapes. */
    fun qp(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < b.size) {
            val c = b[i].toInt() and 0xff
            if (c == '='.code && i + 1 < b.size && (b[i + 1].toInt() == '\r'.code || b[i + 1].toInt() == '\n'.code)) {
                i += if (b[i + 1].toInt() == '\r'.code && i + 2 < b.size && b[i + 2].toInt() == '\n'.code) 3 else 2
                continue
            }
            if (c == '='.code && i + 2 < b.size) {
                val hex = String(b, i + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16)
                if (hex != null) { out.write(hex); i += 3; continue }
            }
            out.write(c); i++
        }
        return out.toByteArray()
    }

    /** Header fields of a raw header block, unfolded, names lowercased. */
    fun headers(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var last: String? = null
        for (line in raw.split("\r\n", "\n")) {
            if (line.isEmpty()) continue
            if (line[0] == ' ' || line[0] == '\t') { last?.let { out[it] = out[it] + " " + line.trim() }; continue }
            val i = line.indexOf(':')
            if (i <= 0) continue
            last = line.substring(0, i).trim().lowercase()
            out[last] = line.substring(i + 1).trim()
        }
        return out
    }

    private fun param(contentType: String, name: String) =
        Regex("(?i)\\b$name\\s*=\\s*(\"([^\"]*)\"|([^;\\s]+))").find(contentType)?.let { it.groupValues[2].ifEmpty { it.groupValues[3] } }

    /**
     * Readable text of a message body (possibly cut short) given its Content-Type and
     * Content-Transfer-Encoding: the first text/plain part, else text/html as text.
     */
    fun body(raw: ByteArray, contentType: String, encoding: String, depth: Int = 0): String {
        val type = contentType.substringBefore(';').trim().lowercase().ifEmpty { "text/plain" }
        if (type.startsWith("multipart/") && depth < 4) {
            val boundary = param(contentType, "boundary") ?: return ""
            val text = String(raw, Charsets.ISO_8859_1)
            val parts = text.split("--$boundary").drop(1).filterNot { it.startsWith("--") }
            val decoded = parts.mapNotNull { p ->
                val split = Regex("\r?\n\r?\n").find(p) ?: return@mapNotNull null
                val h = headers(p.substring(0, split.range.first))
                val ct = h["content-type"] ?: "text/plain"
                if (h["content-disposition"]?.startsWith("attachment", true) == true) return@mapNotNull null
                ct to body(p.substring(split.range.last + 1).toByteArray(Charsets.ISO_8859_1), ct, h["content-transfer-encoding"].orEmpty(), depth + 1)
            }
            return (decoded.firstOrNull { it.first.startsWith("text/plain", true) && it.second.isNotBlank() }
                ?: decoded.firstOrNull { it.second.isNotBlank() })?.second.orEmpty()
        }
        if (!type.startsWith("text/")) return ""
        val bytes = when (encoding.trim().lowercase()) {
            "base64" -> try { Base64.getMimeDecoder().decode(String(raw, Charsets.ISO_8859_1).replace(Regex("[^A-Za-z0-9+/=]"), "").let { it.substring(0, it.length / 4 * 4) }) } catch (_: Exception) { ByteArray(0) }
            "quoted-printable" -> qp(raw)
            else -> raw
        }
        val s = String(bytes, charset(param(contentType, "charset")))
        return if (type == "text/html") html(s) else s.lines().filterNot { it.startsWith(">") }.joinToString("\n").trim()
    }

    /** One IMAP response: its text with each {n} literal left as the marker, and the literals' bytes in order. */
    class ImapResponse(val text: String, val literals: List<ByteArray>)

    /** Matches an IMAP literal length marker at the end of a line; closing brace escaped for Android ICU. */
    internal val IMAP_LITERAL = Regex("\\{(\\d{1,9})\\}$")

    /** Reads one IMAP response, however many lines its literals span; null at the end of the stream. */
    fun imapResponse(input: InputStream, max: Int = 1 shl 20): ImapResponse? {
        val text = StringBuilder()
        val literals = mutableListOf<ByteArray>()
        var size = 0
        while (true) {
            val line = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return if (text.isEmpty() && line.size() == 0) null else ImapResponse(text.append(line.toString("ISO-8859-1")).toString(), literals)
                if (c == '\n'.code) break
                line.write(c)
                if (++size > max) throw IOException("IMAP response too large")
            }
            val l = line.toString("ISO-8859-1").removeSuffix("\r")
            text.append(l)
            val m = IMAP_LITERAL.find(l) ?: return ImapResponse(text.toString(), literals)
            val n = m.groupValues[1].toInt()
            size += n
            if (size > max) throw IOException("IMAP response too large")
            val buf = ByteArray(n)
            var read = 0
            while (read < n) { val k = input.read(buf, read, n - read); if (k < 0) throw IOException("IMAP literal cut off"); read += k }
            literals += buf
        }
    }

    /** Quotes a string for an IMAP command. */
    fun imapQuote(s: String): String {
        require(s.none { it == '\r' || it == '\n' || it == '\u0000' }) { "invalid characters" }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
