package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

class RoutinesCoreTest {
    private val zone = ZoneId.of("Asia/Dhaka")
    private val tz = TimeZone.getTimeZone(zone)
    private fun at(s: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(s), zone).toInstant().toEpochMilli()

    @Test fun dailyAndWeekdaySchedules() {
        val daily = Schedule("daily", ClockTime(7, 0), 0)
        assertEquals(at("2026-10-02T07:00"), daily.next(at("2026-10-01T07:00"), tz))   // exactly at the time: the next day
        assertEquals(at("2026-10-01T07:00"), daily.next(at("2026-10-01T06:59"), tz))
        val weekdays = Schedule("weekdays", ClockTime(7, 0), 0)
        // Friday 2 October 2026, after 7: the next weekday is Monday.
        assertEquals(at("2026-10-05T07:00"), weekdays.next(at("2026-10-02T08:00"), tz))
        assertEquals(at("2026-10-05T07:00"), weekdays.next(at("2026-10-03T06:00"), tz))
        assertEquals(at("2026-10-01T11:30"), Schedule("interval", ClockTime(0, 0), 3).next(at("2026-10-01T08:30:42"), tz))
    }

    @Test fun schedulesAreValidated() {
        assertEquals("07:05", Schedule.from(JSONObject().put("type", "daily").put("time", "7:05")).toJson().getString("time"))
        for (bad in listOf(JSONObject().put("type", "hourly"), JSONObject().put("time", "25:00"), JSONObject().put("time", "12:60"), JSONObject().put("type", "interval").put("hours", 0))) {
            assertThrows(IllegalArgumentException::class.java) { Schedule.from(bad) }
        }
    }

