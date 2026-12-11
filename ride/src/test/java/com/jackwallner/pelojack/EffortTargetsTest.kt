package com.jackwallner.pelojack

import com.jackwallner.pelojack.profile.EffortPoint
import com.jackwallner.pelojack.profile.Settings
import com.jackwallner.pelojack.workout.EffortConfig
import com.jackwallner.pelojack.workout.EffortTargets
import com.jackwallner.pelojack.workout.EffortZones
import com.jackwallner.pelojack.workout.InstructorProfile
import com.jackwallner.pelojack.workout.LegacyFtp
import com.jackwallner.pelojack.workout.Workout
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The duration-aware target, against the numbers in spec revision 2 and its section 6 and 8
 * examples.
 */
class EffortTargetsTest {
    private val config = EffortConfig.parse(File("src/main/assets/effort_config.json").readText())
    private val kaleigh = EffortTargets.profile(config, "kaleigh-cohen")

    /** Her profile as it will look after the three-rider round. */
    private val validated = kaleigh.copy(validated = true)

    /** The target as a multiple of FTP. */
    private fun share(
        level: Double,
        seconds: Int,
        profile: InstructorProfile = kaleigh,
        offset: Double = 1.0,
        blocks: Int = 0,
    ): Double = EffortTargets.target(config, profile, level, seconds, 150.0, offset, blocks).share

    private fun watts(level: Double, seconds: Int, ftp: Double = 150.0, blocks: Int = 0): Double =
        EffortTargets.target(config, kaleigh, level, seconds, ftp, 1.0, blocks).share * ftp

    @Test
    fun theShippedConfigIsUnvalidatedAndHoldsTheOffset() {
        assertEquals("Kaleigh Cohen", kaleigh.displayName)
        assertEquals("resistance", kaleigh.scale)
        assertFalse(kaleigh.validated)
        assertEquals(1.0, config.validation.offset, 1e-9)
        assertEquals(3, config.validation.riders)
        // The old test held level 10 for 20 seconds, not 30.
        assertEquals(20, config.legacyHoldSeconds.getValue(10))
        assertEquals(30, config.legacyHoldSeconds.getValue(9))
    }

    @Test
    fun theGoldenTargetsFromTheSpec() {
        // FTP 150 W, effort used = her level, no fatigue, offset 1.0.
        assertEquals(93.0, watts(5.0, 45), 1e-6)
        assertEquals(93.0, watts(5.0, 1200), 1e-6)
        assertEquals(111.0, watts(6.0, 300), 1e-6)
        assertEquals(146.6, watts(7.0, 300), 0.05)
        assertEquals(251.1, watts(8.0, 30), 0.05)
        assertEquals(174.4, watts(8.0, 180), 0.05)
        assertEquals(146.5, watts(8.0, 1200), 0.05)
        assertEquals(183.8, watts(9.0, 180), 0.1)
        assertEquals(225.0, watts(10.0, 60), 0.05)
    }

    @Test
    fun theCeilingInterpolatesInLogSeconds() {
        assertEquals(1.95, EffortTargets.ceilingMultiple(config, 10.0), 1e-9)
        assertEquals(1.80, EffortTargets.ceilingMultiple(config, 30.0), 1e-9)
        assertEquals(1.00, EffortTargets.ceilingMultiple(config, 7200.0), 1e-9)
        assertEquals(1.6245, EffortTargets.ceilingMultiple(config, 45.0), 1e-4)
    }

    @Test
    fun aLowLevelDoesNotChangeWithDuration() {
        assertEquals(watts(5.0, 20), watts(5.0, 3600), 1e-9)
        assertEquals(watts(6.0, 60), watts(6.0, 900), 1e-9)
    }

    @Test
    fun aHarderLevelNeverAsksForLess() {
        val shares = (1..10).map { share(it.toDouble(), 300) }
        assertEquals(shares.sorted(), shares)
    }

    @Test
    fun aHigherLevelAtAFixedShortDurationNeverAsksForLess() {
        listOf(20, 30, 60, 180, 300, 1200).forEach { seconds ->
            val shares = (7..10).map { share(it.toDouble(), seconds) }
            assertEquals("$seconds s", shares.sorted(), shares)
        }
    }

    @Test
    fun aLongerHoldAtAHardLevelNeverAsksForMore() {
        val shares = listOf(20, 30, 60, 120, 180, 300, 600, 1200, 3600).map { share(9.0, it) }
        assertEquals(shares.sortedDescending(), shares)
    }

    @Test
    fun theCapAlwaysHolds() {
        (1..10).forEach { level ->
            listOf(20, 30, 60, 180, 600, 1800, 3600).forEach { seconds ->
                listOf(1.0, 1.15).forEach { offset ->
                    val capped = share(level.toDouble(), seconds, validated, offset)
                    assertTrue(
                        "level $level at $seconds s",
                        capped <= EffortTargets.ceilingMultiple(config, seconds.toDouble()) + 1e-9,
                    )
                }
            }
        }
    }

