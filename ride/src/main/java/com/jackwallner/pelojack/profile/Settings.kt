package com.jackwallner.pelojack.profile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * What one effort level felt like on this bike: the knob, the legs and the watts.
 *
 * Saved from the effort class, so a class that asks for "effort 8" can show the number this
 * rider found, not a number someone else picked.
 */
data class EffortPoint(val resistance: Int, val cadence: Int, val watts: Int) {
    fun toJson(): JSONObject = JSONObject()
        .put("resistance", resistance)
        .put("cadence", cadence)
        .put("watts", watts)

    companion object {
        fun fromJson(json: JSONObject) = EffortPoint(
            resistance = json.optInt("resistance"),
            cadence = json.optInt("cadence"),
            watts = json.optInt("watts"),
        )
    }
}

/**
 * A class pack that is on the tablet: the instructor's classes, the version downloaded, and how
 * many classes it brought. The pack id is the key in [Settings.packs].
 */
data class PackInstall(val id: String, val name: String, val version: Int, val classes: Int) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("version", version)
        .put("classes", classes)

    companion object {
        fun fromJson(id: String, json: JSONObject) = PackInstall(
            id = id,
            name = json.optString("name", id),
            version = json.optInt("version"),
            classes = json.optInt("classes"),
        )
    }
}

