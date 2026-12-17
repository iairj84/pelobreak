package com.jackwallner.pelojack.ride

import android.os.SystemClock
import com.jackwallner.pelojack.bike.Bike
import com.jackwallner.pelojack.bike.MAX_RESISTANCE
import com.jackwallner.pelojack.bike.MIN_RESISTANCE
import com.jackwallner.pelojack.bike.PowerCurve
import com.jackwallner.pelojack.bike.Telemetry
import com.jackwallner.pelojack.hr.HeartRate
import com.jackwallner.pelojack.hr.RideCommand
import com.jackwallner.pelojack.profile.EffortPoint
import com.jackwallner.pelojack.profile.Settings
import com.jackwallner.pelojack.profile.SettingsStore
import com.jackwallner.pelojack.profile.Stats
import com.jackwallner.pelojack.workout.EffortConfig
import com.jackwallner.pelojack.workout.EffortTargets
import com.jackwallner.pelojack.workout.EffortZones
import com.jackwallner.pelojack.workout.Segment
import com.jackwallner.pelojack.workout.Video
import com.jackwallner.pelojack.workout.Workout
import com.jackwallner.pelojack.workout.WorkoutLibrary
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TICK_MS = 200L
private const val ERG_INTERVAL_SECONDS = 1.0
private const val ERG_AVERAGE_SECONDS = 3
private const val RECENT_SECONDS = 300
private const val RELAY_INTERVAL_SECONDS = 2.0
private const val METERS_PER_MILE = 1609.344
private const val NUDGE_MEMORY_MS = 1_500L
// How long a YouTube class waits for its video to start before the ride runs anyway.
private const val VIDEO_WAIT_SECONDS = 12.0

data class RideState(
    val workout: Workout?,
    val position: Workout.Position?,
    val telemetry: Telemetry,
    val heartRate: Int?,
    val totals: Totals,
    val paused: Boolean,
    val autoFollow: Boolean,
    val erg: Boolean,
    val ftp: Int,
    val maxHeartRate: Int,
    /** Watts the current segment asks for, when it has a power target. */
    val targetWatts: Int?,
    /** Kilojoules ahead of (positive) or behind the best previous ride of this workout. */
    val versusBest: Double?,
    val upNext: Workout?,
    /** Output over the last few minutes, one value per second. */
    val recentPower: List<Int> = emptyList(),
    /** The rider's saved numbers for each effort level, 1 to 10. */
    val effortMap: Map<Int, EffortPoint> = emptyMap(),
    /** True while a YouTube class waits for its video to start playing. */
    val videoStarting: Boolean = false,
) {
    val title: String get() = workout?.name ?: "Just Ride"

    /** True until the rider presses Start. */
    val notStarted: Boolean get() = paused && totals.seconds == 0

    val secondsLeft: Int? get() = workout?.let { (it.totalSeconds - totals.seconds).coerceAtLeast(0) }
}

data class RideResult(
    val summary: RideSummary,
    val samples: List<Sample>,
    val workout: Workout?,
    val record: Boolean,
    val previousBest: RideSummary?,
    val upNext: Workout?,
)

sealed interface RidePhase {
    data object Idle : RidePhase
    data class Riding(val state: RideState) : RidePhase
    data class Finished(val result: RideResult) : RidePhase
}

/**
 * Owns the ride in progress: timing, recording, auto-follow resistance, ERG, racing a previous
 * best, and the stack. Lives in the application so a ride survives the activity being recreated.
 * Must be driven from the main thread.
 */
