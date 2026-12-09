package app.pelobreak.data

enum class Screen(val index: Int, val label: String) {
    WELCOME(0, "Start"),
    CONNECT(1, "Connect"),
    APPS(2, "Apps"),
    INSTALL(3, "Install"),
    DONE(4, "Ride")
}

enum class BikeChoice(
    val label: String,
    val shortLabel: String,
    val summary: String,
    val cable: String,
    val android: String,
    val wireless: Boolean
) {
    ORIGINAL(
        label = "Bike (original)",
        shortLabel = "Original",
        summary = "Micro-USB, older Android. A computer sets up Wi-Fi the first time.",
        cable = "micro-USB",
        android = "Android 7–9",
        wireless = false
    ),
    BIKE_PLUS(
        label = "Bike+",
        shortLabel = "Bike+",
        summary = "USB-C, Android 10. A computer sets up Wi-Fi the first time.",
        cable = "USB-C",
        android = "Android 10",
        wireless = false
    ),
    NEWER(
        label = "Newer Bike (2023+)",
        shortLabel = "Newer",
        summary = "USB-C, Android 11. Pair with a code — no computer.",
        cable = "USB-C",
        android = "Android 11",
        wireless = true
    ),
    UNSURE(
        label = "I'm not sure",
        shortLabel = "Not sure",
        summary = "Try Wi-Fi pairing first. If there is no code option, use the cable once.",
        cable = "either",
        android = "Android 7–11",
        wireless = true
    )
}

enum class EndpointKind { PAIRING, CONNECT }

data class Endpoint(
    val name: String,
    val host: String,
    val port: Int,
    val kind: EndpointKind,
    val model: String? = null,
    // null = answered nothing yet (usually "not approved on the device")
    val peloton: Boolean? = null,
    /** The plain network-debugging port, which asks for an Allow tap and never a code. */
    val classic: Boolean = false
)

data class DeviceProbe(
    val model: String,
    val manufacturer: String,
    val fingerprint: String
) {
    val looksPeloton: Boolean
        get() = listOf(model, manufacturer, fingerprint).any { value ->
            value.contains("peloton", ignoreCase = true) || value.contains("pltn", ignoreCase = true)
        }
}

data class BikeInfo(
    val model: String,
    val androidVersion: String,
    val sdk: Int,
    val build: String,
    val homeApp: String,
    val storageUsedGb: Double?,
    val storageTotalGb: Double?,
    val installed: Set<String>,
    val serial: String,
    // What the bike itself reports as switched off. `installed` still lists these —
    // Android calls a disabled app installed — which is why "installed" alone can
    // never answer whether Peloton's app or its updaters are still on.
    val disabled: Set<String> = emptySet()
) {
    fun has(packageId: String) = installed.contains(packageId)

    /** On now: installed and not switched off. */
    fun isOn(packageId: String) =
        installed.contains(packageId) && !disabled.contains(packageId)

    val homePackage: String
        get() = homeApp.substringBefore('/')

    /** True when Peloton's own app is what the bike boots into. */
    val homeIsPeloton: Boolean
        get() = PELOTON_CORE.any { it.packageId.equals(homePackage, ignoreCase = true) }

    /**
     * Any launcher that is not Peloton's app will do — PeloBreak Home, OpenRide, Nova,
     * the stock launcher. Only a bike whose Home *is* Peloton's app has nowhere to boot
     * once that app is disabled.
     */
    val hasOtherHome: Boolean
        get() = homePackage.isNotBlank() &&
            homePackage != "Unknown" &&
            // The system chooser is not a launcher: with nothing set, disabling the only
            // installed home app leaves the bike showing a picker with no options.
            homePackage != "android" &&
            !homePackage.contains("resolver", ignoreCase = true) &&
            !homeIsPeloton

    /** Still running, which is what there is left to pause. */
    val updatersPresent: List<UpdaterPackage>
        get() = UPDATERS.filter { isOn(it.packageId) }

    /** Installed but already off, so the result page can say so before anything runs. */
    val updatersOff: List<UpdaterPackage>
        get() = UPDATERS.filter { installed.contains(it.packageId) && disabled.contains(it.packageId) }

    val corePresent: List<UpdaterPackage>
        get() = PELOTON_CORE.filter { isOn(it.packageId) }

    val coreOff: List<UpdaterPackage>
        get() = PELOTON_CORE.filter {
            installed.contains(it.packageId) && disabled.contains(it.packageId)
        }
}

data class ResolvedApp(
    val app: CatalogApp,
    val version: String,
    val downloadUrl: String,
    val sizeBytes: Long?
)

/**
 * Whether the bike agreed to keep its plain debugging port after a reboot, with the
 * bike's own words when it did not.
 */
data class PlainPortResult(
    val accepted: Boolean,
    val detail: String = ""
)

data class SavedBike(
    val host: String,
    val port: Int,
    val model: String,
    val build: String,
    val lastConnected: Long
)

enum class EventLevel { INFO, OK, ERROR }

data class InstallEvent(
    val message: String,
    val level: EventLevel = EventLevel.INFO,
    val appId: String? = null
)

