package com.jackwallner.pelojack

import android.app.Application
import com.jackwallner.pelojack.bike.Bike
import com.jackwallner.pelojack.bike.AffernetBike
import com.jackwallner.pelojack.bike.SimulatedBike
import com.jackwallner.pelojack.bike.hasBikeService
import com.jackwallner.pelojack.devlink.DevLink
import com.jackwallner.pelojack.hr.BleHeartRate
import com.jackwallner.pelojack.hr.GymKit
import com.jackwallner.pelojack.hr.HeartRate
import com.jackwallner.pelojack.hr.HeartRateHub
import com.jackwallner.pelojack.hr.SimulatedHeartRate
import com.jackwallner.pelojack.hr.WatchLink
import com.jackwallner.pelojack.media.NowPlaying
import com.jackwallner.pelojack.profile.SettingsStore
import com.jackwallner.pelojack.ride.RideBeeps
import com.jackwallner.pelojack.ride.RideController
import com.jackwallner.pelojack.ride.RidePhase
import com.jackwallner.pelojack.ride.RideStore
import com.jackwallner.pelojack.workout.ClassPacks
import com.jackwallner.pelojack.workout.EffortConfig
import com.jackwallner.pelojack.workout.WorkoutLibrary
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Builds every long-lived object once.
 *
 * PeloBreak's fork of Pelojack is Jack's app minus the parts that belong to his household's
 * tablet: the game overlay that draws on top of RuneScape, and the Nanit camera. The bike, the
 * classes, the ride, the music bar, the Apple Watch link and the devlink update path are his.
 */
class PelojackApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var settings: SettingsStore
        private set
    lateinit var bike: Bike
        private set
    lateinit var heartRate: HeartRateHub
        private set
    lateinit var watch: WatchLink
        private set
    lateinit var gymKit: GymKit
        private set

    /** The real Bluetooth monitor; null when running on the simulated bike. */
    var bluetoothHeartRate: BleHeartRate? = null
        private set
    lateinit var nowPlaying: NowPlaying
        private set
    lateinit var rides: RideStore
        private set
    lateinit var library: WorkoutLibrary
        private set
    lateinit var packs: ClassPacks
        private set
    lateinit var ride: RideController
        private set
    lateinit var devLink: DevLink
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        val strap: HeartRate
        if (hasBikeService()) {
            bike = AffernetBike(this, scope)
            strap = BleHeartRate(this, settings, scope).also { bluetoothHeartRate = it }
        } else {
            bike = SimulatedBike(scope)
            // Debug builds can test real Bluetooth monitors off the bike: create files/force-bluetooth.
            strap = if (BuildConfig.DEBUG && File(filesDir, "force-bluetooth").exists()) {
                BleHeartRate(this, settings, scope).also { bluetoothHeartRate = it }
            } else {
                SimulatedHeartRate(bike, scope)
            }
        }
        watch = WatchLink(this, scope)
        gymKit = GymKit(this, scope)
        heartRate = HeartRateHub(watch, gymKit, strap, scope)
        nowPlaying = NowPlaying(this)
        rides = RideStore(File(filesDir, "rides"))
        library = WorkoutLibrary(this).apply { reload() }
        packs = ClassPacks(this, library, settings)
        ride = RideController(bike, heartRate, rides, library, settings, effortConfig(), scope, RideBeeps(this))
        watch.onWatchJoined = ride::syncWatch
        watch.onBluetoothOn = { bluetoothHeartRate?.resume() }
        gymKit.follow(ride.phase)
        bike.start()
        watch.start()
        gymKit.start()
        // No keepHome: PeloBreak Home is the bike's launcher, and this app must not claim it.
        devLink = DevLink(this, ::importRides, canReboot = { ride.phase.value == RidePhase.Idle }).apply { start() }
    }

    /**
     * The effort numbers, read once from the shipped file. Null when it cannot be read, so the
     * duration-aware targets stay off instead of falling back to guessed numbers.
     */
    private fun effortConfig(): EffortConfig? = runCatching {
        assets.open("effort_config.json").bufferedReader().use { EffortConfig.parse(it.readText()) }
    }.onFailure {
        android.util.Log.w("Pelojack", "effort_config.json could not be read: ${it.message}")
    }.getOrNull()

    /** Called whenever the app returns to the front. */
    fun resume() {
        library.reload()
        importRides()
        nowPlaying.refresh()
        bluetoothHeartRate?.resume()
        watch.start()
    }

    /** Rides dropped in the tablet's `import` folder (the Peloton history) join the history. */
    fun importRides() {
        val folder = getExternalFilesDir("import") ?: return
        if (!File(folder, "rides.json").exists()) return
        scope.launch {
            val added = withContext(Dispatchers.IO) { runCatching { rides.importFrom(folder) } }
            android.util.Log.i("Pelojack", "Imported rides: ${added.getOrElse { "failed, ${it.message}" }}")
        }
    }
}
