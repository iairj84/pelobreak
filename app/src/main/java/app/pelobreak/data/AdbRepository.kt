package app.pelobreak.data

import com.flyfishxu.kadb.Kadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class AdbRepository {

    suspend fun pair(host: String, port: Int, code: String) = withContext(Dispatchers.IO) {
        Kadb.pair(host, port, code)
    }

    suspend fun connect(host: String, port: Int): Kadb = withContext(Dispatchers.IO) {
        val kadb = Kadb.create(
            host = host,
            port = port,
            connectTimeout = 15_000,
            socketTimeout = 30_000
        )
        try {
            val hello = kadb.shell("echo pelobreak-ready")
            if (hello.exitCode != 0 || !hello.output.contains("pelobreak-ready")) {
                throw IOException("The bike answered, but did not accept this phone.")
            }
            kadb
        } catch (error: Throwable) {
            runCatching { kadb.close() }
            throw error
        }
    }

    /**
     * Asks whatever is behind an adb port who it is. Null means it answered nothing —
     * usually because this phone has not been approved on that device yet, which is not
     * the same answer as "not a Peloton".
     */
    suspend fun probe(host: String, port: Int): DeviceProbe? = withContext(Dispatchers.IO) {
        runCatching {
            val client = Kadb.create(
                host = host,
                port = port,
                connectTimeout = 3_000,
                socketTimeout = 5_000
            )
            try {
                fun prop(name: String): String = client.shell("getprop $name").output.trim()
                val probe = DeviceProbe(
                    model = prop("ro.product.model"),
                    manufacturer = "${prop("ro.product.manufacturer")} ${prop("ro.product.brand")}".trim(),
                    fingerprint = prop("ro.build.fingerprint")
                )
                if (probe.model.isBlank() && probe.fingerprint.isBlank()) null else probe
            } finally {
                runCatching { client.close() }
            }
        }.getOrNull()
    }

    suspend fun inspect(kadb: Kadb, serial: String): BikeInfo = withContext(Dispatchers.IO) {
        fun prop(name: String): String = kadb.shell("getprop $name").output.trim()

        val model = prop("ro.product.model").ifBlank { "Peloton" }
        val android = prop("ro.build.version.release").ifBlank { "Unknown" }
        val sdk = prop("ro.build.version.sdk").toIntOrNull() ?: 0
        val build = prop("ro.build.display.id").ifBlank { "Unknown build" }

        val packages = kadb.shell("pm list packages").output
            .lineSequence()
            .map { it.trim().removePrefix("package:") }
            .filter { it.isNotBlank() }
            .toSet()

        // `pm list packages` includes switched-off packages, so on its own it says
        // nothing about whether Peloton's app or its updaters are running.
        val disabled = kadb.shell("pm list packages -d").output
            .lineSequence()
            .map { it.trim().removePrefix("package:") }
            .filter { it.isNotBlank() }
            .toSet()

        val homeApp = kadb.shell(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
        ).output.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.contains("/") }
            ?: "Unknown"

        val dfLine = kadb.shell("df -k /data").output.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.startsWith("/") }

        val parts = dfLine?.split(Regex("\\s+")) ?: emptyList()
        val total = parts.getOrNull(1)?.toLongOrNull()?.let { it / 1024.0 / 1024.0 }
        val used = parts.getOrNull(2)?.toLongOrNull()?.let { it / 1024.0 / 1024.0 }

        BikeInfo(
            model = model,
            androidVersion = android,
            sdk = sdk,
            build = build,
            homeApp = homeApp,
            storageUsedGb = used?.let { Math.round(it * 10) / 10.0 },
            storageTotalGb = total?.let { Math.round(it * 10) / 10.0 },
            installed = packages,
            serial = serial,
            disabled = disabled
        )
    }

    /**
     * Asks the bike to keep its plain debugging port across a reboot.
     *
     * adbd reads `persist.adb.tcp.port` when it starts, so this changes nothing in the
     * current session — and a refused `setprop` can still exit 0 with nothing printed.
     * Reading the property back is the only answer that means anything.
     */
    suspend fun keepPlainPort(kadb: Kadb, port: Int): PlainPortResult = withContext(Dispatchers.IO) {
        val write = runCatching { kadb.shell("setprop persist.adb.tcp.port $port") }
        val said = write.getOrNull()?.output?.trim().orEmpty()
        val saved = runCatching { kadb.shell("getprop persist.adb.tcp.port").output.trim() }
            .getOrDefault("")

        when {
            saved == port.toString() -> PlainPortResult(true)
            said.isNotBlank() -> PlainPortResult(false, said.lineSequence().first().trim())
            write.isFailure -> PlainPortResult(
                false,
                write.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "the write did not go through"
            )
            saved.isBlank() -> PlainPortResult(false, "it reports no value for persist.adb.tcp.port")
            else -> PlainPortResult(false, "it still reads $saved")
        }
    }

    /**
     * The port the bike will listen on after its next boot. Blank means it keeps none,
     * which is the state that makes a bike want a code — or the cable — every restart.
     */
    suspend fun plainPortProperty(kadb: Kadb): String = withContext(Dispatchers.IO) {
        runCatching { kadb.shell("getprop persist.adb.tcp.port").output.trim() }.getOrDefault("")
    }

    /**
     * Takes the plain port back off the bike: the property that makes it listen after
     * every boot is cleared, and the running adbd is told to stop listening too. A bike
     * left answering on 5555 after PeloBreak is gone is the worst outcome here, so the
     * property is read back rather than assumed.
     *
     * Clearing `service.adb.tcp.port` restarts adbd, which drops this connection. It is
     * the last thing sent, and the answer comes from the property that survives, so a
     * dropped link is not read as a refusal.
     */
    suspend fun clearPlainPort(kadb: Kadb): PlainPortResult = withContext(Dispatchers.IO) {
        val write = runCatching { kadb.shell("setprop persist.adb.tcp.port \"\"") }
        val saved = runCatching { kadb.shell("getprop persist.adb.tcp.port").output.trim() }
            .getOrDefault("")

        if (saved.isNotBlank()) {
            return@withContext PlainPortResult(
                false,
                write.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "it still reads $saved"
            )
        }

        runCatching { kadb.shell("setprop service.adb.tcp.port \"\"") }
        PlainPortResult(true, "it keeps no plain port, and the running one was told to stop")
    }

    /**
     * Turns “Verify apps over USB” off before a batch, the way OpenPelo's setup does.
     * On some bikes that verifier refuses every sideload ("keys mismatch, install
     * denied"), and the toggle can be locked, so the read-back is the real answer.
     */
    suspend fun allowAdbInstalls(kadb: Kadb): VerifierResult = withContext(Dispatchers.IO) {
        val before = runCatching {
            kadb.shell("settings get global verifier_verify_adb_installs").output.trim()
        }.getOrDefault("")

        if (before == "0") return@withContext VerifierResult(off = true, before = before)

        val write = runCatching { kadb.shell("settings put global verifier_verify_adb_installs 0") }
        val after = runCatching {
            kadb.shell("settings get global verifier_verify_adb_installs").output.trim()
        }.getOrDefault("")

        VerifierResult(
            off = after == "0",
            before = before,
            changed = after == "0",
            detail = write.getOrNull()?.output?.trim().orEmpty()
        )
    }

    /** Puts the bike's verifier setting back, so Restore leaves nothing behind. */
    suspend fun restoreVerifier(kadb: Kadb, before: String): Boolean = withContext(Dispatchers.IO) {
        val unset = before.isBlank() || before == "null"
        kadb.shell(
            if (unset) {
                "settings delete global verifier_verify_adb_installs"
            } else {
                "settings put global verifier_verify_adb_installs $before"
            }
        )
        val now = runCatching {
            kadb.shell("settings get global verifier_verify_adb_installs").output.trim()
        }.getOrDefault("")
        now == if (unset) "null" else before
    }

    suspend fun install(kadb: Kadb, apk: File) = withContext(Dispatchers.IO) {
        kadb.install(apk, "-r", "-g")
    }

    /**
     * Installs an APK, and when Android refuses it because the bike's copy is signed with a
     * different key, removes that copy and installs again.
     *
     * PeloBreak rotated its signing key on 2026-12-08, so a bike set up before then holds
     * builds that Android will not update across keys. The old copy has to go first. Returns
     * true when the old copy had to be removed.
     */
    suspend fun installReplacingKey(kadb: Kadb, apk: File, packageId: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                kadb.install(apk, "-r", "-g")
                false
            } catch (error: Throwable) {
                val text = error.message.orEmpty()
                val keyChanged = text.contains("UPDATE_INCOMPATIBLE", true) ||
                    text.contains("signatures do not match", true)
                if (!keyChanged) throw error
                kadb.uninstall(packageId)
                try {
                    kadb.install(apk, "-r", "-g")
                } catch (second: Throwable) {
                    // The old copy is gone, so say plainly what the bike is left with.
                    throw IllegalStateException(
                        "the old copy was removed, but the new one did not install (${second.message}). " +
                            "Send it again."
                    )
                }
                true
            }
        }

    /** Kadb's install() only throws; it never says whether the package is really there. */
    suspend fun isInstalled(kadb: Kadb, packageId: String): Boolean = withContext(Dispatchers.IO) {
        kadb.shell("pm path $packageId").output.contains("package:")
    }

    /**
     * The version Android reports for packages the bike already holds. Asking costs one
     * shell call per app instead of a whole transfer, and a package that is not there is
     * simply absent from the answer.
     */
    suspend fun installedVersions(kadb: Kadb, packageIds: Collection<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            val versions = mutableMapOf<String, String>()
            for (packageId in packageIds.distinct()) {
                val dump = runCatching { kadb.shell("dumpsys package $packageId").output }
                    .getOrDefault("")
                val name = Regex("""versionName=(\S+)""").find(dump)?.groupValues?.get(1)
                if (!name.isNullOrBlank() && name != "null") versions[packageId] = name
            }
            versions
        }

    /**
     * The packages the bike itself reports as disabled. It is the only record of a setup
     * that still exists after the phone it was made from is gone.
     */
    suspend fun disabledPackages(kadb: Kadb): Set<String> = withContext(Dispatchers.IO) {
        val output = runCatching { kadb.shell("pm list packages -d").output }.getOrDefault("")
        output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    suspend fun grantOverlay(kadb: Kadb) = withContext(Dispatchers.IO) {
        kadb.shell("appops set com.spop.poverlay SYSTEM_ALERT_WINDOW allow")
    }

    /**
     * Lets the bike's home screen install an app itself. Without this Android refuses the
     * install it is asked for, so an OpenRide update would need the phone again. The bike
     * has no settings page for this, and the rider should never need one.
     */
    suspend fun grantHomeInstalls(kadb: Kadb) = withContext(Dispatchers.IO) {
        kadb.shell("appops set ${HomeApp.PACKAGE} REQUEST_INSTALL_PACKAGES allow")
    }

    /**
     * The components the bike lists as answering Home, Peloton's own app aside. A launcher
     * whose activity is disabled (OpenRide ships that way) is not listed by Android, which is
     * why the app's own switch matters.
     */
    suspend fun homeCandidates(kadb: Kadb): List<String> = withContext(Dispatchers.IO) {
        val response = kadb.shell(
            "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
        )
        response.output.lineSequence()
            .map { it.trim() }
            .filter { it.contains("/") && !it.startsWith("No ") }
            .distinct()
            .filter { component ->
                val packageId = component.substringBefore('/')
                PELOTON_CORE.none { it.packageId == packageId }
            }
            .toList()
    }

    suspend fun setHome(kadb: Kadb, component: String): Boolean = withContext(Dispatchers.IO) {
        val response = kadb.shell("cmd package set-home-activity $component")
        val rejected = response.exitCode != 0 ||
            response.output.contains("Error", true) ||
            response.output.contains("Exception", true)
        if (rejected) return@withContext false
        homeActivity(kadb).substringBefore('/') == component.substringBefore('/')
    }

    /**
     * The component that would answer Home for this package. Asking the bike means the
     * activity name cannot go stale when a launcher renames it.
     */
    suspend fun homeComponentFor(kadb: Kadb, packageId: String): String? =
        homeCandidates(kadb).firstOrNull { it.substringBefore('/') == packageId }

    /** Who answers Home right now — the rider may have changed launchers since connecting. */
    suspend fun homeActivity(kadb: Kadb): String = withContext(Dispatchers.IO) {
        kadb.shell(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
        ).output.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.contains("/") }
            ?: "Unknown"
    }

    suspend fun disable(kadb: Kadb, packageId: String): Boolean = withContext(Dispatchers.IO) {
        val response = kadb.shell("pm disable-user --user 0 $packageId")
        response.exitCode == 0 &&
            !response.output.contains("Error", true) &&
            !response.output.contains("Exception", true)
    }

    suspend fun enable(kadb: Kadb, packageId: String): Boolean = withContext(Dispatchers.IO) {
        val response = kadb.shell("pm enable $packageId")
        response.exitCode == 0 &&
            !response.output.contains("Error", true) &&
            !response.output.contains("Exception", true)
    }

    suspend fun uninstall(kadb: Kadb, packageId: String) = withContext(Dispatchers.IO) {
        kadb.uninstall(packageId)
    }

    suspend fun launch(kadb: Kadb, packageId: String): Boolean = withContext(Dispatchers.IO) {
        val response = kadb.shell(
            "monkey -p $packageId -c android.intent.category.LAUNCHER 1"
        )
        response.exitCode == 0 &&
            !response.output.contains("No activities found", true) &&
            !response.output.contains("aborted", true)
    }
}