    @Test fun dailySchedulesCrossDaylightSavingTransitionsOnce() {
        val berlin = ZoneId.of("Europe/Berlin")
        val berlinTz = TimeZone.getTimeZone(berlin)
        fun local(date: String) = java.time.LocalDate.parse(date).atTime(2, 30).atZone(berlin)
        val daily = Schedule("daily", ClockTime(2, 30), 0)
        val spring = daily.next(local("2026-03-28").toInstant().toEpochMilli(), berlinTz)
        assertEquals("2026-03-29T03:30+02:00[Europe/Berlin]", ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(spring), berlin).toString())
        assertEquals(local("2026-03-30").toInstant().toEpochMilli(), daily.next(spring, berlinTz))
        val autumn = daily.next(local("2026-10-24").toInstant().toEpochMilli(), berlinTz)
        assertEquals("2026-10-25T02:30+02:00[Europe/Berlin]", ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(autumn), berlin).toString())
        assertEquals(local("2026-10-26").toInstant().toEpochMilli(), daily.next(autumn, berlinTz))
        val autumnLater = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(autumn), berlin).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        assertEquals(local("2026-10-26").toInstant().toEpochMilli(), daily.next(autumnLater, berlinTz))
    }

    @Test fun intervalsCountElapsedHoursAcrossTheSpringGap() {
        val berlin = ZoneId.of("Europe/Berlin")
        val start = ZonedDateTime.parse("2026-03-29T01:00+01:00[Europe/Berlin]").toInstant().toEpochMilli()
        val next = Schedule("interval", ClockTime(0, 0), 3).next(start, TimeZone.getTimeZone(berlin))
        assertEquals("2026-03-29T05:00+02:00[Europe/Berlin]", ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(next), berlin).toString())
    }

    @Test fun schedulesCrossMonthYearAndWeekdayBoundaries() {
        val daily = Schedule("daily", ClockTime(7, 0), 0)
        assertEquals(at("2026-03-01T07:00"), daily.next(at("2026-02-28T07:00"), tz))
        assertEquals(at("2027-01-01T07:00"), daily.next(at("2026-12-31T07:00"), tz))
        val weekdays = Schedule("weekdays", ClockTime(7, 0), 0)
        assertEquals(at("2026-11-02T07:00"), weekdays.next(at("2026-10-30T07:00"), tz))
    }

    @Test fun rssAndAtomFeedsAreRead() {
        val rss = """<?xml version="1.0"?><rss><channel><title>News</title>
            <item><title>Rain &amp; wind</title><link>https://n.example/1</link><description>&lt;p&gt;Storm &lt;b&gt;coming&lt;/b&gt;&lt;/p&gt;</description><pubDate>Thu, 01 Oct 2026</pubDate></item>
            <item><title>Second</title><link>https://n.example/2</link></item></channel></rss>"""
        val items = RoutineText.feed(rss.toByteArray())
        assertEquals(2, items.size)
        assertEquals("Rain & wind", items[0].title)
        assertEquals("Storm coming", items[0].summary)
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Hello</title><link href="https://a.example/x"/><summary>Short</summary><updated>2026-10-01</updated></entry></feed>"""
        val a = RoutineText.feed(atom.toByteArray())
        assertEquals("https://a.example/x", a.single().link)
        assertEquals("Short", a.single().summary)
    }

    @Test fun feedsWithDoctypesOrGarbageGiveNothing() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><item><title>&x;</title></item></channel></rss>"""
        assertTrue(RoutineText.feed(xxe.toByteArray()).isEmpty())
        assertTrue(RoutineText.feed("<html><body>not a feed".toByteArray()).isEmpty())
    }

    @Test fun pagesBecomeReadableText() {
        val html = """<html><head><title>My &amp; Page</title><style>p{}</style><script>alert(1)</script></head>
            <body><nav>Menu</nav><article><h1>Big news</h1><p>First&nbsp;line.</p><p>Caf&#233; &#x2764;</p></article><footer>©</footer></body></html>"""
        assertEquals("My & Page", RoutineText.title(html))
        assertEquals("Big news\nFirst line.\nCafé ❤", RoutineText.html(html))
    }

    @Test fun mailHeadersAndBodiesDecode() {
        assertEquals("Grüße from Ana", RoutineText.header("=?UTF-8?B?R3LDvMOfZQ==?= =?utf-8?Q?_from_Ana?="))
        assertEquals("Plain", RoutineText.header("Plain"))
        val h = RoutineText.headers("From: Ana <a@x>\r\nSubject: Long\r\n subject\r\nContent-Type: multipart/alternative;\r\n boundary=\"b1\"\r\n")
        assertEquals("Long subject", h["subject"])
        val body = "--b1\r\nContent-Type: text/html\r\n\r\n<p>html</p>\r\n--b1\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\nCaf=C3=A9 at 9=\r\n am\r\n> quoted reply\r\n--b1--\r\n"
        assertEquals("Café at 9 am", RoutineText.body(body.toByteArray(), h["content-type"]!!, ""))
        val b64 = java.util.Base64.getMimeEncoder().encodeToString("Hello there".toByteArray())
        assertEquals("Hello there", RoutineText.body(b64.toByteArray(), "text/plain", "base64"))
        // A body cut off mid-way by the 8 KB fetch still decodes what arrived.
        assertEquals("Hello th", RoutineText.body(b64.dropLast(4).toByteArray(), "text/plain", "base64").take(8))
        assertEquals("only html", RoutineText.body("<b>only</b> html".toByteArray(), "text/html", ""))
    }

    @Test fun imapLiteralsAreSeparatedFromTheText() {
        val wire = "* 3 FETCH (BODY[HEADER.FIELDS (FROM)] {11}\r\nFrom: a@x\r\n BODY[TEXT]<0> {5}\r\nhello)\r\nh4 OK done\r\n"
        val input = wire.toByteArray().inputStream()
        val r = RoutineText.imapResponse(input)!!
        assertTrue(r.text.startsWith("* 3 FETCH"))
        assertEquals(listOf("From: a@x\r\n", "hello"), r.literals.map { String(it) })
        assertEquals("h4 OK done", RoutineText.imapResponse(input)!!.text)
        assertNull(RoutineText.imapResponse(input))
    }

    @Test fun imapQuotingRefusesLineBreaks() {
        assertEquals("\"a\\\"b\\\\c\"", RoutineText.imapQuote("a\"b\\c"))
        assertThrows(IllegalArgumentException::class.java) { RoutineText.imapQuote("pw\r\nh9 DELETE INBOX") }
    }

    @Test fun weatherReadsAsASentence() {
        val o = JSONObject("""{"current":{"temperature_2m":24.5,"weather_code":61,"wind_speed_10m":12.0},
            "daily":{"weather_code":[63],"temperature_2m_min":[22.1],"temperature_2m_max":[29.8],"precipitation_probability_max":[80]}}""")
        val s = RoutineText.weather("Dhaka", o)
        assertTrue(s, s.contains("light rain") && s.contains("22.1 to 29.8") && s.contains("80%"))
    }

    // --- briefing options (#222) ---------------------------------------------------------------

    @Test fun briefingsWithoutOptionsKeepTheEarlierBehaviour() {
        val o = BriefingOptions.from(null)
        assertTrue(o.isDefault)
        assertTrue(BriefingOptions.from(JSONObject()).isDefault)
        assertEquals(12, o.maxArticles); assertEquals(400, o.maxChars)
        val p = BriefingPlan.of(o, 4096)
        assertEquals(listOf(2500, 9000, 3000, 12000), listOf(p.summarizeAbove, p.summarizeInput, p.perSection, p.total))
        assertFalse(p.fair)
        assertTrue(o.finalSystem("Monday").startsWith(BriefingOptions.DEFAULT_SYSTEM + " Now is Monday. "))
        assertEquals(BriefingOptions.DEFAULT_INTERMEDIATE, o.summarySystem())
    }

    @Test fun optionsAreValidated() {
        fun bad(k: String, v: Any) = assertThrows(IllegalArgumentException::class.java) { BriefingOptions.from(JSONObject().put(k, v)) }
        for (v in listOf(0, 51, -1, 1.5, "x")) bad("maxArticles", v)
        for (v in listOf(199, 20001)) bad("maxChars", v)
        for (v in listOf(1, 29, 1801)) bad("timeoutSec", v)
        bad("systemPrompt", "a".repeat(4001)); bad("intermediatePrompt", "bad\u0000text")
        val ok = BriefingOptions.from(JSONObject().put("maxArticles", 50).put("maxChars", "200").put("timeoutSec", 1800)
            .put("skipIntermediate", true).put("systemPrompt", "  Be brief.\nTwo lines.  "))
        assertEquals(50, ok.maxArticles); assertEquals(200, ok.maxChars); assertEquals(1800, ok.timeoutSec)
        assertEquals("Be brief.\nTwo lines.", ok.systemPrompt); assertTrue(ok.skipIntermediate); assertFalse(ok.isDefault)
        assertEquals(30, BriefingOptions.from(JSONObject().put("timeoutSec", 30)).timeoutSec)
        assertEquals(0, BriefingOptions.from(JSONObject().put("timeoutSec", 0)).timeoutSec)
        assertEquals(4000, BriefingOptions.from(JSONObject().put("systemPrompt", "a".repeat(4000))).systemPrompt.length)
    }

    @Test fun optionsRoundTripThroughJson() {
        val o = BriefingOptions(5, 1000, true, "Sys", "Sum", 90)
        val back = BriefingOptions.from(o.toJson())
        assertEquals(listOf<Any>(5, 1000, true, "Sys", "Sum", 90), listOf(back.maxArticles, back.maxChars, back.skipIntermediate, back.systemPrompt, back.intermediatePrompt, back.timeoutSec))
        assertEquals("Sys Now is X.", o.finalSystem("X")); assertEquals("Sum", o.summarySystem())
    }

    @Test fun inputBudgetFollowsTheModelContext() {
        val custom = BriefingOptions(maxArticles = 20)
        assertEquals((4096 - 1200) * 3, BriefingPlan.of(custom, 4096).total)
        assertEquals((32768 - 1200) * 3, BriefingPlan.of(custom, 32768).total)
        assertEquals(2000, BriefingPlan.of(custom, 512).total)          // never starves the model
        assertEquals(48000, BriefingPlan.of(custom, null).total)        // cloud: context unknown
        assertTrue(BriefingPlan.of(custom, 4096).fair)
        assertTrue(BriefingPlan.of(BriefingOptions(maxChars = 5000), 4096).summarizeAbove >= 5000)
        assertTrue(BriefingPlan.of(custom, 131072).summarizeInput <= 30000)
    }

    @Test fun fitSharesTheBudgetFairly() {
        assertEquals(listOf("abc", "de"), BriefingText.fit(listOf("abc", "de"), 10))
        val cut = BriefingText.fit(listOf("a".repeat(10), "b".repeat(100), "c".repeat(100)), 100)
        assertEquals(listOf(10, 45, 45), cut.map { it.length })
        assertTrue(BriefingText.fit(listOf("abc"), 0).single().isEmpty())
        assertEquals(listOf(2, 2), BriefingText.fit(listOf("aaaa", "bbbb"), 4).map { it.length })
    }

    @Test fun materialKeepsEverySectionUnderTheTotal() {
        val sections = listOf("A" to "a".repeat(5000), "B" to "b".repeat(5000), "C" to "short")
        val legacy = BriefingText.material(sections, BriefingPlan.of(BriefingOptions(), 4096))
        assertEquals("## A\n" + "a".repeat(3000) + "\n\n## B\n" + "b".repeat(3000) + "\n\n## C\nshort", legacy)
        val fair = BriefingText.material(sections, BriefingPlan.of(BriefingOptions(maxArticles = 5), 1200 + 600))
        assertTrue(fair.length <= 2000); assertTrue(fair.contains("## C\nshort"))
    }

    @Test fun feedHonoursArticleAndCharacterLimits() {
        val items = (1..30).joinToString("") { "<item><title>T$it</title><description>${"word ".repeat(200)}</description></item>" }
        val xml = "<rss><channel>$items</channel></rss>".toByteArray()
        assertEquals(12, RoutineText.feed(xml).size)
        assertTrue(RoutineText.feed(xml).all { it.summary.length <= 400 })
        val few = RoutineText.feed(xml, 3, 250)
        assertEquals(3, few.size); assertTrue(few.all { it.summary.length == 250 })
        assertEquals(30, RoutineText.feed(xml, 50, 200).size)
        val full = "<rss><channel><item><title>T</title><description>short</description><content:encoded><![CDATA[<p>${"long ".repeat(300)}</p>]]></content:encoded></item></channel></rss>".toByteArray()
        assertEquals("short", RoutineText.feed(full).single().summary)
        assertEquals(1000, RoutineText.feed(full, 12, 1000).single().summary.length)
    }
}
