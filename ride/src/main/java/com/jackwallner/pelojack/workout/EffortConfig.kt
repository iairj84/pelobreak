package com.jackwallner.pelojack.workout

import org.json.JSONObject

/** One duration ceiling point: the most power a typical rider holds for [seconds]. */
data class CeilingAnchor(val seconds: Int, val multiple: Double)

/** How much each completed hard block takes off the next one. */
data class FatigueRule(
    val windowSeconds: Int,
    val minEffort: Double,
    val minSegmentSeconds: Int,
    val perBlock: Double,
    val maxTotal: Double,
)

/** The limits the auto-tune lives inside. */
data class Tuning(
    val stepMin: Double,
    val stepMax: Double,
    val driftMin: Double,
    val driftMax: Double,
    val ftpStep: Double,
    val ftpDriftMax: Double,
)

/**
 * The one-off validation round. Until an instructor profile is `validated`, every target uses
 * [offset], so an error in the level map cannot be absorbed by the rider's own calibration.
 */
data class Validation(val riders: Int, val offset: Double)

/**
 * What one instructor's numbers mean. `scale` is "effort" (how hard it feels) or "resistance"
 * (a knob level on her bike), and [levelToEffort] turns her number into the effort the tables use.
 * It starts as identity and only changes from a validation round.
 */
data class InstructorProfile(
    val displayName: String,
    val scale: String,
    val levelToEffort: Map<Int, Double>,
    val validated: Boolean,
)

/**
 * Every number the effort model uses, loaded from `assets/effort_config.json`.
 *
 * The file is shipped with the app and read at runtime, so changing a fraction or an anchor
 * changes behaviour with no code change.
 */
data class EffortConfig(
    val ceilingAnchors: List<CeilingAnchor>,
    val steadyFractionOfFtp: Map<Int, Double>,
    val ceilingFraction: Map<Int, Double>,
    val effort10MaxSeconds: Int,
    val bandPercent: Int,
    val capMarginShare: Double,
    /**
     * How long the old "Map my effort" test held each level. It was 30 seconds for levels 1 to 9
     * and 20 seconds for level 10, so a saved wattage is turned back into an FTP with the right
     * duration ceiling for its own level.
     */
    val legacyHoldSeconds: Map<Int, Int>,
    val levelDefaultsFtpWatts: Map<String, Int>,
    val validation: Validation,
    val fatigue: FatigueRule,
    val tuning: Tuning,
    val instructorProfiles: Map<String, InstructorProfile>,
    val unknownInstructorScale: String,
) {
    companion object {
        fun parse(json: String): EffortConfig {
            val root = JSONObject(json)
            val anchors = root.getJSONArray("ceilingAnchors").let { array ->
                (0 until array.length()).map { index ->
                    val item = array.getJSONObject(index)
                    CeilingAnchor(item.getInt("seconds"), item.getDouble("multiple"))
                }
            }
            require(anchors.size >= 2) { "effort_config needs at least two ceiling anchors" }
            require(anchors.zipWithNext().all { (a, b) -> b.seconds > a.seconds && b.multiple < a.multiple }) {
                "ceiling anchors must grow in seconds and fall in multiple"
            }

            val steady = numbers(root.getJSONObject("steadyFractionOfFtp"))
            val ceiling = numbers(root.getJSONObject("ceilingFraction"))
            require(steady.isNotEmpty() && ceiling.isNotEmpty()) { "effort_config needs both regimes" }

            val holds = root.getJSONObject("legacyHoldSeconds").let { item ->
                item.keys().asSequence().mapNotNull { key ->
                    key.toIntOrNull()?.let { it to item.getInt(key) }
                }.toMap()
            }
            require(holds.isNotEmpty()) { "effort_config needs legacyHoldSeconds" }

            val defaults = root.getJSONObject("levelDefaultsFtpWatts").let { item ->
                item.keys().asSequence().associateWith { item.getInt(it) }
            }
            val validation = root.getJSONObject("validation")
            val fatigue = root.getJSONObject("fatigue")
            val tuning = root.getJSONObject("tuning")
            val profiles = root.getJSONObject("instructorProfiles").let { item ->
                item.keys().asSequence().associateWith { id -> profile(item.getJSONObject(id)) }
            }

            return EffortConfig(
                ceilingAnchors = anchors,
                steadyFractionOfFtp = steady,
                ceilingFraction = ceiling,
                effort10MaxSeconds = root.getInt("effort10MaxSeconds"),
                bandPercent = root.getInt("bandPercent"),
                capMarginShare = root.getDouble("capMarginShare"),
                legacyHoldSeconds = holds,
                levelDefaultsFtpWatts = defaults,
                validation = Validation(validation.getInt("riders"), validation.getDouble("offset")),
                fatigue = FatigueRule(
                    windowSeconds = fatigue.getInt("windowSeconds"),
                    minEffort = fatigue.getDouble("minEffort"),
                    minSegmentSeconds = fatigue.getInt("minSegmentSeconds"),
                    perBlock = fatigue.getDouble("perBlock"),
                    maxTotal = fatigue.getDouble("maxTotal"),
                ),
                tuning = Tuning(
                    stepMin = tuning.getDouble("stepMin"),
                    stepMax = tuning.getDouble("stepMax"),
                    driftMin = tuning.getDouble("driftMin"),
                    driftMax = tuning.getDouble("driftMax"),
                    ftpStep = tuning.getDouble("ftpStep"),
                    ftpDriftMax = tuning.getDouble("ftpDriftMax"),
                ),
                instructorProfiles = profiles,
                unknownInstructorScale = root.optString("unknownInstructorScale", "resistance"),
            )
        }

        private fun profile(item: JSONObject) = InstructorProfile(
            displayName = item.optString("displayName"),
            scale = item.optString("scale", "resistance"),
            levelToEffort = numbers(item.getJSONObject("levelToEffort")),
            validated = item.optBoolean("validated", false),
        )

        private fun numbers(item: JSONObject): Map<Int, Double> =
            item.keys().asSequence().mapNotNull { key ->
                key.toIntOrNull()?.let { it to item.getDouble(key) }
            }.toMap()
    }
}