data class Settings(
    val name: String = "",
    val ftp: Int = 150,
    val maxHeartRate: Int = 185,
    val weightLb: Int = 180,
    val metric: Boolean = false,
    /**
     * Move the resistance to each segment's target. Off in PeloBreak's fork: the original Bike's
     * knob is mechanical, so a target is a number to turn to, not something the app can move.
     */
    val autoFollow: Boolean = false,
    /** Hold the power target by adjusting resistance when a segment has one. */
    val erg: Boolean = false,
    val weeklyGoal: Int = 3,
    val heartRateAddress: String? = null,
    val heartRateName: String? = null,
    val bookmarks: Set<String> = emptySet(),
    /** Workouts queued to ride back to back. */
    val stack: List<String> = emptyList(),
    val programId: String? = null,
    val programStartedAt: Long = 0,
    /** Ride screen pieces the rider minimized, e.g. "cadence", "clock" or "music". */
    val hiddenOnRide: Set<String> = emptySet(),
    val hideSystemBars: Boolean = true,
    /** Effort 1-10 to the numbers this rider found for it, from the effort class. */
    val effortMap: Map<Int, EffortPoint> = emptyMap(),
    /**
     * Try the duration-aware targets: the instructor's number, the length of the hold and the FTP
     * decide the target. Off by default, so every class keeps the target it has today until a
     * rider turns this on.
     */
    val durationTargets: Boolean = false,
    /**
     * Sound in the last five seconds before the next segment: "none", "beeps", or a voice id
     * from [COUNTDOWN_VOICES]. Off by default.
     */
    val countdownSound: String = "none",
    /** How loud the countdown voice plays over music: "quiet", "normal" or "loud". */
    val countdownVolume: String = "normal",
    /** Class packs downloaded on this tablet, by pack id, so Settings knows what to update. */
    val packs: Map<String, PackInstall> = emptyMap(),
) {
    /** Playback gain applied to the countdown voice clips. */
    val countdownGain: Float get() = when (countdownVolume) {
        "quiet" -> 0.45f
        "loud" -> 1f
        else -> 0.7f
    }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("ftp", ftp)
        .put("maxHeartRate", maxHeartRate)
        .put("weightLb", weightLb)
        .put("metric", metric)
        .put("autoFollow", autoFollow)
        .put("erg", erg)
        .put("weeklyGoal", weeklyGoal)
        .put("heartRateAddress", heartRateAddress ?: JSONObject.NULL)
        .put("heartRateName", heartRateName ?: JSONObject.NULL)
        .put("bookmarks", JSONArray(bookmarks.sorted()))
        .put("stack", JSONArray(stack))
        .put("programId", programId ?: JSONObject.NULL)
        .put("programStartedAt", programStartedAt)
        .put("hiddenOnRide", JSONArray(hiddenOnRide.sorted()))
        .put("hideSystemBars", hideSystemBars)
        .put("durationTargets", durationTargets)
        .put("countdownSound", countdownSound)
        .put("countdownVolume", countdownVolume)
        .put(
            "effortMap",
            JSONObject().apply {
                effortMap.forEach { (effort, point) -> put(effort.toString(), point.toJson()) }
            },
        )
        .put(
            "packs",
            JSONObject().apply {
                packs.forEach { (id, install) -> put(id, install.toJson()) }
            },
        )

    companion object {
        /** The countdown voices shipped with the app; each has five clips in res/raw. */
        val COUNTDOWN_VOICES = listOf("ava", "jenny", "emma", "hollie", "andrew", "brian", "oliver")
        val COUNTDOWN_SOUNDS = listOf("none", "beeps") + COUNTDOWN_VOICES
        val COUNTDOWN_VOLUMES = listOf("quiet", "normal", "loud")

        fun fromJson(json: JSONObject): Settings {
            val defaults = Settings()
            // Older builds kept a beeps switch and a voice choice separately: map them across.
            val legacySound = json.optString("countdownVoice", "none")
                .takeIf { it in COUNTDOWN_VOICES }
                ?: if (json.optBoolean("countdownBeeps", false)) "beeps" else "none"
            return Settings(
                name = json.optString("name", defaults.name),
                ftp = json.optInt("ftp", defaults.ftp),
                maxHeartRate = json.optInt("maxHeartRate", defaults.maxHeartRate),
                weightLb = json.optInt("weightLb", defaults.weightLb),
                metric = json.optBoolean("metric", defaults.metric),
                autoFollow = json.optBoolean("autoFollow", defaults.autoFollow),
                erg = json.optBoolean("erg", defaults.erg),
                weeklyGoal = json.optInt("weeklyGoal", defaults.weeklyGoal),
                heartRateAddress = json.optNullableString("heartRateAddress"),
                heartRateName = json.optNullableString("heartRateName"),
                bookmarks = json.optJSONArray("bookmarks").strings().toSet(),
                stack = json.optJSONArray("stack").strings(),
                programId = json.optNullableString("programId"),
                programStartedAt = json.optLong("programStartedAt"),
                hiddenOnRide = json.optJSONArray("hiddenOnRide").strings().toSet(),
                hideSystemBars = json.optBoolean("hideSystemBars", defaults.hideSystemBars),
                durationTargets = json.optBoolean("durationTargets", defaults.durationTargets),
                countdownSound = json.optString("countdownSound", legacySound)
                    .takeIf { it in COUNTDOWN_SOUNDS } ?: "none",
                countdownVolume = json.optString("countdownVolume", defaults.countdownVolume)
                    .takeIf { it in COUNTDOWN_VOLUMES } ?: defaults.countdownVolume,
                effortMap = json.optJSONObject("effortMap")?.let { map ->
                    map.keys().asSequence()
                        .mapNotNull { key -> key.toIntOrNull()?.let { it to EffortPoint.fromJson(map.getJSONObject(key)) } }
                        .toMap()
                } ?: emptyMap(),
                packs = json.optJSONObject("packs")?.let { map ->
                    map.keys().asSequence()
                        .mapNotNull { key -> keyToInstall(key, map) }
                        .associateBy { it.id }
                } ?: emptyMap(),
            )
        }

        private fun keyToInstall(key: String, map: JSONObject): PackInstall? = try {
            PackInstall.fromJson(key, map.getJSONObject(key))
        } catch (e: Exception) {
            null
        }

        private fun JSONObject.optNullableString(key: String): String? =
            if (isNull(key)) null else optString(key).ifBlank { null }

        private fun JSONArray?.strings(): List<String> =
            if (this == null) emptyList() else (0 until length()).map { getString(it) }
    }
}

/** Rider settings and library state, kept in one JSON preference. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("pelojack", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(read())
    val state: StateFlow<Settings> = mutableState
    val current: Settings get() = mutableState.value

    fun update(change: (Settings) -> Settings) {
        val next = change(mutableState.value)
        prefs.edit().putString(KEY, next.toJson().toString()).apply()
        mutableState.value = next
    }

    fun toggleRidePiece(piece: String) {
        update { it.copy(hiddenOnRide = if (piece in it.hiddenOnRide) it.hiddenOnRide - piece else it.hiddenOnRide + piece) }
    }

    private fun read(): Settings = try {
        prefs.getString(KEY, null)?.let { Settings.fromJson(JSONObject(it)) } ?: Settings()
    } catch (e: Exception) {
        Settings()
    }

    private companion object {
        const val KEY = "settings"
    }
}
