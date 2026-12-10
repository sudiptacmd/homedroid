package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class RoutinesCoreTest {
    private val zone = java.util.TimeZone.getTimeZone("Asia/Dhaka")
    private fun at(s: String): Long =
        ZonedDateTime.of(LocalDateTime.parse(s), ZoneId.of("Asia/Dhaka")).toInstant().toEpochMilli()

    @Test fun dailyAndWeekdaySchedules() {
        val daily = Schedule("daily", ClockTime(7, 0), 0)
        assertEquals(at("2026-10-02T07:00"), daily.next(at("2026-10-01T07:00"), zone))   // exactly at the time: the next day
        assertEquals(at("2026-10-01T07:00"), daily.next(at("2026-10-01T06:59"), zone))
        val weekdays = Schedule("weekdays", ClockTime(7, 0), 0)
        // Friday 2 October 2026, after 7: the next weekday is Monday.
        assertEquals(at("2026-10-05T07:00"), weekdays.next(at("2026-10-02T08:00"), zone))
        assertEquals(at("2026-10-05T07:00"), weekdays.next(at("2026-10-03T06:00"), zone))
        assertEquals(at("2026-10-01T11:30"), Schedule("interval", ClockTime(0, 0), 3).next(at("2026-10-01T08:30:42"), zone))
    }

    @Test fun schedulesAreValidated() {
        assertEquals("07:05", Schedule.from(JSONObject().put("type", "daily").put("time", "7:05")).toJson().getString("time"))
        for (bad in listOf(JSONObject().put("type", "hourly"), JSONObject().put("time", "25:00"), JSONObject().put("time", "12:60"), JSONObject().put("type", "interval").put("hours", 0), JSONObject().put("type", "interval").put("hours", 25))) {
            assertThrows(IllegalArgumentException::class.java) { Schedule.from(bad) }
        }
        // ClockTime stands in for LocalTime, which rejected a bad hour or minute itself.
        assertThrows(IllegalArgumentException::class.java) { ClockTime(24, 0) }
        assertThrows(IllegalArgumentException::class.java) { ClockTime(0, 60) }
    }

    // --- a zone with daylight saving time, the risky part of Calendar scheduling ---------------

    private val berlin = java.util.TimeZone.getTimeZone("Europe/Berlin")
    private fun berlinAt(s: String): Long =
        ZonedDateTime.of(LocalDateTime.parse(s), ZoneId.of("Europe/Berlin")).toInstant().toEpochMilli()
    private fun berlinShow(ms: Long): String =
        ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), ZoneId.of("Europe/Berlin")).toString()

    @Test fun aDailyRunInTheSpringForwardGapStillRunsOnceThatDay() {
        // 29 March 2026: 02:00 jumps to 03:00 in Berlin, so 02:30 does not exist.
        val daily = Schedule("daily", ClockTime(2, 30), 0)
        val next = daily.next(berlinAt("2026-03-28T02:30"), berlin)
        assertEquals("2026-03-29T03:30+02:00[Europe/Berlin]", berlinShow(next))
        assertTrue(next > berlinAt("2026-03-28T02:30"))
    }

    @Test fun aDailyRunInTheFallBackHourRunsOnceNotTwice() {
        // 25 October 2026: 03:00 goes back to 02:00, so 02:30 happens twice in real time.
        val daily = Schedule("daily", ClockTime(2, 30), 0)
        val first = daily.next(berlinAt("2026-10-24T02:30"), berlin)
        assertTrue("the 25th, not the 26th: $first", berlinShow(first).startsWith("2026-10-25T02:30"))
        val second = daily.next(first, berlin)
        assertTrue("no second 02:30 an hour later: ${berlinShow(second)}", second - first >= 23 * 3600_000L)
        assertTrue(berlinShow(second).startsWith("2026-10-26T02:30"))
        // Same from the first (summer time) 02:30, which is an hour before the second one.
        val earlier = berlinAt("2026-10-25T02:30")
        assertTrue("no repeat in the repeated hour", daily.next(earlier, berlin) - earlier >= 23 * 3600_000L)
    }

    @Test fun anIntervalCountsRealHoursAcrossAShift() {
        val every3 = Schedule("interval", ClockTime(0, 0), 3)
        // 00:00Z is 02:00 in Berlin on the morning of the jump; three real hours later is 05:00.
        val next = every3.next(java.time.Instant.parse("2026-03-29T00:00:00Z").toEpochMilli(), berlin)
        assertEquals("2026-03-29T03:00:00Z", java.time.Instant.ofEpochMilli(next).toString())
    }

    @Test fun schedulesCrossMonthYearAndWeekdayBoundaries() {
        val daily = Schedule("daily", ClockTime(7, 0), 0)
        assertEquals("2026-02-01T07:00+01:00[Europe/Berlin]", berlinShow(daily.next(berlinAt("2026-01-31T07:00"), berlin)))
        assertEquals("2027-01-01T07:00+01:00[Europe/Berlin]", berlinShow(daily.next(berlinAt("2026-12-31T07:00"), berlin)))
        assertEquals("2026-03-01T07:00+01:00[Europe/Berlin]", berlinShow(daily.next(berlinAt("2026-02-28T07:00"), berlin)))
        val weekdays = Schedule("weekdays", ClockTime(7, 0), 0)
        // Saturday and Sunday both roll to Monday.
        assertEquals("2026-10-05T07:00+02:00[Europe/Berlin]", berlinShow(weekdays.next(berlinAt("2026-10-03T06:00"), berlin)))
        assertEquals("2026-10-05T07:00+02:00[Europe/Berlin]", berlinShow(weekdays.next(berlinAt("2026-10-04T06:00"), berlin)))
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
}