    @Test
    fun levelTenAtAnAllOutLengthIsNotMarkedCapped() {
        val atOnce = EffortTargets.target(config, kaleigh, 10.0, 60, 150.0)
        assertFalse("level 10 on the cap must stay tunable", atOnce.capped)
        assertEquals(225.0, atOnce.watts.toDouble(), 1.0)

        // A big lift past the margin: the cap takes over, and the segment says so.
        val raised = EffortTargets.target(config, validated, 10.0, 60, 150.0, 1.15)
        assertTrue(raised.capped)
        assertEquals(225.0, raised.watts.toDouble(), 1.0)
    }

    @Test
    fun theCapExampleFromSectionEight() {
        // Level 8 for 20 minutes, offset 1.15: 168.4 W wanted, 157.5 W cap, so it is capped.
        val target = EffortTargets.target(config, validated, 8.0, 1200, 150.0, 1.15)
        assertEquals(1.05, target.share, 1e-9)
        assertTrue(target.capped)
        assertEquals(157.5, target.share * 150.0, 0.05)
        // Without the offset it fits under the cap and is not marked.
        assertFalse(EffortTargets.target(config, validated, 8.0, 1200, 150.0, 1.0).capped)
    }

    @Test
    fun theOffsetIsHeldAtOneUntilTheProfileIsValidated() {
        // Level 7 for 5 minutes sits under the cap, so the offset itself is what is measured.
        val plain = EffortTargets.target(config, kaleigh, 7.0, 300, 150.0, 1.0)
        val tuned = EffortTargets.target(config, kaleigh, 7.0, 300, 150.0, 1.15)
        assertEquals(plain.share, tuned.share, 1e-12)
        assertTrue(tuned.provisional)
        // Once validated, the rider's own offset counts again and the guess stops being provisional.
        val after = EffortTargets.target(config, validated, 7.0, 300, 150.0, 1.15)
        assertEquals(plain.share * 1.15, after.share, 1e-9)
        assertFalse(after.provisional)
    }

    @Test
    fun theFatigueExampleFromSectionSix() {
        // Level 8 for 180 s after two earlier level 8 blocks inside ten minutes.
        assertEquals(163.9, watts(8.0, 180, blocks = 2), 0.05)
        assertEquals(174.4, watts(8.0, 180, blocks = 0), 0.05)
    }

    @Test
    fun levelTenIsShownAsNineWhenTheHoldIsTooLong() {
        val long = EffortTargets.target(config, kaleigh, 10.0, 180, 150.0)
        assertTrue(long.downgraded)
        assertEquals(9.0, long.effortUsed, 1e-9)
        assertEquals(share(9.0, 180), share(10.0, 180), 1e-9)
        assertFalse(EffortTargets.target(config, kaleigh, 10.0, 90, 150.0).downgraded)
    }

    @Test
    fun anInstructorWithNoProfileFallsBackToTheUnknownScale() {
        val unknown = EffortTargets.profile(config, "somebody-else")
        assertEquals("resistance", unknown.scale)
        assertFalse(unknown.validated)
        assertEquals(8.0, EffortTargets.effortUsed(config, unknown, 8.0), 1e-9)
        assertEquals("Unknown instructor", EffortTargets.profile(config, null).displayName)
    }

    @Test
    fun aFractionalHerNumberIsInterpolated() {
        val half = share(8.5, 60)
        assertEquals((share(8.0, 60) + share(9.0, 60)) / 2, half, 1e-9)
        assertEquals(8.5, EffortTargets.target(config, kaleigh, 8.5, 60, 150.0).effortUsed, 1e-9)
    }

    @Test
    fun theLegacyFtpIsFittedFromEverySavedLevel() {
        // Watts a rider with FTP 150 would have saved on the old 30-second test.
        val map = mapOf(
            7 to EffortPoint(resistance = 40, cadence = 80, watts = 230),
            8 to EffortPoint(resistance = 45, cadence = 75, watts = 251),
            9 to EffortPoint(resistance = 55, cadence = 70, watts = 265),
        )
        val estimate = LegacyFtp.estimate(map, config)!!
        assertEquals(150.0, estimate.watts.toDouble(), 2.0)
        assertEquals(listOf(7, 8, 9), estimate.levels)
        assertTrue("spread ${estimate.spread}", estimate.spread < 0.05)
    }

    @Test
    fun levelTenIsFittedWithItsTwentySecondHold() {
        // 1.95 x FTP, not 1.80: the old test held level 10 for 20 seconds.
        val estimate = LegacyFtp.estimate(mapOf(10 to EffortPoint(60, 65, 292)), config)!!
        assertEquals(150.0, estimate.watts.toDouble(), 2.0)
    }