class RideController(
    private val bike: Bike,
    private val heart: HeartRate,
    private val store: RideStore,
    private val library: WorkoutLibrary,
    private val settings: SettingsStore,
    /** The effort numbers, or null when the shipped file could not be read. */
    private val effortConfig: EffortConfig? = null,
    private val scope: CoroutineScope,
    private val beeps: RideBeeps? = null,
) {
    private val mutablePhase = MutableStateFlow<RidePhase>(RidePhase.Idle)
    val phase: StateFlow<RidePhase> = mutablePhase

    private var job: Job? = null
    private var recorder = RideRecorder()
    private var workout: Workout? = null
    private var programId: String? = null
    private var fromStack = false
    private var segmentIndex = -1
    private var paused = true
    private var startedAt = 0L
    private var autoFollow = true
    private var erg = true
    private var sinceErg = 0.0
    private var sinceRelay = 0.0
    private var ergController = ErgController()
    private var bestSamples: List<Double> = emptyList()
    private var nudged: Int? = null
    private var nudgedAt = 0L
    private var cueSegment = -1
    private var cueSecond = -1
    private var videoStarted = false
    private var videoWait = 0.0

    /** Opens the ride screen, waiting on the rider to press Start. */
    fun open(workout: Workout?, programId: String? = null, fromStack: Boolean = false) {
        if (job != null) return
        this.workout = workout
        this.programId = programId
        this.fromStack = fromStack
        recorder = RideRecorder()
        segmentIndex = -1
        cueSegment = -1
        cueSecond = -1
        videoStarted = false
        videoWait = 0.0
        paused = true
        startedAt = System.currentTimeMillis()
        autoFollow = settings.current.autoFollow
        erg = settings.current.erg
        sinceErg = 0.0
        ergController = ErgController()
        bestSamples = cumulativeKilojoules(Stats(store.rides.value).bestOf(workout?.id))
        workout?.segments?.firstOrNull()?.resistanceTarget?.takeIf { autoFollow }?.let(bike::setResistance)
        publish()
        job = scope.launch {
            var last = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(TICK_MS)
                val now = SystemClock.elapsedRealtime()
                val seconds = (now - last) / 1000.0
                last = now
                if (!paused && !advance(seconds)) {
                    finish()
                    return@launch
                }
                publish()
            }
        }
    }

    /** Called when the class video starts playing, so the ride clock waits for it. */
    fun onVideoPlaying() {
        if (videoStarted) return
        videoStarted = true
        publish()
    }

    /** Called when the class video fails to load, so the ride does not wait for it. */
    fun onVideoUnavailable() = onVideoPlaying()

    /** Rides the stack from the top. */
    fun playStack() {
        val first = settings.current.stack.firstNotNullOfOrNull(library::find) ?: return
        open(first, fromStack = true)
    }

    fun togglePause() {
        if (job == null) return
        val starting = recorder.elapsed == 0.0
        if (starting) startedAt = System.currentTimeMillis()
        paused = !paused
        heart.send(
            when {
                starting -> RideCommand.Start
                paused -> RideCommand.Pause
                else -> RideCommand.Resume
            },
        )
        publish()
    }

    /** Replays the ride's state to an Apple Watch that connects mid-ride. */
    fun syncWatch() {
        if (job == null || recorder.elapsed == 0.0) return
        heart.send(RideCommand.Start)
        heart.send(if (paused) RideCommand.Pause else RideCommand.Resume)
    }

    fun setAutoFollow(on: Boolean) {
        autoFollow = on
        if (on) currentSegment()?.resistanceTarget?.let(bike::setResistance)
        publish()
    }

    fun setErg(on: Boolean) {
        erg = on
        if (!on && autoFollow) currentSegment()?.resistanceTarget?.let(bike::setResistance)
        publish()
    }

    fun nudgeResistance(delta: Int) {
        // Quick taps build on the last request, since the reading lags the motor by a moment.
        val now = SystemClock.elapsedRealtime()
        val base = nudged?.takeIf { now - nudgedAt < NUDGE_MEMORY_MS } ?: bike.telemetry.value.resistance
        val target = (base + delta).coerceIn(MIN_RESISTANCE, MAX_RESISTANCE)
        nudged = target
        nudgedAt = now
        bike.setResistance(target)
    }

    /**
     * Saves what the rider is doing now as their number for [effort].
     *
     * The effort class calls this at each step, so a later class that asks for "effort 8" can
     * show this rider's resistance, cadence and watts instead of a guess.
     */
    fun saveEffort(effort: Int) {
        val telemetry = bike.telemetry.value
        if (telemetry.cadenceRpm <= 0) return
        val watts = telemetry.powerWatts.takeIf { it > 0 }
            ?: PowerCurve.watts(telemetry.cadenceRpm, telemetry.resistance)
        val point = EffortPoint(telemetry.resistance, telemetry.cadenceRpm, watts)
        settings.update { it.copy(effortMap = it.effortMap + (effort.coerceIn(1, 10) to point)) }
        publish()
    }

    /** Ends the ride and shows its summary, or returns home if it never started. */
    fun finish() {
        job?.cancel()
        job = null
        if (recorder.elapsed < 1) {
            mutablePhase.value = RidePhase.Idle
            return
        }
        val totals = recorder.totals()
        heart.send(RideCommand.End(totals.seconds, totals.kilojoules, (totals.miles * METERS_PER_MILE).toInt()))
        val plan = workout
        val summary = RideSummary(
            startedAt = startedAt,
            title = plan?.name ?: "Just Ride",
            totals = recorder.totals(),
            workoutId = plan?.id,
            category = plan?.category?.key,
            plannedSeconds = plan?.totalSeconds,
            programId = programId,
            ftpEstimate = ftpEstimate(plan),
        )
        val history = Stats(store.rides.value + summary)
        mutablePhase.value = RidePhase.Finished(
            RideResult(
                summary = summary,
                samples = recorder.samples.toList(),
                workout = plan,
                record = history.isRecord(summary),
                previousBest = if (plan != null && recorder.elapsed >= plan.totalSeconds - 5) history.bestOf(plan.id, before = startedAt) else null,
                upNext = nextInStack(),
            ),
        )
    }

    fun save() {
        val finished = mutablePhase.value as? RidePhase.Finished ?: return
        store.save(finished.result.summary, finished.result.samples)
        afterSummary()
    }

    fun discard() {
        if (mutablePhase.value is RidePhase.Finished) afterSummary()
    }

    /** Leaves the summary: home, or the next workout when riding the stack. */
    private fun afterSummary() {
        mutablePhase.value = RidePhase.Idle
        if (!fromStack) return
        settings.update { it.copy(stack = it.stack.drop(1)) }
        settings.current.stack.firstNotNullOfOrNull(library::find)?.let { open(it, fromStack = true) }
    }

    /** Records [seconds] of riding. Returns false once the workout is complete. */
    private fun advance(seconds: Double): Boolean {
        // A YouTube video starts after its page has loaded. Hold the clock until it plays, but
        // start anyway when the video fails or takes too long.
        if (workout?.video is Video.YouTube && !videoStarted) {
            videoWait += seconds
            if (videoWait < VIDEO_WAIT_SECONDS) return true
            videoStarted = true
        }
        val telemetry = bike.telemetry.value
        recorder.add(telemetry, heart.bpm.value, seconds)
        sinceRelay += seconds
        if (sinceRelay >= RELAY_INTERVAL_SECONDS) {
            sinceRelay = 0.0
            heart.send(
                RideCommand.Metrics(telemetry.powerWatts, telemetry.cadenceRpm, recorder.joules / 1000, (recorder.totals().miles * METERS_PER_MILE).toInt()),
            )
        }
        val plan = workout ?: return true
        val position = plan.positionAt(recorder.elapsed) ?: return false
        val segment = position.segment
        if (position.index != segmentIndex) {
            segmentIndex = position.index
            if (autoFollow && !(erg && segment.powerShare != null)) segment.resistanceTarget?.let(bike::setResistance)
        }
        countdownCue(plan, position)
        sinceErg += seconds
        if (erg && sinceErg >= ERG_INTERVAL_SECONDS) {
            sinceErg = 0.0
            targetWatts(segment)?.let { target ->
                val second = recorder.elapsed.toInt()
                val power = recorder.averagePower(second - ERG_AVERAGE_SECONDS, second)
                ergController.next(second, telemetry.resistance, power, telemetry.cadenceRpm, target)?.let(bike::setResistance)
            }
        }
        return true
    }

    /**
     * Sounds in the last five seconds before the next segment, when the rider turned that on.
     * A chosen voice speaks five, four, three, two, one (never over a YouTube class, where the
     * instructor is talking); otherwise the beeps play: short at 5, 4, 3 and 2 seconds left,
     * and one long beep at 1 second. Nothing plays on the last segment.
     */
    private fun countdownCue(plan: Workout, position: Workout.Position) {
        val sound = beeps ?: return
        if (position.index >= plan.segments.size - 1) return
        val current = settings.current
        val choice = current.countdownSound
        val voice = choice.takeIf { it in Settings.COUNTDOWN_VOICES && plan.video !is Video.YouTube }
        if (voice == null && choice != "beeps") return
        val left = position.secondsLeft
        if (left <= 0.0 || left > 5.0) return
        val second = ceil(left).toInt()
        if (position.index == cueSegment && second == cueSecond) return
        cueSegment = position.index
        cueSecond = second
        if (voice != null && sound.playWord(voice, second, current.countdownGain)) return
        sound.play(long = second == 1)
    }

    private fun publish() {
        val position = workout?.positionAt(recorder.elapsed)
        val totals = recorder.totals()
        mutablePhase.value = RidePhase.Riding(
            RideState(
                workout = workout,
                position = position,
                telemetry = bike.telemetry.value,
                heartRate = heart.bpm.value,
                totals = totals,
                paused = paused,
                autoFollow = autoFollow,
                erg = erg,
                ftp = settings.current.ftp,
                maxHeartRate = settings.current.maxHeartRate,
                targetWatts = position?.segment?.let(::targetWatts),
                versusBest = bestSamples.getOrNull(totals.seconds - 1)?.let { recorder.joules / 1000 - it },
                upNext = if (fromStack) nextInStack() else null,
                recentPower = recorder.samples.takeLast(RECENT_SECONDS).map { it.power },
                effortMap = settings.current.effortMap,
                videoStarting = workout?.video is Video.YouTube && !paused && !videoStarted,
            ),
        )
    }

    private fun currentSegment() = workout?.positionAt(recorder.elapsed)?.segment

    private fun targetWatts(segment: Segment): Int? {
        val current = settings.current
        segment.powerShare?.let { return (it * current.ftp).roundToInt() }
        val level = segment.effortLevel ?: return null
        val config = effortConfig
        // The duration-aware targets are behind a switch that ships off. While it is off, a class
        // keeps the target it has today.
        if (current.durationTargets && config != null) {
            return EffortTargets.target(
                config = config,
                profile = EffortTargets.profile(config, EffortTargets.instructorIdFor(workout?.pack)),
                effortRef = level,
                seconds = segment.seconds,
                ftpWatts = current.ftp.toDouble(),
            ).watts
        }
        val effort = level.toInt()
        return current.effortMap[effort]?.watts
            ?: EffortZones.watts(effort, current.ftp).let { (it.first + it.last) / 2 }
    }

    private fun nextInStack(): Workout? =
        if (fromStack) settings.current.stack.drop(1).firstNotNullOfOrNull(library::find) else null

    /** 95% of the average power over the test segments, when the whole test was ridden. */
    private fun ftpEstimate(plan: Workout?): Int? {
        plan ?: return null
        var start = 0
        var watts = 0L
        var seconds = 0
        for (segment in plan.segments) {
            val end = start + segment.seconds
            if (segment.test) {
                if (recorder.elapsed < end) return null
                watts += recorder.averagePower(start, end).toLong() * segment.seconds
                seconds += segment.seconds
            }
            start = end
        }
        return if (seconds == 0) null else (watts.toDouble() / seconds * 0.95).roundToInt()
    }

    private fun cumulativeKilojoules(best: RideSummary?): List<Double> {
        best ?: return emptyList()
        var total = 0.0
        return store.samples(best.startedAt).map { total += it.power / 1000.0; total }
    }
}
