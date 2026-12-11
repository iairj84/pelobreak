package com.jackwallner.pelojack.workout

import com.jackwallner.pelojack.profile.EffortPoint
import kotlin.math.roundToInt

/**
 * An FTP worked back out of the old "Map my effort" numbers.
 *
 * [levels] lists the saved levels the fit used, and [spread] is the gap between the lowest and the
 * highest per-level answer as a share of the middle one. A wide spread means one saved level is
 * out of line with the others, so the estimate is worth less.
 */
data class LegacyFtpEstimate(val watts: Int, val levels: List<Int>, val spread: Double)

/**
 * Turns a saved old map into a starting FTP.
 *
 * Each saved level was a short hold, so its watts are turned back into an FTP with the ceiling for
 * that level's own hold: 30 seconds for levels 1 to 9, 20 seconds for level 10. Every saved level
 * gives one answer, and the middle answer is used, so one odd level cannot set the FTP on its own.
 *
 * Only a starting point: the old holds were short, so their watts are too high to use as long-hold
 * targets.
 */
object LegacyFtp {
    fun estimate(map: Map<Int, EffortPoint>, config: EffortConfig): LegacyFtpEstimate? {
        val answers = map.entries.mapNotNull { (level, point) ->
            val watts = point.watts
            if (level !in 1..10 || watts <= 0) return@mapNotNull null
            val seconds = config.legacyHoldSeconds[level] ?: return@mapNotNull null
            val fraction = if (level <= 6) {
                config.steadyFractionOfFtp[level] ?: return@mapNotNull null
            } else {
                config.ceilingFraction[level] ?: return@mapNotNull null
            }
            val share = fraction * EffortTargets.ceilingMultiple(config, seconds.toDouble())
            if (share <= 0.0) return@mapNotNull null
            level to watts / share
        }.sortedBy { it.second }
        if (answers.isEmpty()) return null

        val middle = answers.size / 2
        val ftp = if (answers.size % 2 == 1) {
            answers[middle].second
        } else {
            (answers[middle - 1].second + answers[middle].second) / 2
        }
        val lowest = answers.first().second
        val highest = answers.last().second
        return LegacyFtpEstimate(
            watts = ftp.roundToInt(),
            levels = answers.map { it.first }.sorted(),
            spread = if (ftp <= 0.0) 0.0 else (highest - lowest) / ftp,
        )
    }
}