    @Test
    fun noSavedNumbersGiveNoLegacyFtp() {
        assertNull(LegacyFtp.estimate(emptyMap(), config))
        assertNull(LegacyFtp.estimate(mapOf(8 to EffortPoint(45, 75, 0)), config))
    }

    @Test
    fun keepsTheInstructorsNumberAsEffortRef() {
        val her = Workout.parse(
            """
            {"id": "ref", "name": "8 min Her number", "category": "intervals",
             "segments": [{"name": "Hold", "seconds": 255, "effortRef": 8.5},
                          {"name": "Hold", "seconds": 60, "effortRef": 9}]}
            """,
        )
        assertEquals(8.5, her.segments[0].effortRef!!, 1e-9)
        assertNull(her.segments[0].effort)
        assertEquals(9.0, her.segments[1].effortLevel!!, 1e-9)
        assertEquals(her, Workout.parse(her.toJson().toString()))
    }

    @Test
    fun readsAnOldEffortSegmentAsHerNumberToo() {
        val old = Workout.parse(
            """{"id": "old", "name": "5 min Effort", "segments": [{"name": "Hold", "seconds": 30, "effort": 8}]}""",
        )
        assertNull(old.segments[0].effortRef)
        assertEquals(8.0, old.segments[0].effortLevel!!, 1e-9)
    }

    @Test
    fun theTrySwitchShipsOffAndSurvivesARoundTrip() {
        assertFalse(Settings().durationTargets)
        assertTrue(Settings.fromJson(Settings().copy(durationTargets = true).toJson()).durationTargets)
        assertFalse(Settings.fromJson(Settings().toJson()).durationTargets)
    }

    @Test
    fun theInstructorComesFromThePackName() {
        assertEquals("kaleigh-cohen", EffortTargets.instructorIdFor("Kaleigh Cohen \u00b7 Over 25 min"))
        assertNull(EffortTargets.instructorIdFor("GCN Training"))
        assertNull(EffortTargets.instructorIdFor(null))
    }

    /**
     * The one-class log: every part of one class, with today's target and the new one.
     *
     * FTP 150 W, no saved map and no calibration, so the old target is the middle of her effort
     * zone and the new one is duration-aware. Nothing is written: the pack is only read.
     */
    @Test
    fun logsOldAndNewTargetsForOneClass() {
        val classes = JSONObject(File("../packs/kaleigh-long.json").readText()).getJSONArray("classes")
        val item = (0 until classes.length()).map { classes.getJSONObject(it) }
            .first { it.getString("id") == "kaleigh-empowering-31" }
        val workout = Workout.parse(item.toString())
        val ftp = 150

        println("Class: ${workout.name}")
        println(
            "Parts: ${workout.segments.size}, ${workout.totalSeconds / 60} min, FTP $ftp W, " +
                "offset held at ${config.validation.offset}",
        )
        println("%-6s %-8s %-5s %-9s %-9s %s".format("START", "SECONDS", "REF", "OLD (W)", "NEW (W)", "NOTES"))
        var start = 0
        var gradedSeconds = 0
        var oldTotal = 0.0
        var newTotal = 0.0
        workout.segments.forEach { segment ->
            val level = segment.effortLevel
            val old = level?.let { EffortZones.watts(it.toInt(), ftp).let { range -> (range.first + range.last) / 2 } }
            val target = level?.let { EffortTargets.target(config, kaleigh, it, segment.seconds, ftp.toDouble()) }
            val notes = buildList {
                if (target?.capped == true) add("capped")
                if (target?.downgraded == true) add("shown as 9")
                if (target != null) add("provisional")
            }.joinToString(", ")
            println(
                "%-6s %-8d %-5s %-9s %-9s %s".format(
                    "%d:%02d".format(start / 60, start % 60),
                    segment.seconds,
                    level?.toString() ?: "-",
                    old?.toString() ?: "-",
                    target?.watts?.toString() ?: "-",
                    notes,
                ),
            )
            if (old != null && target != null) {
                oldTotal += old.toDouble() * segment.seconds
                newTotal += target.watts * segment.seconds
                gradedSeconds += segment.seconds
            }
            start += segment.seconds
        }
        println(
            "Mean over the graded parts: old %.1f W, new %.1f W".format(
                oldTotal / gradedSeconds,
                newTotal / gradedSeconds,
            ),
        )

        // The log reads the pack and changes nothing: this class still carries her old numbers.
        assertTrue(workout.segments.all { it.effortRef == null })
        assertTrue(workout.segments.any { it.effort != null })
        assertEquals("31 min EMPOWERING Indoor Cycling Class", workout.name)
    }
}
