package com.jackwallner.pelojack.workout

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One segment's target, worked out from the instructor's own number.
 *
 * [effortRef] is her number as she said it; [effortUsed] is what the tables were given, after the
 * instructor profile and the level-10 duration rule. [share] is the final multiple of FTP, after
 * the offset and the cap, and [watts] is that in watts.
 */
data class EffortTarget(
    val effortRef: Double,
    val effortUsed: Double,
    val share: Double,
    val watts: Int,
    /** The duration cap lowered the target. */
    val capped: Boolean,
    /** Her 10 was shown as a 9, because the hold was too long for an all-out effort. */
    val downgraded: Boolean,
    /** The instructor profile is not validated yet, so the number is a starting guess. */
    val provisional: Boolean,
)

/**
 * The duration-aware target: the instructor's number, the length of the hold, and the rider's FTP,
 * turned into a power target.
 *
 * Two regimes. A low level (1 to 6) is a fraction of FTP that does not change with duration. A high
 * level (7 to 10) is a fraction of the duration ceiling, so a long hold at her 9 asks for less
 * power than a 30-second one.
 *
 * Nothing here writes a pack or changes a class. It answers a question: what should this hold ask
 * for?
 */
object EffortTargets {
    /**
     * The instructor behind a class, from the pack name it carries. Null when no profile fits, so
     * the caller gets the cautious default.
     */
    fun instructorIdFor(pack: String?): String? = when {
        pack?.contains("Kaleigh", ignoreCase = true) == true -> "kaleigh-cohen"
        else -> null
    }

    /** The instructor's profile, or a cautious default for an instructor nobody has profiled. */
    fun profile(config: EffortConfig, instructorId: String?): InstructorProfile =
        config.instructorProfiles[instructorId]
            ?: InstructorProfile(
                displayName = instructorId ?: "Unknown instructor",
                scale = config.unknownInstructorScale,
                levelToEffort = (1..10).associateWith { it.toDouble() },
                validated = false,
            )

    /**
     * The most a typical rider holds for [seconds], as a multiple of FTP.
     * Anchors are joined in log(seconds), which is how endurance power falls.
     */
    fun ceilingMultiple(config: EffortConfig, seconds: Double): Double {
        val anchors = config.ceilingAnchors
        val time = seconds.coerceAtLeast(1.0)
        if (time <= anchors.first().seconds) return anchors.first().multiple
        if (time >= anchors.last().seconds) return anchors.last().multiple
        val upperIndex = anchors.indexOfFirst { it.seconds >= time }
        val upper = anchors[upperIndex]
        val lower = anchors[upperIndex - 1]
        val part = ln(time / lower.seconds) / ln(upper.seconds.toDouble() / lower.seconds)
        return lower.multiple + (upper.multiple - lower.multiple) * part
    }

    /** The effort the tables use: her number turned through the profile, then held to 1 to 10. */
    fun effortUsed(config: EffortConfig, profile: InstructorProfile, effortRef: Double): Double {
        val used = if (profile.scale == "effort") {
            effortRef
        } else {
            between(profile.levelToEffort, effortRef)
        }
        return used.coerceIn(1.0, 10.0)
    }

    /** How much two or more hard blocks already ridden take off this one. */
    fun fatigueMultiplier(config: EffortConfig, completedBlocks: Int): Double =
        1.0 - min(config.fatigue.maxTotal, config.fatigue.perBlock * completedBlocks.coerceAtLeast(0))

    /**
     * The target for one hold.
     *
     * While the instructor profile is not validated, [calibrationOffset] is ignored and the config's
     * validation offset (1.0) is used instead. That keeps a flat error in the level map from hiding
     * behind the rider's own tuning.
     */
    fun target(
        config: EffortConfig,
        profile: InstructorProfile,
        effortRef: Double,
        seconds: Int,
        ftpWatts: Double,
        calibrationOffset: Double = 1.0,
        completedBlocks: Int = 0,
    ): EffortTarget {
        var used = effortUsed(config, profile, effortRef)
        var downgraded = false
        if (used >= 10.0 - 1e-9 && seconds > config.effort10MaxSeconds) {
            used = 9.0
            downgraded = true
        }

        val ceiling = ceilingMultiple(config, seconds.toDouble())
        val regime = if (used < 7.0) {
            between(config.steadyFractionOfFtp, used)
        } else {
            between(config.ceilingFraction, used) * ceiling *
                fatigueMultiplier(config, completedBlocks)
        }

        val offset = if (profile.validated) calibrationOffset else config.validation.offset
        val wanted = regime * offset
        // The cap is the most power a rider can hold for this length. It is marked only when it
        // takes off more than the small margin, so a target that sits exactly on the cap (her 10 at
        // an all-out length) still counts as uncapped and can be tuned.
        val capped = ceiling < wanted * (1.0 - config.capMarginShare)
        val share = min(wanted, ceiling)
        return EffortTarget(
            effortRef = effortRef,
            effortUsed = used,
            share = share,
            watts = (share * ftpWatts).roundToInt(),
            capped = capped,
            downgraded = downgraded,
            provisional = !profile.validated,
        )
    }

    /** The value of a step map at a fractional key, joined by a straight line. */
    private fun between(map: Map<Int, Double>, key: Double): Double {
        val keys = map.keys.sorted()
        val low = keys.lastOrNull { it <= key } ?: keys.first()
        val high = keys.firstOrNull { it >= key } ?: keys.last()
        val lowValue = map.getValue(low)
        if (high == low) return lowValue
        val highValue = map.getValue(high)
        return lowValue + (highValue - lowValue) * (key - low) / (high - low)
    }
}
