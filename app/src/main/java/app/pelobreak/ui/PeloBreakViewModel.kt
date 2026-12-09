package app.pelobreak.ui

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.pelobreak.BuildConfig
import app.pelobreak.data.APPS
import app.pelobreak.data.AdbRepository
import app.pelobreak.data.ApkIdentity
import app.pelobreak.data.BikeChoice
import app.pelobreak.data.BikeInfo
import app.pelobreak.data.CatalogRepository
import app.pelobreak.data.Endpoint
import app.pelobreak.data.EndpointKind
import app.pelobreak.data.EventLevel
import app.pelobreak.data.HomeApp
import app.pelobreak.data.RideApp
import app.pelobreak.data.InstallEvent
import app.pelobreak.data.InstallUi
import app.pelobreak.data.NetworkScanner
import app.pelobreak.data.PlainPortResult
import app.pelobreak.data.PELOTON_CORE
import app.pelobreak.data.Prefs
import app.pelobreak.data.ReplaceOffer
import app.pelobreak.data.ResolvedApp
import app.pelobreak.data.STREAMING_PLUGIN
import app.pelobreak.data.CORE_IDS
import app.pelobreak.data.HealthItem
import app.pelobreak.data.HealthReport
import app.pelobreak.data.HealthState
import app.pelobreak.data.SavedBike
import app.pelobreak.data.Screen
import app.pelobreak.data.UiState
import app.pelobreak.data.UPDATERS
import app.pelobreak.data.UpdateChecker
import app.pelobreak.data.UsbStage
import app.pelobreak.data.UsbUi
import app.pelobreak.data.appById
import app.pelobreak.data.isNewerVersion
import app.pelobreak.data.alreadyHasVersion
import app.pelobreak.data.usb.UsbAdbBootstrap
import app.pelobreak.data.usb.UsbBootstrapException
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.mdns.KadbMdnsAndroid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val ACTION_INSTALL_ANSWER = "app.pelobreak.INSTALL_ANSWER"

class PeloBreakViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = Prefs(application)
    private val adb = AdbRepository()
    private val catalog = CatalogRepository()
    private val updates = UpdateChecker()
    private val usb = UsbAdbBootstrap(application)
    private var usbReceiver: BroadcastReceiver? = null
    private var installAnswer: BroadcastReceiver? = null

    private var kadb: Kadb? = null
    private var mdns: KadbMdnsAndroid? = null
    private var mdnsJob: Job? = null
    private var scanJob: Job? = null
    private val probeMutex = Mutex()
    private val probed = mutableSetOf<String>()
    private val classicChecked = mutableSetOf<String>()
    private var autoConnecting = false
    // One tap on "Set up my bike" runs the install and then the switches by itself.
    private var autoSetup = false
    // The rider tapped before the app catalogue finished resolving; run it when it lands.
    private var pendingSetup = false

    var ui by mutableStateOf(UiState())
        private set

    init {
        val saved = prefs.savedBike
        ui = ui.copy(
            savedBike = saved,
            host = saved?.host.orEmpty(),
            port = (saved?.port ?: 5555).toString(),
            tcpipBefore = prefs.tcpipAt > 0L
        )
        checkForUpdate()
    }

    fun chooseBike(choice: BikeChoice) {
        ui = ui.copy(bike = choice, error = null, notice = null)
    }

    fun go(screen: Screen) {
        // Discovery belongs to the Connect screen; leaving it stops the listener.
        if (screen != Screen.CONNECT) stopDiscovery()
        ui = ui.copy(screen = screen, error = null)
        // Arriving at Connect is the start signal: no scanning button to find first. A bike
        // set up before is tried straight away, because that is almost always the same one.
        if (screen == Screen.CONNECT && !ui.connected && !ui.scanning) {
            if (ui.savedBike != null) connectSaved() else scan()
        }
    }

    fun back() {
        if (ui.install.running) return
        val previous = when (ui.screen) {
            Screen.WELCOME -> Screen.WELCOME
            Screen.CONNECT -> Screen.WELCOME
            Screen.APPS -> Screen.CONNECT
            Screen.INSTALL -> Screen.APPS
            Screen.DONE -> Screen.APPS
        }
        if (previous != Screen.CONNECT) stopDiscovery()
        ui = ui.copy(screen = previous, error = null, notice = null)
    }

    fun dismissMessage() {
        ui = ui.copy(error = null, notice = null)
    }

    /**
     * One unauthenticated call carries the newest tag and the address of its APK. The
     * tag decides whether to offer an update; the file's own version code decides
     * whether one is installed, so a mistyped tag cannot push an older build over this.
     */
    fun checkForUpdate() {
        if (ui.update.checking || ui.update.available || ui.update.ready) return
        ui = ui.copy(update = ui.update.copy(checking = true, error = null))
        viewModelScope.launch {
            val release = runCatching { updates.latest() }.getOrNull()
            val newer = release != null && isNewerVersion(release.versionName, BuildConfig.VERSION_NAME)
            ui = if (newer && release != null) {
                ui.copy(
                    update = ui.update.copy(
                        checking = false,
                        versionName = release.versionName,
                        downloadUrl = release.downloadUrl,
                        sizeBytes = release.sizeBytes
                    )
                )
            } else {
                ui.copy(update = ui.update.copy(checking = false))
            }
        }
    }

    /** Fetches the newer build into the cache and checks what actually arrived. */
    fun downloadUpdate() {
        val version = ui.update.versionName ?: return
        val url = ui.update.downloadUrl ?: return
        if (ui.update.downloading) return

        ui = ui.copy(
            update = ui.update.copy(downloading = true, progress = 0f, message = null, error = null)
        )
        viewModelScope.launch {
            try {
                val directory = File(getApplication<Application>().cacheDir, "updates").apply { mkdirs() }
                val file = updates.download(url, File(directory, "PeloBreak-$version.apk")) { fraction ->
                    ui = ui.copy(update = ui.update.copy(progress = fraction))
                }

                // Signing is not checked here. Android's installer compares the keys when it
                // takes the file, and its answer is what the card shows.
                val archive = archiveInfo(file)
                if (archive != null && archive.packageName != getApplication<Application>().packageName) {
                    file.delete()
                    throw IOException("That download is not a PeloBreak build, so it was thrown away.")
                }
                if (archive != null && archive.longVersionCode <= BuildConfig.VERSION_CODE) {
                    file.delete()
                    ui = ui.copy(
                        update = ui.update.copy(
                            downloading = false,
                            progress = 0f,
                            versionName = null,
                            downloadUrl = null,
                            message = "This is already the newest build."
                        )
                    )
                } else {
                    ui = ui.copy(
                        update = ui.update.copy(
                            downloading = false,
                            progress = 1f,
                            readyPath = file.absolutePath,
                            versionName = archive?.versionName?.takeIf { it.isNotBlank() } ?: version,
                            message = null
                        )
                    )
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(
                    update = ui.update.copy(
                        downloading = false,
                        progress = 0f,
                        error = "The update did not download. ${error.message.orEmpty()}".trim()
                    )
                )
            }
        }
    }

    /**
     * Hands the downloaded file to Android's installer as a session, so a refusal comes back
     * with Android's own words. No key comparison happens here: the installer does that, and a
     * build it will not take says why.
     */
    fun installUpdate() {
        val path = ui.update.readyPath ?: return
        val file = File(path)
        if (!file.exists()) {
            ui = ui.copy(update = ui.update.copy(error = "The download is gone. Tap Update again."))
            return
        }
        ui = ui.copy(update = ui.update.copy(error = null, message = "Handing the file to Android…"))
        listenForInstallResult()
        viewModelScope.launch {
            runCatching { commitToInstaller(file) }.exceptionOrNull()?.let { error ->
                ui = ui.copy(
                    update = ui.update.copy(
                        message = null,
                        error = "The install did not start. ${error.message.orEmpty()}".trim()
                    )
                )
            }
        }
    }

    private fun commitToInstaller(file: File) {
        val context = getApplication<Application>()
        val installer = context.packageManager.packageInstaller
        val sessionId = installer.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        )
        installer.openSession(sessionId).use { session ->
            session.openWrite("PeloBreak.apk", 0, file.length()).use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
                session.fsync(output)
            }
            val answer = Intent(ACTION_INSTALL_ANSWER).setPackage(context.packageName)
            // Android writes the outcome into this intent before it sends it, so the receiver
            // has to be mutable on Android 12 and later. An immutable one is refused before
            // the install starts: "the commit() status receiver should come from a mutable
            // PendingIntent".
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, 0, answer, flags)
            session.commit(pending.intentSender)
        }
    }

    /** Android answers a session with its confirmation screen, then with the outcome. */
    private fun listenForInstallResult() {
        if (installAnswer != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
                    if (confirm == null) {
                        ui = ui.copy(update = ui.update.copy(error = "Android did not offer its install screen."))
                    } else {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(confirm) }
                        ui = ui.copy(update = ui.update.copy(message = null))
                    }
                    return
                }
                if (status == PackageInstaller.STATUS_SUCCESS) {
                    ui = ui.copy(
                        update = ui.update.copy(
                            readyPath = null,
                            versionName = null,
                            downloadUrl = null,
                            message = "Installed. PeloBreak opens again as the new build."
                        )
                    )
                    return
                }
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                ui = ui.copy(
                    update = ui.update.copy(
                        message = null,
                        error = "Android refused the update: " +
                            (detail?.takeIf { it.isNotBlank() } ?: "status $status")
                    )
                )
            }
        }
        installAnswer = receiver
        ContextCompat.registerReceiver(
            getApplication(),
            receiver,
            IntentFilter(ACTION_INSTALL_ANSWER),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun dismissUpdateMessage() {
        ui = ui.copy(update = ui.update.copy(message = null, error = null))
    }

    /**
     * The file itself is the authority on which build it holds. Only the package name and the
     * version number are read: signing is left to Android's installer, which is the only party
     * that can refuse a build for its key anyway.
     */
    private fun archiveInfo(file: File): PackageInfo? = runCatching {
        getApplication<Application>().packageManager.getPackageArchiveInfo(file.absolutePath, 0)
    }.getOrNull()

    // --- The one-time cable step ------------------------------------------------

    fun openUsbBootstrap() {
        ui = ui.copy(usb = ui.usb.copy(open = true, error = null))
    }

    fun closeUsbBootstrap() {
        stopUsbReceiver()
        ui = ui.copy(usb = UsbUi())
    }

    fun toggleUsbPcSteps() {
        ui = ui.copy(usb = ui.usb.copy(showPcSteps = !ui.usb.showPcSteps))
    }

    /**
     * Older bikes have no pairing-code screen, so Wi-Fi debugging can only be switched
     * on from a host. This phone is that host when the cable is plugged in.
     */
    fun startUsbBootstrap() {
        if (ui.usb.running) return

        if (!usb.hasHostSupport()) {
            ui = ui.copy(
                usb = ui.usb.copy(
                    open = true,
                    stage = UsbStage.FAILED,
                    error = "This phone cannot act as a USB host, so this one step has to be done from a computer instead. The commands are under “No cable?” below."
                )
            )
            return
        }

        val manager = getApplication<Application>()
            .getSystemService(Context.USB_SERVICE) as? UsbManager
        if (manager == null) {
            ui = ui.copy(
                usb = ui.usb.copy(
                    open = true,
                    stage = UsbStage.FAILED,
                    error = "Android did not offer USB access on this phone."
                )
            )
            return
        }

        val device = usb.findDevice(manager)
        if (device == null) {
            // “Cannot see the bike” covered two unrelated faults, so the rider could not
            // tell a dead cable from a switch that is off. What the phone sees on the bus
            // says which one it is.
            val attached = usb.describeAttached(manager)
            val message = if (attached.isBlank()) {
                "The phone sees nothing at all at the other end of the cable. That is the cable rather than the bike: a charge-only USB-C to micro-B cable carries power and no data, and looks identical to one that works. Try a cable you know transfers files."
            } else {
                "The phone sees $attached on the cable, but nothing there offers Android debugging. Switch USB debugging on in the bike's Developer options, wake its screen, then plug the cable back in."
            }
            log("Cable: $message", null, EventLevel.ERROR)
            ui = ui.copy(
                usb = ui.usb.copy(open = true, stage = UsbStage.FAILED, error = message)
            )
            return
        }

        if (manager.hasPermission(device)) {
            runUsbBootstrap(manager, device)
        } else {
            requestUsbPermission(manager, device)
        }
    }

    private fun requestUsbPermission(manager: UsbManager, device: UsbDevice) {
        val app = getApplication<Application>()
        stopUsbReceiver()
        ui = ui.copy(
            usb = ui.usb.copy(
                open = true,
                stage = UsbStage.CONNECTING,
                error = null,
                message = "Android will ask whether PeloBreak may use the cable."
            )
        )

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != ACTION_USB_PERMISSION) return
                stopUsbReceiver()
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    runUsbBootstrap(manager, device)
                } else {
                    ui = ui.copy(
                        usb = ui.usb.copy(
                            running = false,
                            stage = UsbStage.FAILED,
                            error = "Android did not allow PeloBreak to use the cable. Tap Enable Wi-Fi mode again and choose Allow."
                        )
                    )
                }
            }
        }
        usbReceiver = receiver
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_EXPORTED
        )

        // Android 12+ adds the grant to the intent, which a mutable PendingIntent allows.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(
            app,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(app.packageName),
            flags or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.requestPermission(device, pending)
    }

    private fun runUsbBootstrap(manager: UsbManager, device: UsbDevice) {
        ui = ui.copy(
            usb = ui.usb.copy(
                open = true,
                running = true,
                stage = UsbStage.CONNECTING,
                message = null,
                error = null
            )
        )

        viewModelScope.launch {
            try {
                usb.enableWifiMode(manager, device) { stage ->
                    ui = ui.copy(usb = ui.usb.copy(stage = stage))
                }
                prefs.tcpipAt = System.currentTimeMillis()
                ui = ui.copy(
                    usb = ui.usb.copy(
                        running = false,
                        stage = UsbStage.DONE,
                        message = "Wi-Fi mode is on. Unplug the cable — the bike is restarting its debugging bridge, and PeloBreak is looking for it on this Wi-Fi."
                    ),
                    tcpipBefore = true
                )
                delay(8_000)
                ui = ui.copy(usb = UsbUi())
                go(Screen.CONNECT)
                scan()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val message = if (error is UsbBootstrapException) {
                    error.message ?: "The cable step failed."
                } else {
                    humanError(error)
                }
                ui = ui.copy(
                    usb = ui.usb.copy(running = false, stage = UsbStage.FAILED, error = message)
                )
            }
        }
    }

    private fun stopUsbReceiver() {
        val receiver = usbReceiver ?: return
        usbReceiver = null
        runCatching { getApplication<Application>().unregisterReceiver(receiver) }
    }

    fun updateHost(value: String) {
        ui = ui.copy(host = value, error = null)
    }

    fun updatePort(value: String) {
        ui = ui.copy(port = value.filter { it.isDigit() }.take(5), error = null)
    }

    fun updatePairingPort(value: String) {
        ui = ui.copy(pairingPort = value.filter { it.isDigit() }.take(5), error = null)
    }

    fun updateCode(value: String) {
        ui = ui.copy(code = value.filter { it.isDigit() }.take(6), error = null)
    }

    /**
     * A bike advertises two things while wireless debugging is on: a plain ADB port
     * and, while the pairing dialog is open, a pairing port. Tapping the plain one
     * connects with no code at all; the other asks only for the six digits.
     */
    fun connectEndpoint(endpoint: Endpoint) {
        when (endpoint.kind) {
            EndpointKind.PAIRING -> ui = ui.copy(
                host = endpoint.host,
                pairingPort = endpoint.port.toString(),
                needsCode = true,
                code = "",
                error = null,
                notice = "Type the six-digit code shown on the bike."
            )
            EndpointKind.CONNECT -> {
                ui = ui.copy(
                    host = endpoint.host,
                    port = endpoint.port.toString(),
                    error = null,
                    notice = null
                )
                connect()
            }
        }
    }

    fun scan() {
        if (ui.scanning) return
        stopDiscovery()
        probed.clear()
        classicChecked.clear()
        autoConnecting = false
        ui = ui.copy(
            scanning = true,
            endpoints = emptyList(),
            error = null,
            notice = "Looking for bikes on this Wi-Fi…"
        )

        startDiscovery()

        scanJob = viewModelScope.launch {
            val ips = NetworkScanner.scan {}
            val guessed = ips.map { Endpoint("ADB on $CLASSIC_PORT", it, CLASSIC_PORT, EndpointKind.CONNECT, classic = true) }
            ui = ui.copy(
                endpoints = (ui.endpoints + guessed).distinctBy { it.host to it.port }
            )
            // Ask every address who it is before the list is shown.
            probeNew()
            ui = ui.copy(scanning = false)

            // One bike and nothing else: the rider should not have to tap it.
            val onlyBike = ui.endpoints.filter { it.peloton == true && it.kind == EndpointKind.CONNECT }
            if (!ui.connected && onlyBike.size == 1 && !autoConnecting) {
                autoConnecting = true
                val bike = onlyBike.first()
                ui = ui.copy(notice = "Found ${bike.model?.takeIf { it.isNotBlank() } ?: "your bike"}. Connecting…")
                connectEndpoint(bike)
                return@launch
            }

            val bikes = ui.endpoints.count { it.peloton == true }
            val others = ui.endpoints.count { it.peloton == false }
            when {
                ui.endpoints.isEmpty() -> ui = ui.copy(
                    notice = "No bikes answered yet. PeloBreak keeps listening while this screen is open, so a bike that wakes up will appear. You can also type its IP below."
                )
                bikes == 0 && others > 0 -> ui = ui.copy(
                    notice = "Only other Android devices answered — no Peloton among them. Wake the bike and check it is on this Wi-Fi."
                )
                bikes == 0 -> {
                    val hosts = ui.endpoints.map { it.host }.distinct()
                    ui = ui.copy(
                        notice = if (hosts.size == 1) {
                            "${hosts.first()} answered, but it will not say what it is until the bike approves this phone. Tap it, then tap Allow on the bike's screen."
                        } else {
                            "${hosts.size} devices answered and none will say what it is until the bike approves this phone. Tap the one whose address matches the bike's Wireless debugging screen."
                        }
                    )
                }
            }
            // No stop here: the listener keeps finding bikes while this screen is open.
        }
    }

    fun connect() {
        val host = ui.host.trim()
        val port = ui.port.toIntOrNull() ?: 5555
        if (host.isBlank()) {
            ui = ui.copy(error = "Enter the bike's IP address first.")
            return
        }
        viewModelScope.launch {
            try {
                connectFirstWorking(host, listOf(port))
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(busy = null, error = humanError(error))
                if (looksLikePairingProblem(error)) expectPairingCode()
            }
        }
    }

    fun connectSaved() {
        val saved = ui.savedBike ?: return
        ui = ui.copy(host = saved.host, port = saved.port.toString())
        viewModelScope.launch {
            try {
                connectFirstWorking(saved.host, listOf(saved.port))
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(busy = null, error = humanError(error))
                if (looksLikePairingProblem(error)) expectPairingCode()
            }
        }
    }

    fun pairAndConnect() {
        val host = ui.host.trim()
        val pairingPort = ui.pairingPort.toIntOrNull()
        val code = ui.code.trim()

        if (host.isBlank() || pairingPort == null) {
            ui = ui.copy(
                error = "PeloBreak needs the bike's pairing address. Open the pairing dialog on the bike and scan again."
            )
            return
        }
        if (code.length != 6) {
            ui = ui.copy(error = "The pairing code is six digits. Check the dialog on the bike.")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            ui = ui.copy(
                error = "Pairing with a code needs Android 10 or newer on this phone. Use a computer to enable Wi-Fi debugging once, then connect to port 5555."
            )
            return
        }

        viewModelScope.launch {
            ui = ui.copy(busy = "Pairing", error = null, notice = "Pairing with the bike…")
            try {
                adb.pair(host, pairingPort, code)
                ui = ui.copy(
                    needsCode = false,
                    code = "",
                    notice = "Paired. Opening the connection…"
                )
                // Pairing lands on a different port, and wireless debugging picks a new one
                // each time it is switched on. Try the address the bike advertises now
                // before falling back to whatever was typed and to 5555.
                connectFirstWorking(host, listOfNotNull(ui.port.toIntOrNull(), 5555))
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(busy = null, error = humanError(error))
                if (looksLikePairingProblem(error)) expectPairingCode()
            }
        }
    }

    private suspend fun connectInternal(host: String, port: Int) {
        ui = ui.copy(
            busy = "Connecting",
            error = null,
            notice = if (port == CLASSIC_PORT) {
                "Trying the bike's plain debugging port. If the bike asks, tick “Always allow” and tap Allow — there is no code."
            } else {
                "Look at the bike screen. Tap Allow if Android asks."
            }
        )
        runCatching { kadb?.close() }
        kadb = null

        val client = adb.connect(host, port)
        val info = try {
            adb.inspect(client, "$host:$port")
        } catch (error: Throwable) {
            runCatching { client.close() }
            throw error
        }
        kadb = client

        // Read before the new value replaces it: a different build means the bike took a
        // Peloton update, which is exactly when its app and updaters can come back on.
        val previous = prefs.savedBike
        val changedBuild = previous != null &&
            previous.build.isNotBlank() &&
            info.build.isNotBlank() &&
            previous.build != "Unknown build" &&
            info.build != "Unknown build" &&
            previous.build != info.build

        val saved = SavedBike(host, port, info.model, info.build, System.currentTimeMillis())
        prefs.savedBike = saved

        // Read what the bike holds, and how old it is, so the picker can say an update
        // exists instead of leaving the rider to guess. One shell call per app; a
        // package that is not there has no entry.
        // The two apps this phone carries are asked for as well: without their versions the
        // Apps screen cannot tell whether the bike's copy is older than the one here.
        val versions = runCatching {
            adb.installedVersions(client, APPS.mapNotNull { it.packageId } + RideApp.PACKAGE + HomeApp.PACKAGE)
        }.getOrDefault(emptyMap())
        // What the bike says is off, kept for Undo: a phone that was wiped still has to
        // be able to put the bike back.
        val disabledNow = runCatching { adb.disabledPackages(client) }.getOrDefault(emptySet())

        // A tick on an app the bike already holds would only send a build it has, so
        // those start unticked and the rider ticks one to replace it deliberately.
        val compatible = ui.selected.filter { id ->
            val app = appById(id)
            val minimum = app?.minSdk ?: 26
            info.sdk >= minimum && (app?.packageId?.let { !info.has(it) } ?: true)
        }.toSet()

        ui = ui.copy(
            host = host,
            port = port.toString(),
            bikeInfo = info,
            bikeVersions = versions,
            bundledVersions = carriedVersions(),
            bikeDisabled = disabledNow,
            savedBike = saved,
            busy = null,
            notice = if (changedBuild) {
                "Connected to ${info.model}, on a new build (${info.build}). Run Check my bike " +
                    "before riding: a Peloton update is when its app and update services can come back."
            } else {
                "Connected to ${info.model}."
            },
            selected = compatible,
            protectChoice = info.updatersPresent.map { it.packageId }.toSet(),
            coreChoice = info.corePresent.map { it.packageId }.toSet(),
            // A bike set up before still reads as paused/off, because these come from
            // what the bike reports rather than from this phone's memory.
            protectionDone = disabledNow.any { id -> UPDATERS.any { it.packageId == id } },
            coreDone = disabledNow.any { id -> PELOTON_CORE.any { it.packageId == id } },
            needsCode = false
        )

        loadCatalog()
        askForPlainPort()
    }

    /**
     * The versions of the two apps carried inside this APK, read from the files themselves
     * rather than from a constant, so they cannot drift from what is actually shipped.
     */
    /** What the bike says each app's version is now, after something was sent to it. */
    private suspend fun readVersions(bike: Kadb): Map<String, String> = runCatching {
        adb.installedVersions(bike, APPS.mapNotNull { it.packageId } + RideApp.PACKAGE + HomeApp.PACKAGE)
    }.getOrDefault(ui.bikeVersions)

    private suspend fun carriedVersions(): Map<String, String> = withContext(Dispatchers.IO) {
        listOf(HomeApp.PACKAGE to HomeApp.ASSET, RideApp.PACKAGE to RideApp.ASSET).mapNotNull { (packageId, asset) ->
            runCatching {
                val file = File(getApplication<Application>().cacheDir, asset)
                getApplication<Application>().assets.open(asset).use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                @Suppress("DEPRECATION")
                getApplication<Application>().packageManager
                    .getPackageArchiveInfo(file.absolutePath, 0)?.versionName
            }.getOrNull()?.let { version -> packageId to version }
        }.toMap()
    }

    /**
     * Android only reads `persist.adb.tcp.port` when adbd starts, so this changes nothing
     * now. It decides whether the plain port — the one that never asks for a code — is
     * still there after the bike reboots, and a bike that refuses says so in its own
     * words, which is more use than a boolean.
     */
    private fun askForPlainPort() {
        val client = kadb ?: return
        if (ui.plainPortChecking) return
        ui = ui.copy(plainPortChecking = true, plainPort = null)
        viewModelScope.launch {
            val result = try {
                adb.keepPlainPort(client, CLASSIC_PORT)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                PlainPortResult(false, error.message.orEmpty())
            }
            ui = ui.copy(plainPortChecking = false, plainPort = result)
        }
    }

    // ---- Health ------------------------------------------------------------------

    /**
     * Opens the check and runs it. Everything it reads is a read: nothing on the bike is
     * touched until the rider taps Fix, so opening this screen is always safe.
     */
    fun openHealth() {
        ui = ui.copy(healthOpen = true, healthMessage = null)
        checkHealth()
    }

    fun closeHealth() {
        if (ui.healthBusy != null) return
        ui = ui.copy(healthOpen = false, healthMessage = null)
    }

    fun checkHealth() {
        if (ui.healthChecking || ui.healthBusy != null) return
        ui = ui.copy(healthChecking = true, healthMessage = null)
        viewModelScope.launch {
            val client = try {
                ensureClient()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(
                    healthChecking = false,
                    health = HealthReport(
                        model = ui.savedBike?.model ?: "the bike",
                        items = listOf(
                            HealthItem(
                                id = "bike",
                                title = "The bike",
                                detail = "${humanError(error)} Wake the bike, check this phone is on its Wi-Fi, then check again.",
                                state = HealthState.INFO
                            )
                        )
                    )
                )
                return@launch
            }

            // Read the bike itself rather than trusting what connect time saw: the whole
            // point of a health check is that the bike may have changed since.
            val info = runCatching { adb.inspect(client, ui.bikeInfo?.serial.orEmpty()) }
                .getOrElse { ui.bikeInfo }
            val versions = runCatching {
                adb.installedVersions(client, APPS.mapNotNull { it.packageId })
            }.getOrDefault(ui.bikeVersions)
            val portProp = runCatching { adb.plainPortProperty(client) }.getOrDefault("")

            ui = ui.copy(
                bikeInfo = info,
                bikeVersions = versions,
                bikeDisabled = info?.disabled ?: ui.bikeDisabled,
                healthChecking = false,
                health = info?.let { buildHealth(it, portProp, versions, ui.catalog) }
            )
        }
    }

    /**
     * One line per piece of a finished setup, each with the answer rather than the raw
     * read. What cannot be put right automatically is a note, not a failure.
     */
    private fun buildHealth(
        info: BikeInfo,
        portProp: String,
        versions: Map<String, String>,
        catalog: List<ResolvedApp>
    ): HealthReport {
        val items = mutableListOf<HealthItem>()

        items += if (portProp == CLASSIC_PORT.toString()) {
            HealthItem(
                "restart",
                "Connection after a restart",
                "The bike keeps port $CLASSIC_PORT, so it answers again without a code or the cable.",
                HealthState.OK
            )
        } else {
            HealthItem(
                "restart",
                "Connection after a restart",
                "The bike does not keep port $CLASSIC_PORT, so after a restart it wants the pairing code again — or the cable, on a bike with no code screen.",
                HealthState.FIX
            )
        }

        // The two apps this exists for: on the bike, and at the build this phone would
        // send. A version the bike will not report is left alone rather than guessed at.
        val missing = CORE_IDS.mapNotNull { id ->
            val app = appById(id) ?: return@mapNotNull null
            val packageId = app.packageId ?: return@mapNotNull null
            if (!info.has(packageId)) return@mapNotNull app.name
            val held = versions[packageId] ?: return@mapNotNull null
            val newest = catalog.firstOrNull { it.app.id == id }?.version ?: return@mapNotNull null
            if (alreadyHasVersion(held, newest)) null else app.name
        }
        items += if (missing.isEmpty()) {
            HealthItem(
                "apps",
                "OpenRide and Grupetto",
                "Both are on the bike, at the build this phone would send.",
                HealthState.OK
            )
        } else {
            HealthItem(
                "apps",
                "OpenRide and Grupetto",
                "${missing.joinToString(" and ")} ${if (missing.size == 1) "is" else "are"} missing, or older than the newest build.",
                HealthState.FIX,
                apps = CORE_IDS.filter { id ->
                    val app = appById(id) ?: return@filter false
                    app.name in missing
                }
            )
        }

        val running = info.updatersPresent
        items += if (running.isEmpty()) {
            HealthItem(
                "updaters",
                "Peloton's update services",
                if (info.updatersOff.isEmpty()) "This bike lists none to pause."
                else "Paused, so a firmware push cannot undo the setup.",
                HealthState.OK
            )
        } else {
            HealthItem(
                "updaters",
                "Peloton's update services",
                "${running.joinToString { it.label }} ${if (running.size == 1) "is" else "are"} running again, so a firmware push could undo the setup.",
                HealthState.FIX
            )
        }

        // Peloton's app is only safe to switch off where the bike starts somewhere else.
        val coreOn = info.corePresent
        items += when {
            coreOn.isNotEmpty() && info.hasOtherHome -> HealthItem(
                "peloton-app",
                "Peloton's app",
                "Still on. The bike starts on something else, so turning it off frees the sensor stream for OpenRide and Grupetto.",
                HealthState.FIX
            )
            coreOn.isEmpty() && !info.hasOtherHome -> HealthItem(
                "peloton-app-back",
                "Peloton's app",
                "Off, while Peloton's app is still what the bike starts into. That leaves it booting into nothing, so it goes back on first.",
                HealthState.FIX
            )
            coreOn.isNotEmpty() -> HealthItem(
                "peloton-app",
                "Peloton's app",
                "On, and it is what the bike starts into. Left on purpose: turning it off would leave an empty screen.",
                HealthState.OK
            )
            else -> HealthItem(
                "peloton-app",
                "Peloton's app",
                "Off, and the bike starts somewhere else. The sensor stream is free.",
                HealthState.OK
            )
        }

        // The one Peloton package that has to stay on: the bike's own numbers come through
        // it. PeloBreak never switches it off, and this line is here for the rider who
        // decides to tidy up the rest of Peloton by hand.
        val bridge = "com.onepeloton.affernetservice"
        if (info.has(bridge)) {
            val on = info.isOn(bridge)
            items += HealthItem(
                "sensor-bridge",
                "The bike's sensor bridge",
                if (on) {
                    "On, and it stays on: cadence, resistance and power come through it. PeloBreak never switches this one off."
                } else {
                    "Off. Nothing here turns this off, and without it the bike has no numbers to give OpenRide or Grupetto."
                },
                if (on) HealthState.OK else HealthState.INFO
            )
        }

        val home = info.homePackage
        items += HealthItem(
            "home",
            "The bike's Home",
            when {
                home == HomeApp.PACKAGE -> "${HomeApp.LABEL} answers Home."
                home == HomeApp.LEGACY_PACKAGE ->
                    "The old home screen still answers Home. Install PeloBreak Home from the Apps screen to replace it."
                info.homeIsPeloton -> "Peloton's app answers Home."
                home.isBlank() || home == "Unknown" -> "The bike would not say which app answers Home."
                else -> "$home answers Home."
            },
            HealthState.INFO
        )

        // The launcher from before the rename: only removable once Home has moved, or
        // the bike would be left starting into an app that is about to be deleted.
        if (info.has(HomeApp.LEGACY_PACKAGE) && home == HomeApp.PACKAGE) {
            items += HealthItem(
                "legacy",
                "The old home screen",
                "An old home screen is still installed and nothing starts into it. PeloBreak Home answers Home now, so it is safe to remove.",
                HealthState.FIX
            )
        }

        if (!prefs.hasJournal() && info.installed.any { id -> APPS.any { it.packageId == id } }) {
            items += HealthItem(
                "journal",
                "This phone's record",
                "No record of the setup on this phone — the app id changed in 0.8.10, and a change of id starts a new record. Undo reads the bike's own state, so nothing is lost.",
                HealthState.INFO
            )
        }

        return HealthReport(model = info.model, items = items)
    }

    /**
     * Puts right only what the check marked, in an order that cannot leave the bike
     * worse: Peloton's app comes back on first, then the switches, then the leftover
     * launcher. Missing apps are the one item that needs the download pipeline, so that
     * hands over to the install screen rather than growing a second copy of it.
     */
    fun repairHealth() {
        val report = ui.health ?: return
        val ids = report.toFix.map { it.id }.toSet()
        if (ids.isEmpty() || ui.healthBusy != null || ui.install.running) return

        ui = ui.copy(healthBusy = "Looking at the bike…", healthMessage = null)
        viewModelScope.launch {
            val client = try {
                ensureClient()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(healthBusy = null, healthMessage = humanError(error))
                return@launch
            }

            // A link that drops between two changes must not leave the screen spinning
            // and the app on a crash: whatever was already done stands, and Fix can be
            // tapped again once the bike is back.
            try {
                repairOnBike(client, report)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(
                    healthBusy = null,
                    healthMessage = "${humanError(error)} Anything already changed was kept — check again when the bike is back."
                )
            }
        }
    }

    /** The changes themselves, in the one order that cannot leave the bike worse. */
    private suspend fun repairOnBike(client: Kadb, report: HealthReport) {
        val ids = report.toFix.map { it.id }.toSet()
        val info = ui.bikeInfo
        val changed = mutableListOf<String>()
        val refused = mutableListOf<String>()

        if ("peloton-app-back" in ids) {
            for (packageId in info?.coreOff.orEmpty()) {
                ui = ui.copy(healthBusy = "Turning Peloton's app back on…")
                if (adb.enable(client, packageId.packageId)) {
                    changed += "Peloton's app is back on"
                } else {
                    refused += packageId.label
                }
            }
        }

        val toSwitchOff = buildList {
            if ("updaters" in ids) addAll(info?.updatersPresent.orEmpty())
            if ("peloton-app" in ids) addAll(info?.corePresent.orEmpty())
        }
        if (toSwitchOff.isNotEmpty()) {
            val off = mutableListOf<String>()
            for (item in toSwitchOff) {
                ui = ui.copy(healthBusy = "Switching off ${item.label}…")
                if (adb.disable(client, item.packageId)) off += item.packageId else refused += item.label
            }
            if (off.isNotEmpty()) {
                prefs.rememberDisabled(off)
                changed += "${off.size} ${if (off.size == 1) "service" else "services"} switched off"
            }
        }

        if ("restart" in ids) {
            ui = ui.copy(healthBusy = "Asking the bike to remember the connection…")
            val result = runCatching { adb.keepPlainPort(client, CLASSIC_PORT) }.getOrNull()
            if (result?.accepted == true) {
                changed += "the bike will keep port $CLASSIC_PORT"
            } else {
                val said = result?.detail?.takeIf { it.isNotBlank() } ?: "it did not say why"
                refused += "port $CLASSIC_PORT ($said)"
            }
        }

        if ("legacy" in ids) {
            ui = ui.copy(healthBusy = "Removing the old home screen…")
            val gone = runCatching { adb.uninstall(client, HomeApp.LEGACY_PACKAGE) }
            if (gone.isSuccess) changed += "the old home screen is gone"
            else refused += "the old home screen"
            log(
                if (gone.isSuccess) "Removed the old home screen." else "The old home screen would not go.",
                null,
                if (gone.isSuccess) EventLevel.OK else EventLevel.ERROR
            )
        }

        val apps = report.items.firstOrNull { it.id == "apps" }?.apps.orEmpty()
        if ("apps" in ids && apps.isNotEmpty()) {
            if (ui.catalog.isEmpty()) {
                refused += "the apps (open the Apps screen once so the newest versions are known)"
            } else {
                ui = ui.copy(
                    healthOpen = false,
                    healthBusy = null,
                    healthMessage = null,
                    selected = apps.toSet()
                )
                startInstall()
                return
            }
        }

        ui = ui.copy(
            healthBusy = null,
            healthMessage = when {
                changed.isEmpty() && refused.isEmpty() -> "Nothing needed changing."
                refused.isEmpty() -> changed.joinToString("; ").replaceFirstChar { it.uppercase() } + "."
                changed.isEmpty() -> "Could not change: ${refused.joinToString()}."
                else -> changed.joinToString("; ").replaceFirstChar { it.uppercase() } +
                    ". Still refused: ${refused.joinToString()}."
            }
        )
        checkHealth()
    }

    /**
     * Takes the plain port back on its own, for a rider who wants the bike to stop
     * answering on 5555 while the apps and Home stay where they are.
     */
    fun turnOffPlainPort() {
        if (ui.plainPortChecking) return
        ui = ui.copy(plainPortChecking = true)
        viewModelScope.launch {
            val result = try {
                adb.clearPlainPort(ensureClient())
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                PlainPortResult(false, humanError(error))
            }
            ui = ui.copy(plainPortChecking = false, plainPort = result)
        }
    }

    fun forgetBike() {
        prefs.savedBike = null
        ui = ui.copy(savedBike = null, bikeInfo = null, plainPort = null)
        runCatching { kadb?.close() }
        kadb = null
    }

    fun loadCatalog() {
        if (ui.catalogLoading) return
        ui = ui.copy(catalogLoading = true, catalogError = null)
        viewModelScope.launch {
            try {
                val resolved = APPS.map { catalog.resolve(it) }
                ui = ui.copy(
                    catalog = resolved,
                    catalogLoading = false,
                    // With the newest versions in hand the ticks mean something: an app
                    // the bike is missing, or holds an older build of, starts ticked.
                    selected = ui.bikeInfo?.let { info ->
                        defaultSelection(resolved, info, ui.bikeVersions)
                    } ?: emptySet()
                )
                if (pendingSetup) {
                    pendingSetup = false
                    setUpEverything()
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val wasPending = pendingSetup
                pendingSetup = false
                val message = humanError(error)
                ui = ui.copy(
                    catalogLoading = false,
                    catalogError = message,
                    error = if (wasPending) "Could not check the newest app versions. $message" else ui.error
                )
            }
        }
    }

    fun toggleApp(id: String) {
        val app = appById(id) ?: return
        val sdk = ui.bikeInfo?.sdk ?: return
        if (sdk < app.minSdk) return

        val next = ui.selected.toMutableSet()
        if (!next.add(id)) next.remove(id)
        ui = ui.copy(selected = next)
    }

    /**
     * The ticks this bike starts with: the recommended apps it can run that are missing
     * or older than the newest release. A copy that is already current stays unticked,
     * and an app whose version the bike would not report is left alone rather than
     * guessed at.
     */
    private fun defaultSelection(
        resolved: List<ResolvedApp>,
        info: BikeInfo,
        versions: Map<String, String>
    ): Set<String> = resolved.filter { entry ->
        val app = entry.app
        val packageId = app.packageId
        app.core && info.sdk >= app.minSdk && packageId != null &&
            if (info.has(packageId)) {
                versions[packageId]?.let { held ->
                    !alreadyHasVersion(held, entry.version)
                } ?: false
            } else {
                true
            }
    }.map { it.app.id }.toSet()

    fun startInstall() {
        if (ui.install.running) return
        if (ui.savedBike == null && kadb == null) {
            ui = ui.copy(error = "Connect to the bike once before installing.")
            return
        }

        val sdk = ui.bikeInfo?.sdk ?: 0
        val chosen = ui.catalog.filter { resolved ->
            resolved.app.id in ui.selected && sdk >= resolved.app.minSdk
        }
        if (chosen.isEmpty()) {
            // "Choose one" is wrong advice for a bike older than everything in the
            // catalogue: there is nothing to choose, and saying so is the honest answer.
            val floor = ui.catalog.minOfOrNull { it.app.minSdk } ?: 26
            val android = ui.bikeInfo?.androidVersion?.takeIf { it.isNotBlank() } ?: "an older version"
            ui = ui.copy(
                error = if (sdk in 1 until floor) {
                    "This bike runs Android $android, and every app PeloBreak installs needs a " +
                        "newer one. Nothing has been sent, and nothing on the bike has changed."
                } else {
                    "Choose at least one compatible app."
                }
            )
            return
        }

        ui = ui.copy(
            screen = Screen.INSTALL,
            install = InstallUi(running = true, stage = "Starting…")
        )

        viewModelScope.launch {
            val automatic = autoSetup
            autoSetup = false
            val directory = File(getApplication<Application>().cacheDir, "apks").apply { mkdirs() }
            val failures = mutableListOf<String>()
            val installedNow = mutableListOf<String>()
            var completed = 0

            try {
                val bike = ensureClient()

                // A build the bike already holds does not need sending again: it is a
                // download and a transfer that change nothing. Ask first, and send only
                // what is missing or older.
                val onBike = runCatching {
                    adb.installedVersions(bike, chosen.mapNotNull { it.app.packageId })
                }.getOrDefault(emptyMap())
                val send = chosen.filter { resolved ->
                    val packageId = resolved.app.packageId ?: return@filter true
                    val held = onBike[packageId]
                    if (held != null) return@filter !alreadyHasVersion(held, resolved.version)
                    // No version came back. Ask the bike right now: the package list this
                    // session read at connect time goes stale the moment an app is removed
                    // another way, and believing it is how an app that is gone gets skipped
                    // as "already there". Unknown still means send — a needless reinstall is
                    // the cheaper mistake than a silent no-op.
                    runCatching { adb.isInstalled(bike, packageId) }.getOrNull() != true
                }
                (chosen - send.toSet()).forEach { resolved ->
                    // Say what the bike itself reported. "1.3.0-real" against GitHub's
                    // "v1.3.0" is the whole reason this line is worth reading.
                    val held = resolved.app.packageId?.let { onBike[it] }
                    log(
                        if (held != null) {
                            "${resolved.app.name} is on the bike as $held, so nothing was sent."
                        } else {
                            "${resolved.app.name} is on the bike, but its version could not be read, so nothing was sent."
                        },
                        resolved.app.id,
                        EventLevel.OK
                    )
                    // The overlay still has to be allowed, or an app that is already
                    // there comes up asking for a permission nothing granted.
                    if (resolved.app.id == "grupetto") runCatching { adb.grantOverlay(bike) }
                }
                val total = send.size

                // With nothing to install, the bike's own setting is better left alone.
                if (send.isNotEmpty()) turnOffVerifier(bike)

                send.forEachIndexed { index, resolved ->
                    val app = resolved.app
                    try {
                        ui = ui.copy(install = ui.install.copy(stage = "Preparing ${app.name}"))
                        log("${app.name} ${resolved.version}", app.id)

                        val apk = catalog.download(resolved, directory) { fraction ->
                            val overall = (index + fraction * 0.7f) / total
                            ui = ui.copy(
                                install = ui.install.copy(
                                    progress = overall.coerceIn(0f, 0.99f),
                                    stage = "Downloading ${app.name}"
                                )
                            )
                        }

                        // The download is checked against the name and certificate pinned
                        // for this app before a single byte goes to the bike.
                        verifyDownload(resolved, apk)
                        ui = ui.copy(install = ui.install.copy(stage = "Installing ${app.name}"))
                        log("Sending ${app.name} to the bike…", app.id)

                        val client = try {
                            ensureClient()
                        } catch (error: Throwable) {
                            if (error is CancellationException) throw error
                            throw InstallAborted(error)
                        }
                        adb.install(client, apk)

                        // "No exception" is not the same as "it is on the bike".
                        val packageId = app.packageId
                        if (packageId != null && !adb.isInstalled(client, packageId)) {
                            throw IOException(
                                "${app.name} was sent, but Android does not list $packageId. " +
                                    "The bike probably rejected the build — wrong processor or a different signing key."
                            )
                        }

                        packageId?.let { prefs.rememberInstalled(it, app.name) }
                        if (app.id == "grupetto") adb.grantOverlay(client)

                        completed += 1
                        installedNow += app.name
                        log("${app.name} installed.", app.id, EventLevel.OK)
                        ui = ui.copy(
                            install = ui.install.copy(
                                progress = (index + 1).toFloat() / total,
                                stage = "${app.name} installed"
                            ),
                            // The picker reads this: the app is current now, not old.
                            bikeVersions = if (packageId == null) ui.bikeVersions
                            else ui.bikeVersions + (packageId to resolved.version)
                        )
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        // A lost connection is not one app's problem: the rest cannot run either.
                        if (error is InstallAborted) throw error

                        val message = humanInstallError(error)
                        failures += "${app.name}: $message"
                        log("${app.name} was skipped. $message", app.id, EventLevel.ERROR)
                        // A bike holding an older copy from another source is a choice to
                        // offer, not a batch to abandon.
                        val packageId = app.packageId
                        if (packageId != null && isSignatureMismatch(error)) {
                            ui = ui.copy(
                                install = ui.install.copy(
                                    replaceWith = ReplaceOffer(app.id, app.name, packageId)
                                )
                            )
                        }
                        ui = ui.copy(
                            install = ui.install.copy(progress = (index + 1).toFloat() / total)
                        )
                    }
                }

                // Whatever the batch did, the bike's own setting goes back now.
                runCatching { putVerifierBack(bike) }

                // Only a bike with nowhere to start gets a home screen. One that already
                // boots into OpenRide, or into a launcher the rider put there, keeps the
                // Home it has — and says so, so the log never leaves it a mystery.
                if (needsOwnHome(ui.bikeInfo)) {
                    installHome(bike)
                } else {
                    val where = ui.bikeInfo?.homeApp?.takeIf { it.isNotBlank() && it != "Unknown" }
                    log(
                        if (where != null) {
                            "The bike starts on $where, so its home screen was left alone."
                        } else {
                            "The bike already has a home screen, so it was left alone."
                        },
                        null,
                        EventLevel.INFO
                    )
                }

                val summary = when {
                    failures.isEmpty() -> null
                    completed == 0 -> "Nothing installed. ${failures.joinToString(" ")}"
                    else -> "$completed of $total installed; the rest were skipped. ${failures.joinToString(" ")}"
                }
                ui = ui.copy(
                    installedApps = installedNow,
                    install = ui.install.copy(
                        running = false,
                        done = failures.isEmpty(),
                        progress = 1f,
                        stage = when {
                            failures.isEmpty() && send.isEmpty() -> "Already up to date"
                            failures.isEmpty() -> "All done"
                            completed == 0 -> "Stopped"
                            else -> "$completed of $total installed"
                        },
                        error = summary,
                        skipped = failures.map { it.substringBefore(':').trim() }
                    )
                )
                if (summary == null && send.isEmpty()) {
                    log(
                        "Nothing needed sending — what you chose is already on the bike.",
                        null,
                        EventLevel.OK
                    )
                } else if (summary == null) {
                    log("Everything is on the bike.", null, EventLevel.OK)
                } else {
                    log(summary, null, EventLevel.ERROR)
                }
                // A skipped app is the rider's business: stay here and name it rather
                // than sliding past it to the result page. With nothing sent there is
                // nothing to watch, so the result page is the honest place to land.
                if (failures.isEmpty() && (send.isEmpty() || (automatic && completed > 0))) {
                    finishSetup()
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                // A run that stops partway must not leave the verifier off either.
                runCatching { kadb?.let { putVerifierBack(it) } }
                val message = humanInstallError(error)
                log(message, null, EventLevel.ERROR)
                ui = ui.copy(
                    install = ui.install.copy(running = false, error = message, stage = "Stopped")
                )
            }
        }
    }

    /**
     * The bike refuses a build signed by another key, and no retry changes that: the old
     * copy has to go. It takes the app's own data on the bike with it, which is why this
     * is a button with its own warning rather than something the install run does alone.
     */
    fun replaceIncompatible() {
        val offer = ui.install.replaceWith ?: return
        if (ui.install.running) return
        if (offer.packageId.isBlank()) {
            ui = ui.copy(
                install = ui.install.copy(error = "${offer.name} has no package name, so nothing can be removed.")
            )
            return
        }

        viewModelScope.launch {
            ui = ui.copy(
                install = ui.install.copy(
                    running = true,
                    error = null,
                    replaceWith = null,
                    stage = "Removing the old ${offer.name}"
                )
            )
            log("Removing the old ${offer.name} from the bike…", offer.appId)
            try {
                val client = ensureClient()
                adb.uninstall(client, offer.packageId)
                log(
                    "The old ${offer.name} is gone. Installing the new build.",
                    offer.appId,
                    EventLevel.OK
                )
                ui = ui.copy(install = ui.install.copy(running = false))
                startInstall()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val message = humanInstallError(error)
                log(message, null, EventLevel.ERROR)
                ui = ui.copy(
                    install = ui.install.copy(
                        running = false,
                        error = message,
                        stage = "Stopped",
                        replaceWith = offer
                    )
                )
            }
        }
    }

    /**
     * The only button most riders should ever need: the two apps this exists for, then the
     * switches that let them work. The install screen carries the progress; nothing here
     * asks a question, and anything unsafe is left alone with a sentence saying why.
     */
    fun setUpEverything() {
        if (ui.install.running || ui.busy != null) return
        if (!ui.connected) {
            ui = ui.copy(error = "Find the bike first — tap the one PeloBreak lists.")
            return
        }
        // The app catalogue is resolved on connect; a fast tap has to wait for it rather
        // than fail with "choose an app" when the rider chose nothing.
        if (ui.catalogLoading) return
        if (ui.catalog.isEmpty()) {
            pendingSetup = true
            ui = ui.copy(notice = "Checking the newest app versions first…")
            loadCatalog()
            return
        }

        ui = ui.copy(selected = ui.selected + setOf("openride", "grupetto"), error = null)
        autoSetup = true
        startInstall()
    }

    /**
     * Runs after the one-tap install: pause the update services, and turn Peloton's app off
     * only when the bike already starts somewhere else. A bike that boots into Peloton's
     * app keeps it, and the last screen says so in one line instead of a warning wall.
     */
    /**
     * The apps screen's only decision is which apps. Everything after that — install,
     * updates paused, Peloton's app when it is safe — runs as it does from the one tap.
     */
    fun installChosen() {
        if (ui.install.running || ui.busy != null) return
        if (ui.catalogLoading) return
        autoSetup = true
        startInstall()
    }

    /** "Finish anyway", after an app the rider can live without.
     */
    fun continueAfterSkips() {
        if (ui.install.running) return
        ui = ui.copy(install = ui.install.copy(error = null))
        if (ui.connected) finishSetup() else go(Screen.DONE)
    }

    /** The last step for a bike that keeps starting into Peloton's app. */
    fun finishLastStep() {
        val info = ui.bikeInfo ?: return
        ui = ui.copy(
            coreChoice = info.corePresent.map { it.packageId }.toSet(),
            protectChoice = info.updatersPresent.map { it.packageId }.toSet()
        )
        protect()
    }

    private fun finishSetup() {
        val info = ui.bikeInfo
        val updaters = info?.updatersPresent.orEmpty().map { it.packageId }.toSet()
        val core = if (info?.hasOtherHome == true) {
            info.corePresent.map { it.packageId }.toSet()
        } else {
            emptySet()
        }
        ui = ui.copy(protectChoice = updaters, coreChoice = core)
        if (updaters.isNotEmpty() || core.isNotEmpty()) protect()
        go(Screen.DONE)
    }

    fun toggleProtect(packageId: String) {
        val next = ui.protectChoice.toMutableSet()
        if (!next.add(packageId)) next.remove(packageId)
        ui = ui.copy(protectChoice = next)
    }

    fun toggleCore(packageId: String) {
        val next = ui.coreChoice.toMutableSet()
        if (!next.add(packageId)) next.remove(packageId)
        ui = ui.copy(coreChoice = next)
    }

    fun protect() {
        val updaters = ui.protectChoice
        val core = ui.coreChoice
        if (updaters.isEmpty() && core.isEmpty()) {
            ui = ui.copy(protectionMessage = "Choose at least one thing to turn off.")
            return
        }

        viewModelScope.launch {
            ui = ui.copy(busy = "Protecting", protectionMessage = null)
            val disabledCore = mutableListOf<String>()
            val disabledUpdaters = mutableListOf<String>()
            val failed = mutableListOf<String>()

            val client = try {
                ensureClient()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(busy = null, protectionMessage = humanError(error))
                return@launch
            }

            // Ask the bike who answers Home now, rather than trusting the cached value
            // from connect time: riders usually set their launcher between the two.
            runCatching { adb.homeActivity(client) }.getOrNull()?.let { liveHome ->
                ui = ui.copy(bikeInfo = ui.bikeInfo?.copy(homeApp = liveHome))
            }

            // Turning off Peloton's app only strands the bike when that app is Home. Any
            // other launcher — PeloBreak Home, OpenRide, Nova, the stock one — is enough.
            if (core.isNotEmpty() && ui.bikeInfo?.hasOtherHome != true) {
                val home = ui.bikeInfo?.homeApp ?: "unknown"
                ui = ui.copy(
                    busy = null,
                    protectionMessage = "This bike still boots into Peloton's app ($home), so turning it off would leave an empty screen. Hand Home to another launcher first — the buttons under “For live numbers” can do it — then tap again."
                )
                return@launch
            }

            // The stock app goes first: with it still running the sensor service can
            // hand its frames to Peloton instead of OpenRide or Grupetto.
            for (packageId in core) {
                if (adb.disable(client, packageId)) disabledCore.add(packageId) else failed.add(packageId)
            }
            for (packageId in updaters) {
                if (adb.disable(client, packageId)) disabledUpdaters.add(packageId) else failed.add(packageId)
            }

            val disabled = disabledCore + disabledUpdaters
            if (disabled.isNotEmpty()) prefs.rememberDisabled(disabled)
            // Keep the bike's own description in step, so the result page reads the
            // truth the moment the batch ends instead of the state from connect time.
            if (disabled.isNotEmpty()) {
                ui = ui.copy(
                    bikeInfo = ui.bikeInfo?.copy(
                        disabled = ui.bikeInfo?.disabled.orEmpty() + disabled
                    )
                )
            }

            val done = buildList {
                if (disabledCore.isNotEmpty()) add("Peloton's app is off; the numbers are free to go to your apps.")
                if (disabledUpdaters.isNotEmpty()) {
                    add("${disabledUpdaters.size} update ${if (disabledUpdaters.size == 1) "service" else "services"} paused.")
                }
            }.joinToString(" ")

            ui = ui.copy(
                busy = null,
                protectionDone = disabled.isNotEmpty(),
                coreDone = disabledCore.isNotEmpty(),
                protectionMessage = when {
                    failed.isNotEmpty() && disabled.isEmpty() -> "Could not turn off: ${failed.joinToString()}"
                    failed.isNotEmpty() -> "$done Could not turn off: ${failed.joinToString()}"
                    disabled.isEmpty() -> "Nothing was changed."
                    else -> done
                }
            )
        }
    }

    /**
     * Turns off Peloton's plugin cleanup, the thing that closes Netflix and Prime on a bike
     * that is not signed in. Journalled like the updaters so Undo puts it back, and offered
     * rather than done: on a Tread the speed and incline bar go with it.
     */
    fun turnOffStreaming() {
        if (ui.streamingBusy) return
        ui = ui.copy(streamingBusy = true, streamingMessage = null)
        viewModelScope.launch {
            try {
                val client = ensureClient()
                val off = adb.disable(client, STREAMING_PLUGIN.packageId)
                ui = if (off) {
                    prefs.rememberDisabled(listOf(STREAMING_PLUGIN.packageId))
                    ui.copy(
                        streamingBusy = false,
                        streamingMessage = "Peloton's plugin is off, so Netflix and Prime can " +
                            "open. Undo everything puts it back.",
                        bikeInfo = ui.bikeInfo?.copy(
                            disabled = ui.bikeInfo?.disabled.orEmpty() + STREAMING_PLUGIN.packageId
                        )
                    )
                } else {
                    ui.copy(
                        streamingBusy = false,
                        streamingMessage = "The bike would not switch it off, so nothing changed."
                    )
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(streamingBusy = false, streamingMessage = humanError(error))
            }
        }
    }

    /**
     * The apps Undo can take off: everything in the catalogue that is on the bike, not only
     * what this phone's journal remembers installing. The journal is wiped with the app's
     * data — an update or a reinstall is enough — and a list that empties itself just when a
     * rider wants to clean up is worse than no list. The tick is what makes a removal safe:
     * nothing goes without the rider naming it, and the confirmation repeats the name.
     */
    fun removableApps(): List<Pair<String, String>> {
        val onBike = ui.bikeInfo?.installed.orEmpty()
        val catalogue = APPS.mapNotNull { app -> app.packageId?.let { it to app.name } }
        return (catalogue + prefs.installed())
            .filter { (packageId, _) -> packageId in onBike }
            .distinctBy { it.first }
            .sortedBy { it.second }
    }

    fun toggleRemove(packageId: String) {
        ui = ui.copy(
            undoRemove = if (packageId in ui.undoRemove) ui.undoRemove - packageId
            else ui.undoRemove + packageId
        )
    }

    fun restore() {
        viewModelScope.launch {
            ui = ui.copy(restoring = true, restoreMessage = null)
            val client = try {
                ensureClient()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(restoring = false, restoreMessage = humanError(error))
                return@launch
            }
            // The journal is this phone's memory, and a phone gets wiped or replaced.
            // What the bike reports is the only record that survives that, so Undo reads
            // both: whichever of Peloton's services is off gets put back.
            val paused = (prefs.disabled() + ui.bikeDisabled)
                .filter { packageId ->
                    isPelotonSystem(packageId) || packageId == STREAMING_PLUGIN.packageId
                }
                .distinct()
            val failures = mutableListOf<String>()

            for (packageId in paused) {
                if (!adb.enable(client, packageId)) failures.add(packageId)
            }

            // Home goes back before the apps do: the launcher PeloBreak made Home is about
            // to be removed, and a bike whose only launcher is uninstalled has nothing to
            // start into.
            val homeBefore = prefs.homeBefore
            var homeRestored = false
            if (homeBefore != null) {
                homeRestored = runCatching { adb.setHome(client, homeBefore) }.getOrDefault(false)
                if (homeRestored) {
                    prefs.homeBefore = null
                    runCatching { adb.homeActivity(client) }.getOrNull()?.let { live ->
                        ui = ui.copy(bikeInfo = ui.bikeInfo?.copy(homeApp = live))
                    }
                } else {
                    failures.add("the bike's home screen")
                }
            }

            // Undo hands the bike back; it does not clear it. Only what the rider ticked
            // goes — the tick is the permission, so this cannot take an app they never saw
            // listed — and the list is read from the bike, because the journal dies with the
            // app's data while the apps do not.
            val removals = ui.undoRemove.mapNotNull { packageId ->
                if (ui.bikeInfo?.has(packageId) != true) return@mapNotNull null
                val name = APPS.firstOrNull { it.packageId == packageId }?.name
                    ?: prefs.installed().firstOrNull { it.first == packageId }?.second
                    ?: packageId
                packageId to name
            }
            val removed = mutableListOf<String>()
            for ((packageId, name) in removals) {
                runCatching { adb.uninstall(client, packageId) }
                    .onSuccess { removed.add(name) }
                    .onFailure { failures.add(name) }
            }

            // The verifier toggle is a bike setting PeloBreak changed, so it goes back too.
            val verifierBefore = prefs.verifierBefore
            var verifierRestored = false
            if (verifierBefore != null) {
                verifierRestored = runCatching { adb.restoreVerifier(client, verifierBefore) }
                    .getOrDefault(false)
                if (verifierRestored) prefs.verifierBefore = null else failures.add("Verify apps over USB")
            }

            prefs.forgetDisabled()
            // The result page's checklist is read from the bike, so the bike is read again:
            // an app that was just removed must not still be listed as installed, and the
            // button that opens OpenRide must not be offered when OpenRide is gone.
            val live = runCatching { adb.inspect(client, ui.bikeInfo?.serial.orEmpty()) }.getOrNull()

            // The plain port is the last change put back: telling adbd to stop drops this
            // session, so nothing is asked of the bike after it. A bike that keeps
            // listening on 5555 after PeloBreak is gone is the worst outcome here.
            val portCleared = runCatching { adb.clearPlainPort(client) }
                .getOrNull()?.accepted == true
            if (!portCleared) failures.add("the plain debugging port")
            ui = ui.copy(
                bikeInfo = live ?: ui.bikeInfo?.copy(
                    disabled = ui.bikeInfo?.disabled.orEmpty() - paused.toSet()
                ),
                restoring = false,
                restored = true,
                bikeDisabled = emptySet(),
                homeSetTo = null,
                protectionDone = false,
                coreDone = false,
                protectChoice = emptySet(),
                coreChoice = emptySet(),
                undoRemove = emptySet(),
                restoreMessage = if (failures.isEmpty()) {
                    "Restored. Peloton's app and update services are back on." +
                        (if (removed.isNotEmpty()) " Taken off the bike: ${removed.joinToString()}." else "") +
                        (if (homeRestored) " The bike's home screen is back where it was." else "") +
                        (if (verifierRestored) " Its signature-check setting is back the way it was." else "") +
                        (if (portCleared) " Its plain debugging port is off again." else "")
                } else {
                    "Partly restored. Could not change: ${failures.joinToString()}"
                }
            )
        }
    }

    /**
     * Whether this bike has nowhere to start: its Home is still Peloton's app and nothing
     * else answers, which is also the only state where turning Peloton's app off would
     * leave an empty screen. Any other bike is left with the Home it already boots into,
     * so a setup that only adds an overlay never moves the bike's home screen.
     */
    private fun needsOwnHome(info: BikeInfo?): Boolean =
        info != null && !info.hasOtherHome

    /**
     * Sends the home screen this phone carries and hands Home to it. A bike that refuses
     * it is worth a line in the log, but not worth failing a batch the rider asked for:
     * the apps are already on the bike.
     */
    private suspend fun installHome(bike: Kadb) {
        try {
            if (!putHomeOnBike(bike)) {
                log(
                    "The bike did not take the home screen. The apps are on it, but it still starts where it did.",
                    HomeApp.PACKAGE,
                    EventLevel.ERROR
                )
                return
            }
            prefs.rememberInstalled(HomeApp.PACKAGE, HomeApp.LABEL)
            makeHome(bike, HomeApp.PACKAGE, HomeApp.LABEL, HomeApp.ACTIVITY)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            val message = error.message?.takeIf { it.isNotBlank() } ?: "the transfer stopped"
            log("The home screen was not sent: $message", HomeApp.PACKAGE, EventLevel.ERROR)
        }
    }

    /** Extracts the home screen from this APK and puts it on the bike. */
    private suspend fun putHomeOnBike(bike: Kadb): Boolean {
        val apk = File(getApplication<Application>().cacheDir, HomeApp.ASSET)
        getApplication<Application>().assets.open(HomeApp.ASSET).use { input ->
            apk.outputStream().use { output -> input.copyTo(output) }
        }
        // Always sent: the copy on the bike should match the copy in this build. A bike set
        // up before the key changed holds a copy Android will not update, so that one is
        // removed first.
        adb.installReplacingKey(bike, apk, HomeApp.PACKAGE)
        if (!adb.isInstalled(bike, HomeApp.PACKAGE)) return false
        // The home screen is the one place on the bike that can install an app, so it is
        // allowed to. Granted here because the bike offers no way to grant it there.
        runCatching { adb.grantHomeInstalls(bike) }
        ui = ui.copy(
            bikeInfo = ui.bikeInfo?.let { info ->
                info.copy(installed = info.installed + HomeApp.PACKAGE)
            },
            bikeVersions = readVersions(bike),
        )
        return true
    }

    /**
     * Sends the home screen because the rider asked for it, whatever the bike already
     * starts into. A second tap hands Home over, because a launcher that is installed but
     * not Home does nothing for a bike that boots into something else.
     */
    fun sendHomeApp() {
        if (ui.homeBusy || ui.install.running) return
        if (!ui.connected) {
            ui = ui.copy(error = "Connect to the bike first.")
            return
        }
        viewModelScope.launch {
            ui = ui.copy(homeBusy = true, homeSendMessage = null)
            try {
                val bike = ensureClient()
                if (!putHomeOnBike(bike)) {
                    ui = ui.copy(
                        homeBusy = false,
                        homeSendMessage = "The bike did not take ${HomeApp.LABEL}, so nothing changed."
                    )
                    return@launch
                }
                prefs.rememberInstalled(HomeApp.PACKAGE, HomeApp.LABEL)

                // Read fresh: an install that replaced an old copy can leave the bike's
                // Home pointing at nothing, and the copy in ui is from before the send.
                val currentHome = runCatching { adb.homeActivity(bike) }.getOrNull()?.substringBefore('/')
                if (currentHome == HomeApp.PACKAGE) {
                    ui = ui.copy(
                        homeBusy = false,
                        homeSendMessage = "${HomeApp.LABEL} ${ui.bundledVersions[HomeApp.PACKAGE] ?: ""} " +
                            "is on the bike and already its home screen."
                    )
                    return@launch
                }

                makeHome(bike, HomeApp.PACKAGE, HomeApp.LABEL, HomeApp.ACTIVITY)
                ui = ui.copy(
                    homeBusy = false,
                    homeSendMessage = if (ui.homeSetTo != null) {
                        "${HomeApp.LABEL} is the bike's home screen now. Press Home on the bike to see it."
                    } else {
                        "${HomeApp.LABEL} is on the bike, but Android would not hand Home over, " +
                            "so open it from the bike's own app list to try it."
                    }
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(homeBusy = false, homeSendMessage = humanError(error))
            }
        }
    }

    /** Extracts PeloBreak Ride from this APK and puts it on the bike. */
    private suspend fun putRideOnBike(bike: Kadb): Boolean {
        val apk = File(getApplication<Application>().cacheDir, RideApp.ASSET)
        getApplication<Application>().assets.open(RideApp.ASSET).use { input ->
            apk.outputStream().use { output -> input.copyTo(output) }
        }
        // Always sent: the copy on the bike should match the copy in this build, and a bike
        // that never had it gets it the same way. A bike set up before the key changed holds
        // a copy Android will not update, so that one is removed first.
        adb.installReplacingKey(bike, apk, RideApp.PACKAGE)
        if (!adb.isInstalled(bike, RideApp.PACKAGE)) return false
        prefs.rememberInstalled(RideApp.PACKAGE, RideApp.LABEL)
        ui = ui.copy(
            bikeInfo = ui.bikeInfo?.let { info ->
                info.copy(installed = info.installed + RideApp.PACKAGE)
            },
            bikeVersions = readVersions(bike),
        )
        return true
    }

    /** Sends the class app because the rider asked for it. It does not touch the home screen. */
    fun sendRideApp() {
        if (ui.rideBusy || ui.install.running) return
        if (!ui.connected) {
            ui = ui.copy(error = "Connect to the bike first.")
            return
        }
        viewModelScope.launch {
            ui = ui.copy(rideBusy = true, rideSendMessage = null)
            try {
                val bike = ensureClient()
                val sent = putRideOnBike(bike)
                ui = ui.copy(
                    rideBusy = false,
                    rideSendMessage = if (sent) {
                        "${RideApp.LABEL} ${ui.bundledVersions[RideApp.PACKAGE] ?: ""} is on the bike. " +
                            "Open it from the bike's app list, or from the tile on PeloBreak Home."
                    } else {
                        "The bike did not take ${RideApp.LABEL}, so nothing changed."
                    }
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(rideBusy = false, rideSendMessage = humanError(error))
            }
        }
    }

    /**
     * Hands the bike's Home to a launcher, opens it, and remembers who had Home before so
     * Undo can put the bike back. A launcher that was only installed draws an empty page
     * on a bike — no wallpaper of its own, nothing on the workspace — which reads as a
     * black screen rather than as a home screen.
     */
    private suspend fun makeHome(
        bike: Kadb,
        packageId: String,
        label: String,
        fallbackActivity: String
    ) {
        val before = runCatching { adb.homeActivity(bike) }.getOrNull()

        if (before?.substringBefore('/') != packageId) {
            // Written once: a second run must not record the launcher this run replaces
            // as if it were the bike's own Home.
            if (prefs.homeBefore == null && !before.isNullOrBlank() && before != "Unknown") {
                prefs.homeBefore = before
            }
            val component = runCatching { adb.homeComponentFor(bike, packageId) }.getOrNull()
                ?: "$packageId/$fallbackActivity"
            val switched = runCatching { adb.setHome(bike, component) }.getOrDefault(false)
            if (!switched) {
                log(
                    "$label is on the bike, but Android would not hand Home over, so the bike still starts where it did.",
                    HomeApp.PACKAGE,
                    EventLevel.ERROR
                )
                return
            }
            log("$label is the bike's home screen now.", HomeApp.PACKAGE, EventLevel.OK)
        }

        // Open it, so the rider sees the launcher rather than wondering whether it worked.
        runCatching { adb.launch(bike, packageId) }
        val live = runCatching { adb.homeActivity(bike) }.getOrNull()
        ui = ui.copy(
            homeSetTo = label,
            bikeInfo = if (live != null) ui.bikeInfo?.copy(homeApp = live) else ui.bikeInfo
        )
    }

    private fun isPelotonSystem(packageId: String): Boolean =
        UPDATERS.any { it.packageId.equals(packageId, ignoreCase = true) } ||
            PELOTON_CORE.any { it.packageId.equals(packageId, ignoreCase = true) }

    fun launchOpenRide() {
        viewModelScope.launch {
            try {
                val client = ensureClient()
                val ok = adb.launch(client, "dev.digitalducktape.openride.real")
                ui = ui.copy(
                    launchMessage = if (ok) {
                        "OpenRide is opening on the bike."
                    } else {
                        "The bike did not answer. Wake the screen and try again."
                    }
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                ui = ui.copy(launchMessage = humanError(error))
            }
        }
    }

    /**
     * Bikes sleep and Wi-Fi drops, so a session that worked a minute ago may already be
     * gone. Re-open it from the saved bike rather than sending the rider back to Connect.
     */
    private suspend fun ensureClient(): Kadb {
        val existing = kadb
        if (existing != null && alive(existing)) return existing

        runCatching { existing?.close() }
        kadb = null

        val saved = ui.savedBike
            ?: throw IOException("Connect to the bike once from the Connect screen first.")

        ui = ui.copy(busy = "Reconnecting", notice = "Reconnecting to ${saved.model}…")
        val client = adb.connect(saved.host, saved.port)
        kadb = client
        ui = ui.copy(notice = "Reconnected to ${saved.model}.")
        return client
    }

    private suspend fun alive(client: Kadb): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val response = client.shell("echo pelobreak-alive")
            response.exitCode == 0 && response.output.contains("pelobreak-alive")
        }.getOrDefault(false)
    }

    /**
     * Identifies each newly found address in parallel, so a phone or TV with debugging on
     * can be dropped instead of offered as a bike.
     */
    private suspend fun probeNew() = probeMutex.withLock {
        val targets = ui.endpoints
            .filter { it.kind == EndpointKind.CONNECT }
            .filter { "${it.host}:${it.port}" !in probed }
        if (targets.isEmpty()) return@withLock
        targets.forEach { probed.add("${it.host}:${it.port}") }

        val gate = Semaphore(4)
        coroutineScope {
            targets.forEach { endpoint ->
                launch(Dispatchers.IO) {
                    gate.withPermit {
                        val probe = adb.probe(endpoint.host, endpoint.port)
                        withContext(Dispatchers.Main) {
                            ui = ui.copy(
                                endpoints = ui.endpoints.map { existing ->
                                    if (existing.host == endpoint.host && existing.port == endpoint.port) {
                                        existing.copy(
                                            model = probe?.model?.takeIf { it.isNotBlank() },
                                            peloton = probe?.looksPeloton
                                        )
                                    } else {
                                        existing
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun log(message: String, appId: String?, level: EventLevel = EventLevel.INFO) {
        val events = (ui.install.events + InstallEvent(message, level, appId)).takeLast(120)
        ui = ui.copy(install = ui.install.copy(events = events))
    }

    /**
     * Listens on this Wi-Fi for as long as the Connect screen is open. A bike advertises a
     * connect service all the time, and a pairing service only while its pairing dialog is
     * open — which is exactly the moment the rider needs the port filled in.
     */
    private fun startDiscovery() {
        if (mdnsJob != null) return
        val discovery = runCatching { KadbMdnsAndroid(getApplication()) }.getOrNull() ?: return
        mdns = discovery
        runCatching { discovery.start() }
        mdnsJob = viewModelScope.launch {
            discovery.state.collect { state ->
                val paired = state.connectDevices.map {
                    Endpoint(it.name.ifBlank { "Android device" }, it.host, it.port, EndpointKind.CONNECT)
                }
                val pairing = state.pairDevices.map {
                    Endpoint(it.name.ifBlank { "Android device" }, it.host, it.port, EndpointKind.PAIRING)
                }
                (paired + pairing).map { it.host }.distinct().forEach(::checkClassicPort)
                val before = ui.endpoints
                val all = (before + paired + pairing).distinctBy { it.host to it.port }
                val pairingPort = ui.pairingPort.ifBlank {
                    pairing.firstOrNull()?.port?.toString().orEmpty()
                }
                val host = if (ui.host.isBlank()) pairing.firstOrNull()?.host.orEmpty() else ui.host
                ui = ui.copy(
                    endpoints = all,
                    pairingPort = pairingPort,
                    host = host,
                    notice = when {
                        all.size <= before.size || all.isEmpty() -> ui.notice
                        ui.needsCode && pairingPort.isNotBlank() ->
                            "Found the bike's pairing address. Type the six digits shown on its screen."
                        else -> null
                    }
                )
                viewModelScope.launch { probeNew() }
            }
        }
    }

    /**
     * Android 11+ answers a key the bike no longer knows with a certificate refusal, and
     * the only way back in is the six-digit code. Start listening right away rather than
     * sending the rider off to rescan: the pairing address appears by itself as soon as
     * the dialog opens on the bike.
     */
    private fun expectPairingCode() {
        startDiscovery()
        ui = ui.copy(
            needsCode = true,
            code = "",
            notice = "On the bike, open Wireless debugging → “Pair device with pairing code”. PeloBreak is listening and fills in the address by itself."
        )
    }

    /**
     * One bike can answer on several ports: the plain network-debugging port, the one the
     * rider typed or tapped, and the one discovery advertises. Only the plain one never
     * asks for a code — Android just puts an “Allow debugging?” box on the bike — so it
     * goes first, ahead of whatever was tapped, and it still works after the encrypted
     * port has forgotten this phone.
     */
    private suspend fun connectFirstWorking(host: String, preferred: List<Int>) {
        val advertised = ui.endpoints
            .filter { it.host == host && it.kind == EndpointKind.CONNECT }
            .map { it.port }
        val candidates = (listOf(CLASSIC_PORT) + preferred + advertised).distinct()
        var last: Throwable? = null
        for (port in candidates) {
            // A closed plain port is not worth waiting on, so probe it first — but when
            // the rider tapped that very row, their choice is tried regardless.
            if (port == CLASSIC_PORT && port !in preferred &&
                candidates.size > 1 && !NetworkScanner.classicPortOpen(host)
            ) {
                continue
            }
            try {
                connectInternal(host, port)
                return
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                last = error
                ui = ui.copy(busy = null)
            }
            delay(400)
        }
        throw last ?: IOException("The bike did not answer. Check the IP and port, and that Wireless debugging is still on.")
    }

    /**
     * Checks whether this address also answers on the plain debugging port, once per
     * address. That route is the one that needs no code, so it belongs at the top of the
     * list even when the sweep missed it.
     */
    private fun checkClassicPort(host: String) {
        if (!classicChecked.add(host)) return
        viewModelScope.launch {
            if (!NetworkScanner.classicPortOpen(host)) return@launch
            if (ui.endpoints.any { it.host == host && it.port == CLASSIC_PORT }) return@launch
            val endpoint = Endpoint(
                "ADB on $CLASSIC_PORT",
                host,
                CLASSIC_PORT,
                EndpointKind.CONNECT,
                classic = true
            )
            ui = ui.copy(endpoints = (ui.endpoints + endpoint).distinctBy { it.host to it.port })
            probeNew()
        }
    }

    private fun stopMdnsOnly() {
        mdnsJob?.cancel()
        mdnsJob = null
        runCatching { mdns?.stop() }
        mdns = null
    }

    private fun stopDiscovery() {
        stopMdnsOnly()
        scanJob?.cancel()
        scanJob = null
        ui = ui.copy(scanning = false)
    }

    /** A failed connection that a pairing code would fix, rather than a wrong address. */
    private fun looksLikePairingProblem(error: Throwable): Boolean {
        val message = (error.message ?: "") + " " + error.javaClass.simpleName
        return listOf("auth", "pair", "tls", "ssl", "certificate", "unauthorized", "key").any {
            message.contains(it, ignoreCase = true)
        }
    }

    /**
     * Android 11+ runs wireless debugging inside TLS, so a key the bike no longer knows
     * arrives as a certificate alert rather than an "unauthorized" reply.
     */
    private fun looksLikeTlsRefusal(message: String): Boolean =
        message.contains("certificate_unknown", true) ||
            message.contains("certificate verify", true) ||
            message.contains("ssl", true) ||
            message.contains("tls", true)

    private fun humanError(error: Throwable): String {
        val message = error.message ?: error.javaClass.simpleName
        return when {
            looksLikeTlsRefusal(message) ->
                "The bike no longer trusts this phone on its encrypted debugging port, and Android forgets a debugging authorisation after a week without use. PeloBreak has already tried the bike's plain debugging port, which never asks for a code, so that route is off on this bike. On the bike, open Wireless debugging → “Pair device with pairing code” — PeloBreak is already listening and fills in the address, so all that is left is the six digits. If the bike offers an “Allow debugging?” prompt instead, tap Allow. For a code-free connection every time, switch Wi-Fi debugging on once through the USB port (the cable step writes the plain port, which survives reboots on most bikes)."
            message.contains("authoriz", true) || message.contains("auth", true) ->
                "The bike has not authorised this phone. Look at the bike screen and tap Allow, then try again."
            message.contains("timeout", true) || message.contains("timed out", true) ->
                "The bike did not answer in time. Keep the screen awake, check the same Wi-Fi, and try again."
            message.contains("pair", true) ->
                "Pairing failed. The six-digit code expires quickly. Open the pairing dialog again and retype it."
            message.contains("connect", true) ->
                "Could not reach the bike. Check the IP and port, and that Wireless debugging is still on."
            else -> message
        }
    }

    /** The bike holds a copy signed by someone else — an uninstall, not a retry, is the fix. */
    private fun isSignatureMismatch(error: Throwable): Boolean {
        val text = (error.message ?: "") + " " + error.javaClass.simpleName
        return listOf(
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
            "INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES",
            "signatures do not match",
            "signature mismatch",
            "keys mismatch"
        ).any { text.contains(it, ignoreCase = true) }
    }

    /**
     * OpenPelo's setup turns “Verify apps over USB” off before installing, because on some
     * bikes that verifier refuses every sideload. The read-back decides whether this bike
     * actually allowed it, and the value it had before is kept so Undo can put it back.
     */
    private suspend fun turnOffVerifier(bike: Kadb) {
        runCatching { adb.allowAdbInstalls(bike) }.getOrNull()?.let { verifier ->
            when {
                verifier.changed -> {
                    // "null" is Android's word for unset, and Restore puts it back that way.
                    if (verifier.before.isNotBlank()) {
                        prefs.verifierBefore = verifier.before
                    }
                    log("Signature checks for cable installs are off.", null, EventLevel.OK)
                }
                verifier.off ->
                    log("Signature checks for cable installs were already off.", null)
                else -> log(
                    "The bike would not turn “Verify apps over USB” off, so a build it has already checked may still be refused.",
                    null,
                    EventLevel.ERROR
                )
            }
        }
    }

    /**
     * The verifier is the bike's setting, not PeloBreak's. Leaving it off after the batch
     * is a security change nobody agreed to, so it goes back as soon as the installs are
     * done — whether they finished or stopped partway. The journal keeps it only when the
     * bike refuses to put it back, and Undo tries again then.
     */
    private suspend fun putVerifierBack(bike: Kadb) {
        val before = prefs.verifierBefore ?: return
        val restored = runCatching { adb.restoreVerifier(bike, before) }.getOrDefault(false)
        if (restored) {
            prefs.verifierBefore = null
            log("Signature checks for cable installs are back on, as the bike had them.", null, EventLevel.OK)
        } else {
            log(
                "The bike would not put “Verify apps over USB” back on its own. Undo still tries.",
                null,
                EventLevel.ERROR
            )
        }
    }

    /**
     * One .apk the rider picked from this phone, with no catalogue behind it. It goes
     * through the same steps as a catalogue install — verifier off, the package written
     * to the journal so Undo removes it — and it reads the file's own version and minimum
     * Android first, so a bike too old for it is told plainly instead of failing in the
     * middle of a transfer.
     */
    fun sendOwnApk(uri: Uri) {
        if (ui.install.running) return
        if (ui.savedBike == null && kadb == null) {
            ui = ui.copy(error = "Connect to the bike once before sending an app.")
            return
        }
        ui = ui.copy(
            screen = Screen.INSTALL,
            error = null,
            install = InstallUi(running = true, stage = "Reading the file…", ownApk = true)
        )
        viewModelScope.launch {
            val application = getApplication<Application>()
            var fileName = "app.apk"
            try {
                val file = withContext(Dispatchers.IO) {
                    val size = application.contentResolver.query(uri, null, null, null, null)
                        ?.use { cursor ->
                            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            cursor.moveToFirst()
                            if (index >= 0) cursor.getString(index) else null
                        }
                    if (!size.isNullOrBlank()) fileName = size
                    val target = File(application.cacheDir, "own-${System.currentTimeMillis()}.apk")
                    val input = application.contentResolver.openInputStream(uri)
                        ?: throw IOException("This phone would not open that file.")
                    input.use { source ->
                        target.outputStream().use { sink -> source.copyTo(sink) }
                    }
                    target
                }
                val label = fileName.removeSuffix(".apk")
                val archive = withContext(Dispatchers.IO) {
                    application.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                }
                val packageId = archive?.packageName
                val version = archive?.versionName
                @Suppress("DEPRECATION")
                val needsSdk = archive?.applicationInfo?.minSdkVersion ?: 0

                log("$fileName was picked on this phone, not from PeloBreak's list.", null)
                if (packageId == null) {
                    log(
                        "Android cannot read a package name out of this file, so the bike may refuse it.",
                        null,
                        EventLevel.ERROR
                    )
                } else {
                    log("It calls its package $packageId, version ${version ?: "unstated"}.", null)
                }
                if (needsSdk > 0) {
                    log("It asks for Android API $needsSdk or newer.", null)
                }

                // Asked before anything is transferred: a file built for a newer Android
                // than the bike runs is refused whatever the connection does.
                val bikeSdk = ui.bikeInfo?.sdk ?: 0
                if (needsSdk > 0 && bikeSdk in 1 until needsSdk) {
                    val bikeAndroid = ui.bikeInfo?.androidVersion ?: "an older Android"
                    throw IOException(
                        "$label is built for Android API $needsSdk and newer, and this bike runs Android " +
                            "$bikeAndroid (API $bikeSdk). Nothing was sent, because the bike would refuse it."
                    )
                }

                val bike = ensureClient()
                turnOffVerifier(bike)
                ui = ui.copy(install = ui.install.copy(stage = "Sending $label to the bike…"))
                log("Sending $label to the bike…", null)
                adb.install(bike, file)
                if (packageId != null && !adb.isInstalled(bike, packageId)) {
                    throw IOException(
                        "$label was sent, but Android does not list $packageId, so the bike refused it."
                    )
                }
                // In the journal, so Undo takes this app off the bike with everything else.
                if (packageId != null) prefs.rememberInstalled(packageId, label)
                log("$label installed.", null, EventLevel.OK)
                runCatching { putVerifierBack(bike) }
                ui = ui.copy(
                    installedApps = listOf(label),
                    bikeVersions = if (packageId == null || version == null) ui.bikeVersions
                    else ui.bikeVersions + (packageId to version),
                    install = ui.install.copy(
                        running = false,
                        done = true,
                        progress = 1f,
                        stage = "$label installed"
                    )
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                runCatching { kadb?.let { putVerifierBack(it) } }
                val message = humanInstallError(error)
                log(message, null, EventLevel.ERROR)
                ui = ui.copy(
                    install = ui.install.copy(running = false, stage = "Stopped", error = message)
                )
            }
        }
    }

    /**
     * The whole run as plain text: what the bike says it is, what was ticked, what the
     * catalogue offered, what the bike reported back, and every line of the transfer log.
     * This is the one thing that makes a failure on someone else's bike readable.
     */
    fun buildRunReport(): String = buildString {
        appendLine("PeloBreak ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        val info = ui.bikeInfo
        if (info == null) {
            appendLine("Bike: not connected")
        } else {
            appendLine(
                "Bike: ${info.model} · Android ${info.androidVersion} (API ${info.sdk}) · build ${info.build}"
            )
            appendLine("Home app: ${info.homeApp}")
            appendLine(
                "Update services found: " +
                    (info.updatersPresent.joinToString { it.packageId }.ifBlank { "none" })
            )
        }
        appendLine(
            "Connection: " + if (ui.host.isBlank()) "unknown" else "${ui.host}:${ui.port}"
        )
        if (ui.catalog.isNotEmpty()) {
            appendLine(
                "Offered: " + ui.catalog.joinToString { "${it.app.name} ${it.version}" }
            )
        }
        if (ui.bikeVersions.isNotEmpty()) {
            appendLine(
                "Bike reported: " +
                    ui.bikeVersions.entries.joinToString { (packageId, version) ->
                        "$packageId=$version"
                    }
            )
        }
        if (ui.selected.isNotEmpty()) appendLine("Ticked: ${ui.selected.joinToString()}")
        appendLine("Stage: ${ui.install.stage.ifBlank { "none" }}")
        ui.install.error?.let { appendLine("Install says: $it") }
        ui.error?.let { appendLine("Screen says: $it") }
        appendLine()
        appendLine("Transfer log:")
        if (ui.install.events.isEmpty()) {
            appendLine("(nothing yet)")
        } else {
            ui.install.events.forEach { event ->
                val mark = when (event.level) {
                    EventLevel.OK -> "ok  "
                    EventLevel.ERROR -> "err "
                    EventLevel.INFO -> "    "
                }
                appendLine(mark + event.message)
            }
        }
    }

    /**
     * `pm path` on the bike proves a package landed, not that it is the build this
     * catalogue meant. The file is checked before it is sent: right package name, and
     * the signing certificate the app's author publishes with. A redirected download or
     * a swapped file stops here instead of on the bike.
     */
    private fun verifyDownload(resolved: ResolvedApp, apk: File) {
        val app = resolved.app
        val signer = ApkIdentity.read(getApplication(), apk)
            ?: throw IOException("${app.name} downloaded, but Android cannot read it as an app.")
        val wanted = app.packageId
        if (wanted != null && signer.packageId != wanted) {
            throw IOException(
                "What downloaded calls itself ${signer.packageId}, not $wanted, so nothing was sent."
            )
        }
        val pinned = app.certSha256
        if (pinned != null && !signer.sha256.equals(pinned, ignoreCase = true)) {
            throw IOException(
                "${app.name} downloaded signed by a different key than the one PeloBreak " +
                    "expects, so nothing was sent. That is what a swapped file looks like."
            )
        }
    }

    private fun humanInstallError(error: Throwable): String {
        val message = error.message ?: error.javaClass.simpleName
        return when {
            isSignatureMismatch(error) ->
                "Android will not replace an app that is already on the bike from another source, because the signing keys differ. Removing the old copy is the way past it — and it takes that app's own data, profiles and history with it."
            message.contains("INSTALL_FAILED_VERIFICATION_FAILURE", true) ||
                message.contains("verification fail", true) ->
                "The bike's package verifier refused this install. PeloBreak asks the bike to turn “Verify apps over USB” off before a batch; when the firmware will not allow that, a fixed verifier can keep refusing every build."
            message.contains("DELETE_FAILED_INTERNAL_ERROR", true) ->
                "Android would not remove the old copy. A broken or system-installed package can do that, and in the reported cases only a factory reset got past it."
            message.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE", true) ->
                "The bike is out of storage. Remove an app and try again."
            message.contains("INSTALL_FAILED_NO_MATCHING_ABIS", true) ->
                "This build does not match the bike's processor."
            message.contains("INSTALL_FAILED_OLDER_SDK", true) ->
                "This app needs a newer Android version than the bike has."
            else -> message
        }
    }

    override fun onCleared() {
        stopDiscovery()
        stopUsbReceiver()
        installAnswer?.let { runCatching { getApplication<Application>().unregisterReceiver(it) } }
        installAnswer = null
        runCatching { kadb?.close() }
        kadb = null
        super.onCleared()
    }
}

private const val ACTION_USB_PERMISSION = "app.pelobreak.USB_PERMISSION"

/** The plain adb port: an on-bike Allow tap, never a pairing code. */
private const val CLASSIC_PORT = 5555

/** The bike stopped answering, so the rest of the batch cannot run either. */
private class InstallAborted(cause: Throwable) :
    IOException(cause.message ?: "The bike stopped answering.", cause)
