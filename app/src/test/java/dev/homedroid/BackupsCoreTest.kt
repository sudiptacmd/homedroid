package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class BackupsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ny = ZoneId.of("America/New_York")
    private val utc = ZoneId.of("UTC")
    private fun at(z: ZoneId, y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, z).toInstant()
    private fun daily(h: Int, m: Int = 0) = BackupsCore.Schedule(false, emptySet(), LocalTime.of(h, m))
    private fun weekly(vararg d: DayOfWeek, h: Int = 3, m: Int = 0) = BackupsCore.Schedule(true, d.toSet(), LocalTime.of(h, m))

    // --- names ---

    @Test fun namesUseUtcWithoutColonsAndRoundTrip() {
        val t = Instant.parse("2026-12-16T03:04:05Z")
        val name = BackupsCore.fileName("jellyfin", t)
        assertEquals("jellyfin-20261216T030405Z.hdmove", name)
        assertFalse(':' in name)
        assertEquals(t, BackupsCore.parseName(name, "jellyfin"))
    }

    @Test fun fractionsAreDropped() {
        assertEquals("a-20260101T000001Z.hdmove", BackupsCore.fileName("a", Instant.parse("2026-01-01T00:00:01.987Z")))
    }

    @Test fun lookalikesDoNotParse() {
        for (n in listOf("jellyfin-20261316T030405Z.hdmove", "jellyfin-20261216T030405Z.hdmove.partial", "jellyfin-20261216T030405Z.tar",
            "jellyfin-20261216T030405.hdmove", "xjellyfin-20261216T030405Z.hdmove", "jellyfin-20261216T030405Z.hdmove.bak",
            "jellyfin-2026-12-16.hdmove", "jellyfin-20261216T240000Z.hdmove", "Jellyfin-20261216T030405Z.hdmove")) assertNull(n, BackupsCore.parseName(n, "jellyfin"))
        // A module whose id starts with another's is not mistaken for it.
        assertNull(BackupsCore.parseName("sonarr-4k-20261216T030405Z.hdmove", "sonarr"))
        assertNotNull(BackupsCore.parseName("sonarr-4k-20261216T030405Z.hdmove", "sonarr-4k"))
        assertNull(BackupsCore.parseName("jellyfin-20261216T030405Z.hdmove", "../jellyfin"))
    }

    @Test fun partialNames() {
        val t = Instant.parse("2026-12-16T03:04:05Z")
        assertTrue(BackupsCore.isPartial(BackupsCore.partialName("a", t), "a"))
        assertFalse(BackupsCore.isPartial(BackupsCore.fileName("a", t), "a"))
        assertFalse(BackupsCore.isPartial(BackupsCore.partialName("a", t), "b"))
        assertFalse(BackupsCore.isPartial("notes.partial", "a"))
    }

    @Test fun moduleIds() {
        assertTrue(BackupsCore.validModuleId("jellyfin")); assertTrue(BackupsCore.validModuleId("sonarr-4k"))
        for (bad in listOf("", "..", "a/b", "A", "-a", "a b", "a".repeat(65))) assertFalse(bad, BackupsCore.validModuleId(bad))
    }

    // --- retention ---

    private fun touch(dir: File, name: String, modified: Long = 0): File = File(dir, name).also { it.writeText("x"); if (modified > 0) it.setLastModified(modified) }

    @Test fun keepsTheNewestByNameNotByFileDate() {
        val dir = tmp.newFolder("jf")
        // The oldest by name has the newest file date: a copy or restore must not rescue it.
        touch(dir, "jf-20260101T000000Z.hdmove", 9_000_000_000_000)
        touch(dir, "jf-20260102T000000Z.hdmove", 1_000)
        touch(dir, "jf-20260103T000000Z.hdmove", 2_000)
        touch(dir, "jf-20260104T000000Z.hdmove", 3_000)
        assertEquals(setOf("jf-20260101T000000Z.hdmove", "jf-20260102T000000Z.hdmove"), BackupsCore.deletable(dir, "jf", 2).map { it.name }.toSet())
        assertTrue(BackupsCore.deletable(dir, "jf", 4).isEmpty())
        assertTrue(BackupsCore.deletable(dir, "jf", 50).isEmpty())
        // Keeping fewer than one is never honoured: the newest always stays.
        assertEquals(3, BackupsCore.deletable(dir, "jf", 0).size)
    }

    @Test fun neverTouchesAnythingThatIsNotOurBackup() {
        val dir = tmp.newFolder("jf")
        val others = listOf("notes.txt", "jf-20260101T000000Z.hdmove.bak", "jf-2026.hdmove",
            "other-20250101T000000Z.hdmove", "jf-20260101T000000Z.zip", "jf-99999999T000000Z.hdmove")
        others.forEach { touch(dir, it) }
        File(dir, "jf-20240101T000000Z.hdmove").mkdirs() // a folder with our name
        File(dir, "jf-20240101T000000Z.hdmove/jf-20230101T000000Z.hdmove").writeText("nested")
        touch(dir, "jf-20260101T000000Z.hdmove")
        touch(dir, "jf-20260105T000000Z.hdmove")
        assertEquals(listOf("jf-20260101T000000Z.hdmove"), BackupsCore.deletable(dir, "jf", 1).map { it.name })
        assertTrue(BackupsCore.deletable(dir, "jf", 2).isEmpty())
    }

    @Test fun symlinksAreNeverListed() {
        val dir = tmp.newFolder("jf"); val outside = tmp.newFile("precious.hdmove")
        touch(dir, "jf-20260105T000000Z.hdmove")
        try { Files.createSymbolicLink(File(dir, "jf-20260101T000000Z.hdmove").toPath(), outside.toPath()) } catch (_: Exception) { return }
        assertTrue(BackupsCore.deletable(dir, "jf", 1).isEmpty())
        assertTrue(outside.exists())
    }

    @Test fun partialsGoButOtherModulesPartialsStay() {
        val dir = tmp.newFolder("jf")
        touch(dir, "jf-20260101T000000Z.hdmove"); touch(dir, "jf-20260102T000000Z.hdmove.partial"); touch(dir, "x-20260102T000000Z.hdmove.partial")
        assertEquals(listOf("jf-20260102T000000Z.hdmove.partial"), BackupsCore.deletable(dir, "jf", 5).map { it.name })
    }

    @Test fun missingOrBadFolderIsEmpty() {
        assertTrue(BackupsCore.deletable(File(tmp.root, "nope"), "jf", 3).isEmpty())
        assertTrue(BackupsCore.deletable(tmp.root, "../x", 3).isEmpty())
    }

    // --- space and destination ---

    @Test fun roomNeedsTheEstimatePlusAMargin() {
        val est = BackupsCore.estimate(1_000_000_000)
        assertTrue(est > 1_000_000_000)
        assertFalse(BackupsCore.hasRoom(est, est))
        assertTrue(BackupsCore.hasRoom(est, est + BackupsCore.MARGIN_BYTES))
        assertTrue(BackupsCore.hasRoom(BackupsCore.estimate(0), 100L shl 20))
    }

    @Test fun destinationMustBeInsideAVolume() {
        val usb = tmp.newFolder("usb"); val other = tmp.newFolder("other")
        File(usb, "Backups/x").mkdirs()
        assertEquals(usb.canonicalFile, BackupsCore.destination(usb.path, listOf(usb)).getOrThrow())
        assertEquals(File(usb, "Backups/x").canonicalFile, BackupsCore.destination(usb.path + "/Backups/x/", listOf(usb)).getOrThrow())
        // Not there yet: allowed, made later below the drive.
        assertTrue(BackupsCore.destination(usb.path + "/New", listOf(usb)).isSuccess)
        for (bad in listOf("", "  ", "relative/path", other.path, usb.path + "/../other", "/", usb.parent)) {
            assertTrue(bad, BackupsCore.destination(bad, listOf(usb)).isFailure)
        }
        assertTrue(BackupsCore.destination(usb.path, emptyList()).isFailure)
    }

    @Test fun aLinkOnTheDriveCannotLeadOut() {
        val usb = tmp.newFolder("usb"); val other = tmp.newFolder("other")
        try { Files.createSymbolicLink(File(usb, "sneaky").toPath(), other.toPath()) } catch (_: Exception) { return }
        assertTrue(BackupsCore.destination(usb.path + "/sneaky", listOf(usb)).isFailure)
    }

    @Test fun insideComparesWholeNames() {
        val a = tmp.newFolder("lib"); val b = tmp.newFolder("lib2")
        assertTrue(BackupsCore.isInside(File(a, "x/y"), a)); assertTrue(BackupsCore.isInside(a, a))
        assertFalse(BackupsCore.isInside(b, a)); assertFalse(BackupsCore.isInside(a, File(a, "x")))
    }

    @Test fun backupFolderIsOurOwn() {
        assertEquals(File("/d/Homedroid backups/jf"), BackupsCore.backupDir(File("/d"), "jf"))
    }

    // --- schedule ---

    @Test fun dailyNextAndLatest() {
        val s = daily(3, 30)
        assertEquals(at(utc, 2026, 12, 16, 3, 30), s.next(at(utc, 2026, 12, 16, 3, 0), utc))
        assertEquals(at(utc, 2026, 12, 17, 3, 30), s.next(at(utc, 2026, 12, 16, 3, 30), utc))
        assertEquals(at(utc, 2026, 12, 16, 3, 30), s.latest(at(utc, 2026, 12, 16, 3, 30), utc))
        assertEquals(at(utc, 2026, 12, 15, 3, 30), s.latest(at(utc, 2026, 12, 16, 3, 29), utc))
    }

    @Test fun weeklyPicksTheListedDays() {
        // 2026-12-16 is a Wednesday.
        val s = weekly(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)
        assertEquals(DayOfWeek.WEDNESDAY, at(utc, 2026, 12, 16, 12).atZone(utc).dayOfWeek)
        assertEquals(at(utc, 2026, 12, 18, 3), s.next(at(utc, 2026, 12, 16, 12), utc))
        assertEquals(at(utc, 2026, 12, 14, 3), s.latest(at(utc, 2026, 12, 16, 12), utc))
        assertEquals(at(utc, 2026, 12, 21, 3), s.next(at(utc, 2026, 12, 18, 3), utc))
        // One day a week still finds its slot, a week away.
        assertEquals(at(utc, 2026, 12, 23, 3), weekly(DayOfWeek.WEDNESDAY).next(at(utc, 2026, 12, 16, 3), utc))
        assertEquals(at(utc, 2026, 12, 16, 3), weekly(DayOfWeek.WEDNESDAY).latest(at(utc, 2026, 12, 16, 3), utc))
        assertEquals(at(utc, 2026, 12, 9, 3), weekly(DayOfWeek.WEDNESDAY).latest(at(utc, 2026, 12, 16, 2, 59), utc))
    }

    @Test fun dueRunsOnceAfterASlotAndNotBefore() {
        val s = daily(3)
        val saved = at(utc, 2026, 12, 16, 10).toEpochMilli() // settings saved at 10:00: today's 03:00 is not owed
        assertNull(s.due(saved, at(utc, 2026, 12, 16, 10, 1), utc))
        assertNull(s.due(saved, at(utc, 2026, 12, 17, 2, 59), utc))
        val slot = s.due(saved, at(utc, 2026, 12, 17, 3, 0), utc)
        assertEquals(at(utc, 2026, 12, 17, 3), slot)
        // Once handled, the same slot is never due again.
        assertNull(s.due(slot!!.toEpochMilli(), at(utc, 2026, 12, 17, 3, 30), utc))
        assertNull(s.due(slot.toEpochMilli(), at(utc, 2026, 12, 17, 23, 59), utc))
    }

    @Test fun aPhoneThatWasOffCatchesUpOnceNotPerMissedDay() {
        val s = daily(3)
        val last = at(utc, 2026, 12, 10, 3).toEpochMilli()
        val slot = s.due(last, at(utc, 2026, 12, 16, 9), utc)
        assertEquals("only the newest missed slot", at(utc, 2026, 12, 16, 3), slot)
        assertNull(s.due(slot!!.toEpochMilli(), at(utc, 2026, 12, 16, 9, 1), utc))
    }

    @Test fun springForwardGapRunsOnceAtTheShiftedTime() {
        // New York, 2026-03-08: 02:00 jumps to 03:00, so 02:30 does not exist.
        val s = daily(2, 30)
        val slot = s.next(at(ny, 2026, 3, 7, 12), ny)!!
        assertEquals(at(ny, 2026, 3, 8, 3, 30), slot)
        val before = at(ny, 2026, 3, 7, 12).toEpochMilli()
        assertNull("not due before the shifted time", s.due(before, slot.minusSeconds(60), ny))
        assertEquals(slot, s.due(before, slot, ny))
        assertNull(s.due(slot.toEpochMilli(), slot.plusSeconds(3600), ny))
        assertEquals(at(ny, 2026, 3, 9, 2, 30), s.next(slot, ny))
    }

    @Test fun fallBackRepeatedHourRunsOnlyOnce() {
        // New York, 2026-11-01: 01:30 happens twice (EDT then EST).
        val s = daily(1, 30)
        val first = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, ny).toInstant()
        assertEquals("the first 01:30", first, s.next(at(ny, 2026, 10, 31, 12), ny))
        val before = at(ny, 2026, 10, 31, 12).toEpochMilli()
        assertEquals(first, s.due(before, first, ny))
        val second = first.plusSeconds(3600) // the same wall time again
        assertEquals(LocalTime.of(1, 30), ZonedDateTime.ofInstant(second, ny).toLocalTime())
        assertNull("not again an hour later", s.due(first.toEpochMilli(), second, ny))
        assertNull(s.due(first.toEpochMilli(), second.plusSeconds(1800), ny))
        assertEquals(at(ny, 2026, 11, 2, 1, 30), s.next(first, ny))
    }

    @Test fun midnightWeeklyAcrossDstKeepsTheDay() {
        val s = weekly(DayOfWeek.SUNDAY, h = 0, m = 0)
        // 2026-03-08 is the spring-forward Sunday in New York.
        assertEquals(at(ny, 2026, 3, 8, 0), s.next(at(ny, 2026, 3, 7, 12), ny))
        assertEquals(at(ny, 2026, 3, 15, 0), s.next(at(ny, 2026, 3, 8, 0), ny))
    }

    // --- parsing ---

    private fun sched(kind: String, time: String, vararg days: Int) = JSONObject().put("kind", kind).put("time", time).put("days", JSONArray(days.toList()))

    @Test fun scheduleParsing() {
        val s = BackupsCore.parseSchedule(sched("weekly", "04:15", 1, 5, 7)).getOrThrow()
        assertTrue(s.weekly); assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY, DayOfWeek.SUNDAY), s.days); assertEquals(LocalTime.of(4, 15), s.time)
        assertEquals("[1,5,7]", s.toJson().getJSONArray("days").toString())
        val d = BackupsCore.parseSchedule(sched("daily", "9:05")).getOrThrow()
        assertFalse(d.weekly); assertEquals(7, d.days.size); assertEquals("09:05", d.toJson().getString("time"))
        for (bad in listOf(sched("weekly", "04:15"), sched("weekly", "25:00", 1), sched("weekly", "04:60", 1), sched("monthly", "04:00", 1),
            sched("weekly", "04:00", 0), sched("weekly", "04:00", 8), sched("daily", "noon"))) assertTrue(bad.toString(), BackupsCore.parseSchedule(bad).isFailure)
        assertTrue(BackupsCore.parseSchedule(null).isFailure)
    }

    private fun body(enabled: Boolean = true, modules: List<String> = listOf("jf"), dest: String = "/storage/ABCD-1234", keep: Int = 7, schedule: JSONObject = sched("daily", "03:00")) =
        JSONObject().put("enabled", enabled).put("modules", JSONArray(modules)).put("destination", dest).put("keep", keep).put("library", false).put("schedule", schedule)

    @Test fun settingsRules() {
        val known = setOf("jf", "sonarr")
        val ok = BackupsCore.settings(body(modules = listOf("jf", "jf", "sonarr")), known).getOrThrow()
        assertEquals(listOf("jf", "sonarr"), ok.modules); assertTrue(ok.enabled); assertFalse(ok.library)
        assertEquals(1, BackupsCore.settings(body(keep = 1), known).getOrThrow().keep)
        assertEquals(50, BackupsCore.settings(body(keep = 50), known).getOrThrow().keep)
        for (keep in listOf(0, 51, -1)) assertTrue(BackupsCore.settings(body(keep = keep), known).isFailure)
        assertTrue(BackupsCore.settings(body(modules = listOf("nope")), known).isFailure)
        assertTrue(BackupsCore.settings(body(modules = listOf("../etc")), known).isFailure)
        assertTrue("on needs a module", BackupsCore.settings(body(modules = emptyList()), known).isFailure)
        assertTrue("on needs a destination", BackupsCore.settings(body(dest = " "), known).isFailure)
        // Off may be saved half way.
        assertTrue(BackupsCore.settings(body(enabled = false, modules = emptyList(), dest = ""), known).isSuccess)
        assertTrue(BackupsCore.settings(body().put("schedule", sched("weekly", "03:00")), known).isFailure)
    }

    @Test fun stateRoundTripsAndSurvivesDamage() {
        val settings = BackupsCore.settings(body(), setOf("jf")).getOrThrow()
        val failed = BackupsCore.Result("jf", 123, false, "Not enough space", null, 0, true)
        val ok = BackupsCore.Result("sonarr", 456, true, null, "sonarr-20260101T000000Z.hdmove", 789, false)
        val s = BackupsCore.State(settings, 999, mapOf("jf" to failed, "sonarr" to ok))
        val back = BackupsCore.parseState(s.toJson().toString())
        assertEquals(999, back.lastSlot); assertEquals(listOf("jf"), back.settings.modules); assertTrue(back.settings.enabled)
        assertEquals("/storage/ABCD-1234", back.settings.destination); assertEquals(7, back.settings.keep)
        assertEquals("Not enough space", back.results["jf"]!!.error); assertNull(back.results["sonarr"]!!.error); assertTrue(back.results["jf"]!!.scheduled)
        assertEquals("sonarr-20260101T000000Z.hdmove", back.results["sonarr"]!!.file); assertEquals(789, back.results["sonarr"]!!.bytes)
        for (bad in listOf(null, "", "not json", "{}", "[]", "{\"settings\":5}", "{\"settings\":{\"keep\":999}}")) {
            val d = BackupsCore.parseState(bad)
            assertFalse(bad.toString(), d.settings.enabled); assertEquals(0, d.lastSlot); assertTrue(d.results.isEmpty())
        }
    }

    @Test fun savedSettingsSurviveAModuleLeavingTheCatalog() {
        val saved = JSONObject().put("settings", body(modules = listOf("gone", "jf"))).put("lastSlot", 5).toString()
        val s = BackupsCore.parseState(saved)
        assertTrue(s.settings.enabled); assertTrue("jf" in s.settings.modules)
    }

    @Test fun summaryNamesWhatFailed() {
        assertNull(BackupsCore.summary(3, emptyList()))
        assertEquals("Not enough space", BackupsCore.summary(1, listOf("A" to "Not enough space")))
        assertEquals("2 of 3 backups failed: A: x; B: y", BackupsCore.summary(3, listOf("A" to "x", "B" to "y")))
    }

    // --- restore ---

    @Test fun preRestoreArchivesAreNamedApartAndNeverCountedByRetention() {
        val t = Instant.parse("2026-12-16T03:04:05Z")
        val name = BackupsCore.preRestoreName("jf", t)
        assertEquals("jf-20261216T030405Z.pre-restore.hdmove", name)
        assertEquals(t, BackupsCore.parsePreRestore(name, "jf"))
        assertNull(BackupsCore.parseName(name, "jf"))
        assertNull(BackupsCore.parsePreRestore(BackupsCore.fileName("jf", t), "jf"))
        assertNull(BackupsCore.parsePreRestore(name, "other"))
        val dir = tmp.newFolder("jf")
        touch(dir, name); touch(dir, "jf-20260101T000000Z.hdmove"); touch(dir, "jf-20260102T000000Z.hdmove")
        assertEquals(listOf("jf-20260101T000000Z.hdmove"), BackupsCore.deletable(dir, "jf", 1).map { it.name })
        assertTrue(BackupsCore.deletable(dir, "jf", 1).none { it.name == name })
    }

    @Test fun listShowsOurFilesNewestFirstAndNothingElse() {
        val dir = tmp.newFolder("jf")
        touch(dir, "jf-20260101T000000Z.hdmove"); touch(dir, "jf-20260103T000000Z.hdmove"); touch(dir, "jf-20260102T000000Z.pre-restore.hdmove")
        touch(dir, "jf-20260105T000000Z.hdmove.partial"); touch(dir, "notes.txt"); touch(dir, "other-20260105T000000Z.hdmove")
        File(dir, "jf-20260106T000000Z.hdmove").mkdirs()
        val l = BackupsCore.list(dir, "jf")
        assertEquals(listOf("jf-20260103T000000Z.hdmove", "jf-20260102T000000Z.pre-restore.hdmove", "jf-20260101T000000Z.hdmove"), l.map { it.name })
        assertEquals(listOf(false, true, false), l.map { it.preRestore })
        assertEquals(1L, l[0].bytes)
        assertTrue(BackupsCore.list(File(tmp.root, "nope"), "jf").isEmpty()); assertTrue(BackupsCore.list(dir, "../x").isEmpty())
    }

    @Test fun onlyAListedBackupOfTheModuleCanBeRestored() {
        val dir = tmp.newFolder("jf"); val outside = tmp.newFile("outside.hdmove")
        touch(dir, "jf-20260101T000000Z.hdmove"); touch(dir, "jf-20260102T000000Z.pre-restore.hdmove"); touch(dir, "x-20260101T000000Z.hdmove")
        assertEquals("jf-20260101T000000Z.hdmove", BackupsCore.restoreSource(dir, "jf", "jf-20260101T000000Z.hdmove")!!.name)
        assertEquals("the undo archive can be restored too", "jf-20260102T000000Z.pre-restore.hdmove", BackupsCore.restoreSource(dir, "jf", "jf-20260102T000000Z.pre-restore.hdmove")!!.name)
        for (bad in listOf("", "../outside.hdmove", "/etc/passwd", "jf-20260101T000000Z.hdmove/../../x", "x-20260101T000000Z.hdmove",
            "jf-20260109T000000Z.hdmove", "jf-20260101T000000Z.hdmove\u0000.x", "..\\x")) assertNull(bad, BackupsCore.restoreSource(dir, "jf", bad))
        assertNull(BackupsCore.restoreSource(dir, "../jf", "jf-20260101T000000Z.hdmove"))
        try { Files.createSymbolicLink(File(dir, "jf-20260103T000000Z.hdmove").toPath(), outside.toPath()) } catch (_: Exception) { return }
        assertNull("a link is never restored from", BackupsCore.restoreSource(dir, "jf", "jf-20260103T000000Z.hdmove"))
    }

    @Test fun archiveMustHoldOnlyThisModulesParts() {
        assertNull(BackupsCore.checkRoots(setOf("data0", "appdata"), 1, false))
        assertNull(BackupsCore.checkRoots(setOf("data0", "data1", "appdata", "library"), 2, true))
        assertNull(BackupsCore.checkRoots(setOf("appdata"), 3, true))
        assertNotNull(BackupsCore.checkRoots(emptySet(), 1, false))
        assertNotNull("a part this module doesn't have", BackupsCore.checkRoots(setOf("data0", "data1"), 1, false))
        assertNotNull("a library for a module without one", BackupsCore.checkRoots(setOf("appdata", "library"), 1, false))
        assertNotNull(BackupsCore.checkRoots(setOf("etc"), 1, true))
    }

    @Test fun restoreNeedsTheModuleNameTyped() {
        assertTrue(BackupsCore.confirms("Jellyfin", "Jellyfin")); assertTrue(BackupsCore.confirms("  jellyfin ", "Jellyfin"))
        assertFalse(BackupsCore.confirms("", "Jellyfin")); assertFalse(BackupsCore.confirms(null, "Jellyfin")); assertFalse(BackupsCore.confirms("Jelly", "Jellyfin"))
        assertFalse(BackupsCore.confirms("", ""))
    }

    @Test fun lastRestoreIsSavedBesideTheBackupResults() {
        val settings = BackupsCore.settings(body(), setOf("jf")).getOrThrow()
        val r = BackupsCore.Result("jf", 5, false, "boom", "jf-20260101T000000Z.hdmove", 9, false)
        val back = BackupsCore.parseState(BackupsCore.State(settings, 1, emptyMap(), mapOf("jf" to r)).toJson().toString())
        assertEquals("boom", back.restores["jf"]!!.error); assertTrue(back.results.isEmpty())
        assertTrue(BackupsCore.parseState(BackupsCore.State(settings, 1, emptyMap()).toJson().toString()).restores.isEmpty())
    }

    @Test fun encryptedNamesAndUploadStatusRoundTrip() {
        val t = Instant.parse("2026-12-16T03:04:05Z")
        val encName = BackupsCore.fileName("jf", t, encrypted = true)
        assertEquals("jf-20261216T030405Z.hdmove.enc", encName)
        assertEquals(t, BackupsCore.parseName(encName, "jf"))
        assertTrue(BackupsCore.isEncryptedName(encName))
        assertFalse(BackupsCore.isEncryptedName(BackupsCore.fileName("jf", t, encrypted = false)))
        assertTrue(BackupsCore.isPartial(BackupsCore.partialName("jf", t, encrypted = true), "jf"))
        val encPre = BackupsCore.preRestoreName("jf", t, encrypted = true)
        assertEquals("jf-20261216T030405Z.pre-restore.hdmove.enc", encPre)
        assertEquals(t, BackupsCore.parsePreRestore(encPre, "jf"))
        assertNull(BackupsCore.parseName(encPre, "jf"))

        // Remote-only mode allows empty local destination when keepLocal is false.
        val remoteJson = JSONObject()
            .put("kind", "webdav")
            .put("webdavUrl", "https://nas.local/dav")
            .put("webdavUser", "alice")
            .put("webdavPath", "homedroid")
            .put("encrypt", true)
            .put("keepLocal", false)
            .put("wifiOnly", true)
            .put("chargingOnly", true)
        val settings = BackupsCore.settings(body(dest = "").put("remote", remoteJson), setOf("jf")).getOrThrow()
        assertEquals(RemoteBackupCore.RemoteKind.WEBDAV, settings.remote.kind)
        assertTrue(settings.remote.encrypt)
        assertFalse(settings.remote.keepLocal)
        assertTrue(BackupsCore.settings(body(dest = "").put("remote", JSONObject(remoteJson.toString()).put("keepLocal", true)), setOf("jf")).isFailure)

        val res = BackupsCore.Result("jf", 10, false, "Saved locally, upload failed: HTTP 507", encName, 4096, true,
            uploadOk = false, uploadError = "HTTP 507", remoteFile = null, encrypted = true, localKept = true)
        val back = BackupsCore.parseState(BackupsCore.State(settings, 2, mapOf("jf" to res)).toJson().toString())
        val r = back.results["jf"]!!
        assertEquals(false, r.uploadOk)
        assertEquals("HTTP 507", r.uploadError)
        assertTrue(r.encrypted)
        assertTrue(r.localKept)
        assertEquals("https://nas.local/dav", back.settings.remote.webdavUrl)
    }
}
