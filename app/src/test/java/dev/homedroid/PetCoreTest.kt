package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetCoreTest {
    private val min = 60_000L
    private val t0 = 1_700_000_000_000L
    private fun fresh() = PetCore.State(lastUpdateMs = t0)

    @Test fun newPetIsStampedNotDecayed() {
        val s = PetCore.step(PetCore.State(), PetCore.Inputs(), t0)
        assertEquals(80.0, s.hunger, 0.0)
        assertEquals(t0, s.lastUpdateMs)
    }

    @Test fun hungerFallsOnePointPerTwentyMinutes() {
        val s = PetCore.step(fresh(), PetCore.Inputs(), t0 + 60 * min)
        assertEquals(77.0, s.hunger, 1e-9)
    }

    @Test fun smallStepsAddUpTheSameAsOneBigStep() {
        var s = fresh()
        for (k in 1..1200) s = PetCore.step(s, PetCore.Inputs(), t0 + k * 3_000L) // 3 s samples for an hour
        assertEquals(PetCore.step(fresh(), PetCore.Inputs(), t0 + 60 * min).hunger, s.hunger, 1e-6)
    }

    @Test fun sameTimeSameInputsChangesNothing() {
        val i = PetCore.Inputs(charging = true)
        val a = PetCore.step(fresh(), i, t0 + 10 * min)
        assertEquals(a, PetCore.step(a, i, t0 + 10 * min))
    }

    @Test fun offlineCatchUpIsCappedAtThreeDays() {
        val week = PetCore.step(fresh(), PetCore.Inputs(), t0 + 7 * 24 * 60 * min)
        val three = PetCore.step(fresh(), PetCore.Inputs(), t0 + 3 * 24 * 60 * min)
        assertEquals(three.hunger, week.hunger, 1e-9)
        assertEquals(0.0, week.hunger, 0.0)
    }

    @Test fun needsNeverLeaveZeroToHundred() {
        val s = PetCore.step(PetCore.State(hunger = 99.0, lastUpdateMs = t0), PetCore.Inputs(charging = true), t0 + min)
        assertEquals(100.0, s.hunger, 0.0)
        assertTrue(PetCore.step(fresh(), PetCore.Inputs(), t0 + 10_000 * min).energy >= 0.0)
    }

    @Test fun clockMovedBackwardsDoesNotDecay() {
        val s = PetCore.step(fresh(), PetCore.Inputs(), t0 - 5 * min)
        assertEquals(80.0, s.hunger, 0.0)
        assertEquals(t0 - 5 * min, s.lastUpdateMs)
    }

    @Test fun chargingFeedsOncePerCharge() {
        val on = PetCore.Inputs(charging = true)
        val a = PetCore.step(PetCore.State(hunger = 10.0, lastUpdateMs = t0), on, t0)
        assertEquals(40.0, a.hunger, 1e-9)
        val b = PetCore.step(a, on, t0 + 3_000)
        assertEquals(40.0, b.hunger, 0.01) // no second bonus while still plugged in
        val c = PetCore.step(PetCore.step(b, PetCore.Inputs(), t0 + 4_000), on, t0 + 5_000)
        assertTrue(c.hunger > 65.0) // unplugged, then plugged in again
    }

    @Test fun healthyServerLiftsMoodOnlyWhenTied() {
        val on = PetCore.Inputs(serverRunning = true, serverActive = true)
        val tied = PetCore.step(fresh(), on, t0 + 120 * min)
        val untied = PetCore.step(fresh(), on.copy(serverTie = false), t0 + 120 * min)
        assertTrue(tied.mood > untied.mood)
        assertEquals(80.0 - 120 / 30.0, untied.mood, 1e-9)
    }

    @Test fun attentionWorriesOnlyWhenTied() {
        val s = fresh()
        assertEquals(PetCore.Mood.WORRIED, PetCore.mood(s, PetCore.Inputs(serverRunning = true, attention = 2)))
        assertEquals(PetCore.Mood.HAPPY, PetCore.mood(s, PetCore.Inputs(serverRunning = true, attention = 2, serverTie = false)))
    }

    @Test fun moodPriority() {
        val i = PetCore.Inputs()
        assertEquals(PetCore.Mood.SLEEPING, PetCore.mood(fresh().copy(hunger = 5.0), i.copy(night = true)))
        assertEquals(PetCore.Mood.WORRIED, PetCore.mood(fresh().copy(hunger = 5.0), i.copy(attention = 1)))
        assertEquals(PetCore.Mood.HUNGRY, PetCore.mood(fresh().copy(hunger = 5.0, energy = 20.0), i))
        assertEquals(PetCore.Mood.SLEEPY, PetCore.mood(fresh().copy(energy = 20.0), i))
        assertEquals(PetCore.Mood.MEH, PetCore.mood(fresh().copy(mood = 30.0), i))
        assertEquals(PetCore.Mood.CONTENT, PetCore.mood(fresh().copy(mood = 55.0), i))
        assertEquals(PetCore.Mood.HAPPY, PetCore.mood(fresh(), i))
    }

    @Test fun nightRestoresEnergyAndLowBatteryDrainsIt() {
        val night = PetCore.step(PetCore.State(energy = 50.0, lastUpdateMs = t0), PetCore.Inputs(night = true), t0 + 100 * min)
        assertEquals(60.0, night.energy, 1e-9)
        val low = PetCore.step(PetCore.State(energy = 50.0, lastUpdateMs = t0), PetCore.Inputs(battery = 10), t0 + 90 * min)
        val normal = PetCore.step(PetCore.State(energy = 50.0, lastUpdateMs = t0), PetCore.Inputs(battery = 80), t0 + 90 * min)
        assertTrue(low.energy < normal.energy)
        val chargingLow = PetCore.step(PetCore.State(energy = 50.0, lastUpdateMs = t0), PetCore.Inputs(battery = 10, charging = true), t0 + 90 * min)
        assertEquals(normal.energy, chargingLow.energy, 1e-9)
    }

    @Test fun feedAndPlayRespectCooldowns() {
        val s = fresh().copy(hunger = 10.0, mood = 50.0)
        val fed = PetCore.feed(s, t0)
        assertEquals(30.0, fed.hunger, 0.0)
        assertEquals(fed, PetCore.feed(fed, t0 + 9 * min))
        assertEquals(50.0, PetCore.feed(fed, t0 + 10 * min).hunger, 0.0)
        val played = PetCore.play(s, t0)
        assertEquals(60.0, played.mood, 0.0)
        assertEquals(played, PetCore.play(played, t0 + 29_000))
        assertEquals(70.0, PetCore.play(played, t0 + 30_000).mood, 0.0)
    }

    @Test fun poseFollowsMood() {
        assertEquals(PetCore.Pose.SLEEP, PetCore.pickPose(PetCore.Mood.SLEEPING, 10))
        assertEquals(PetCore.Pose.SLEEP, PetCore.pickPose(PetCore.Mood.SLEEPY, 99))
        assertEquals(PetCore.Pose.HUNGRY, PetCore.pickPose(PetCore.Mood.HUNGRY, 50))
        assertEquals(PetCore.Pose.WORRIED, PetCore.pickPose(PetCore.Mood.WORRIED, 50))
        assertEquals(PetCore.Pose.SIT, PetCore.pickPose(PetCore.Mood.HAPPY, 10))
        assertEquals(PetCore.Pose.PLAY, PetCore.pickPose(PetCore.Mood.HAPPY, 50))
        assertEquals(PetCore.Pose.LIE, PetCore.pickPose(PetCore.Mood.HAPPY, 90))
        assertEquals(PetCore.Pose.LIE, PetCore.pickPose(PetCore.Mood.CONTENT, 10))
        assertEquals(PetCore.Pose.SIT, PetCore.pickPose(PetCore.Mood.CONTENT, 70))
        assertEquals(PetCore.Pose.SIT, PetCore.pickPose(PetCore.Mood.HAPPY, 90, vary = false))
    }

    @Test fun poseRandomIsStablePerSlotAndInRange() {
        val a = PetCore.poseRandom(t0)
        assertEquals(a, PetCore.poseRandom(t0 + 1_000))
        val seen = HashSet<Int>()
        for (k in 0 until 200) {
            val r = PetCore.poseRandom(t0 + k * PetCore.POSE_SLOT_MINUTES * min)
            assertTrue(r in 0..99)
            seen += r
        }
        assertTrue(seen.size > 30)
    }

    @Test fun tapAndSnackOverrideIdlePoseForAWhile() {
        val s = fresh().copy(lastPlayMs = t0)
        assertEquals(PetCore.Pose.PLAY, PetCore.pose(PetCore.Mood.CONTENT, s, t0 + 59_000, true))
        assertNotEquals(PetCore.Pose.PLAY, PetCore.pose(PetCore.Mood.WORRIED, s, t0 + 61_000, true))
        assertEquals(PetCore.Pose.SLEEP, PetCore.pose(PetCore.Mood.SLEEPING, s, t0 + 1_000, true))
        val fed = fresh().copy(lastFeedMs = t0)
        assertEquals(PetCore.Pose.SIT, PetCore.pose(PetCore.Mood.HUNGRY, fed, t0 + 5_000, true))
        assertEquals(PetCore.Pose.HUNGRY, PetCore.pose(PetCore.Mood.HUNGRY, fed, t0 + 25_000, true))
    }

    @Test fun nameIsCleaned() {
        assertEquals("Mochi", PetCore.cleanName(null))
        assertEquals("Mochi", PetCore.cleanName("   "))
        assertEquals("Tom", PetCore.cleanName("  Tom\n\t"))
        assertEquals(16, PetCore.cleanName("x".repeat(40)).length)
        assertEquals("Mochi", PetCore.cleanName("\u0000\u0007"))
    }

    @Test fun serializeRoundTrips() {
        val s = PetCore.State(12.5, 67.25, 3.0, 1_700_000_123_456L, 5L, 9L, true)
        assertEquals(s, PetCore.parse(PetCore.serialize(s)))
    }

    @Test fun parseToleratesGarbage() {
        val d = PetCore.State()
        assertEquals(d, PetCore.parse(null))
        assertEquals(d, PetCore.parse(""))
        assertEquals(d, PetCore.parse("2;1;2;3;4;5;6;0"))
        assertEquals(d, PetCore.parse("1;x;2;3;4;5;6;0"))
        assertEquals(d, PetCore.parse("1;1;2"))
        val c = PetCore.parse("1;500;-5;NaN;-9;-9;-9;1")
        assertEquals(100.0, c.hunger, 0.0); assertEquals(0.0, c.mood, 0.0); assertEquals(80.0, c.energy, 0.0)
        assertEquals(0L, c.lastUpdateMs)
    }

    @Test fun coatIdsRoundTripAndUnknownFallsBack() {
        for (c in PetCore.Coat.entries) assertEquals(c, PetCore.Coat.of(c.id))
        assertEquals(PetCore.Coat.CALICO, PetCore.Coat.of("nope"))
        assertEquals(PetCore.Pose.SIT, PetCore.Pose.of(null))
    }

    @Test fun nightColoursAreRedOfTheSameBrightnessOrder() {
        val night = PetCore.Look(night = true)
        fun red(c: Int) = (c shr 16) and 0xFF
        val white = PetCore.mapColor(0xFFFFFFFF.toInt(), night)
        val grey = PetCore.mapColor(0xFF808080.toInt(), night)
        val black = PetCore.mapColor(0xFF000000.toInt(), night)
        assertTrue(red(white) > red(grey)); assertTrue(red(grey) > red(black))
        for (c in listOf(white, grey, black)) { assertTrue(((c shr 8) and 0xFF) < red(c) / 8 + 1); assertTrue((c and 0xFF) < red(c) / 8 + 1) }
        assertEquals(0xFF, (white ushr 24))
    }

    @Test fun dimmingScalesAndFullColourOffTintsWithAccent() {
        val half = PetCore.mapColor(0xFFFFFFFF.toInt(), PetCore.Look(level = 0.5f))
        assertEquals(128, (half shr 16) and 0xFF)
        assertEquals(0xFFFFFFFF.toInt(), PetCore.mapColor(0xFFFFFFFF.toInt(), PetCore.Look()))
        val accent = 0xFF336699.toInt()
        val tint = PetCore.mapColor(0xFFFFFFFF.toInt(), PetCore.Look(fullColour = false, accent = accent))
        assertTrue(((tint shr 16) and 0xFF) < ((tint and 0xFF)))
    }

    @Test fun animationCurvesStayInRange() {
        var closed = 0
        for (k in 0 until 5000) {
            val t = k / 1000.0
            assertTrue(PetCore.breath(t) in 1.0..1.0251)
            assertTrue(PetCore.tail(t) in -10.0001..14.0001)
            assertTrue(PetCore.zAlpha(t, 2) in 0.549..1.001)
            if (PetCore.blink(t) < 1.0) closed++
        }
        assertEquals(300, closed)
        assertFalse(PetCore.blink(1.0) < 1.0)
        assertEquals(1.0, PetCore.breath(0.0), 1e-9)
        assertEquals(0.1, PetCore.blink(4.6), 0.0)
        assertEquals(0.1, PetCore.blink(9.6), 0.0)
    }
}