data class InstallUi(
    val running: Boolean = false,
    val progress: Float = 0f,
    val stage: String = "",
    val events: List<InstallEvent> = emptyList(),
    val done: Boolean = false,
    val error: String? = null,
    // Set when the bike holds an app signed by another key: removing that copy is the
    // only way past it, so it is offered rather than buried in the log.
    val replaceWith: ReplaceOffer? = null,
    // Names that did not go on, so the screen can say which ones instead of a count.
    val skipped: List<String> = emptyList(),
    // A one-off .apk from the phone: there is no catalogue batch to retry, so the screen
    // offers the way back to the apps instead of "Try again".
    val ownApk: Boolean = false
)

data class ReplaceOffer(
    val appId: String,
    val name: String,
    val packageId: String
)

/**
 * The bike's “Verify apps over USB” setting after PeloBreak asked for it to be off.
 * `off` is the read-back, not the write: the setting can be locked by the firmware.
 */
data class VerifierResult(
    val off: Boolean,
    val before: String = "",
    val changed: Boolean = false,
    val detail: String = ""
)

data class UpdateUi(
    val checking: Boolean = false,
    val versionName: String? = null,
    val downloadUrl: String? = null,
    val sizeBytes: Long = 0,
    val downloading: Boolean = false,
    val progress: Float = 0f,
    val readyPath: String? = null,
    val message: String? = null,
    val error: String? = null
) {
    val available: Boolean get() = versionName != null
    val ready: Boolean get() = readyPath != null
}

enum class UsbStage { IDLE, CONNECTING, WAITING_FOR_APPROVAL, ENABLING_TCP, DONE, FAILED }

data class UsbUi(
    val open: Boolean = false,
    val stage: UsbStage = UsbStage.IDLE,
    val running: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val showPcSteps: Boolean = false
) {
    val finished: Boolean get() = stage == UsbStage.DONE
}

data class UiState(
    val screen: Screen = Screen.WELCOME,
    val bike: BikeChoice = BikeChoice.NEWER,
    val host: String = "",
    val port: String = "5555",
    val pairingPort: String = "",
    val code: String = "",
    val needsCode: Boolean = false,
    val scanning: Boolean = false,
    val endpoints: List<Endpoint> = emptyList(),
    val busy: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val bikeInfo: BikeInfo? = null,
    val savedBike: SavedBike? = null,
    val catalog: List<ResolvedApp> = emptyList(),
    val catalogLoading: Boolean = false,
    val catalogError: String? = null,
    // What the bike says each app's version is, read once when connecting. A package the
    // bike would not describe has no entry here, and nothing is assumed from that.
    val bikeVersions: Map<String, String> = emptyMap(),
    // The versions of the two apps this phone carries inside it (Home and Ride), read from
    // the files themselves. The bike's version is compared with these, so the Apps screen
    // can say an update is ready instead of leaving the rider to guess.
    val bundledVersions: Map<String, String> = emptyMap(),
    // Nothing is ticked until the bike has been read: what is already on it decides
    // that, so a stored default would tick apps the bike already runs.
    val selected: Set<String> = emptySet(),
    val install: InstallUi = InstallUi(),
    val protectChoice: Set<String> = emptySet(),
    val coreChoice: Set<String> = emptySet(),
    val coreDone: Boolean = false,
    val protectionDone: Boolean = false,
    val protectionMessage: String? = null,
    val restoring: Boolean = false,
    val restored: Boolean = false,
    val restoreMessage: String? = null,
    // Switching off Peloton's plugin cleanup, which is the only thing that makes the stock
    // streaming apps open on a bike that is not signed in.
    val streamingBusy: Boolean = false,
    val streamingMessage: String? = null,
    // Apps the rider ticked on the result page to take off the bike with Undo. Undo removes
    // nothing by itself: it hands the bike back, and this is the exception the rider asked for.
    val undoRemove: Set<String> = emptySet(),
    val launchMessage: String? = null,
    val update: UpdateUi = UpdateUi(),
    val usb: UsbUi = UsbUi(),
    val plainPortChecking: Boolean = false,
    val plainPort: PlainPortResult? = null,
    // What this session actually put on the bike, for the result page.
    val installedApps: List<String> = emptyList(),
    // True once this phone has switched a bike into Wi-Fi mode over the cable, which
    // is what makes the "it may have restarted" hint worth showing.
    val tcpipBefore: Boolean = false,
    // What the bike reports as disabled. This is the only record of a setup that
    // survives the phone being wiped, so Undo reads it as well as the journal.
    val bikeDisabled: Set<String> = emptySet(),
    // The launcher PeloBreak handed the bike's Home to, named for the result page.
    val homeSetTo: String? = null,
    // Sending the home screen on request, for a bike that already starts somewhere.
    val homeBusy: Boolean = false,
    val homeSendMessage: String? = null,
    // Sending the class app on request.
    val rideBusy: Boolean = false,
    val rideSendMessage: String? = null,
    // The health check is a detour like the cable step: it opens over whatever screen
    // the rider was on and leaves it untouched when it closes.
    val healthOpen: Boolean = false,
    val health: HealthReport? = null,
    val healthChecking: Boolean = false,
    val healthBusy: String? = null,
    val healthMessage: String? = null
) {
    val connected: Boolean get() = bikeInfo != null
}
