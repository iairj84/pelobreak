package com.jackwallner.pelojack.workout

/**
 * The rider's own effort scale, 1 to 10, as the talk test describes it.
 *
 * Effort is personal: the same watts is easy for one rider and hard for another, and the same
 * effort can come from a fast light pedal or a slow heavy one. So a class asks for an effort,
 * and the rider's saved numbers say what that effort is on this bike. Until the rider saves
 * them, the zones below give a starting point from FTP.
 *
 * The talk test, as the effort class says it:
 *   2-3   zones 1-2   you can hold a full conversation
 *   4-5   zones 2-3   you can talk in sentences, but you do not want to
 *   6-7   zones 3-4   you can manage only short phrases
 *   8-9   zone 5      you can say a word or two
 *   10    zones 6-7   all out, and only for seconds
 */
object EffortZones {
    /** Power zones an effort lands in. */
    fun zonesFor(effort: Int): IntRange = when (effort.coerceIn(1, 10)) {
        1 -> 1..1
        2, 3 -> 1..2
        4, 5 -> 2..3
        6, 7 -> 3..4
        8, 9 -> 5..5
        else -> 6..7
    }

    /** Watts an effort asks for, from the rider's FTP. */
    fun watts(effort: Int, ftp: Int): IntRange {
        val zones = zonesFor(effort)
        return PowerZones.watts(zones.first, ftp).first..PowerZones.watts(zones.last, ftp).last
    }

    /** Share of FTP to rate a workout by, when a segment only names an effort. */
    fun midShare(effort: Int): Double {
        val zones = zonesFor(effort)
        return (zones.first..zones.last).map(PowerZones::midShare).average()
    }

    /** "Zone 5", or "Zones 3-4". */
    fun label(effort: Int): String {
        val zones = zonesFor(effort)
        return if (zones.first == zones.last) "Zone ${zones.first}" else "Zones ${zones.first}-${zones.last}"
    }
}
