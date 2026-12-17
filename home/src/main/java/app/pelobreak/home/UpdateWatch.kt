package app.pelobreak.home

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.pelobreak.data.APPS
import app.pelobreak.data.HOME_APP
import app.pelobreak.data.RIDE_APP
import app.pelobreak.data.ApkIdentity
import app.pelobreak.data.Fdroid
import app.pelobreak.data.alreadyHasVersion
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** One app from the catalogue, with the parts the bike needs to keep it current. */
class Tracked(
    val name: String,
    val packageId: String,
    /** The signing certificate PeloBreak pinned for this app. A download must match it. */
    val cert: String,
    /** A GitHub release: the newest tag, and the file inside it that fits a bike. */
    val repo: String? = null,
    val asset: Regex? = null,
    /** Or F-Droid's metadata, for the builds PeloBreak sends from a pinned URL. */
    val fdroidApi: String? = null,
    /**
     * Read the version from the file name instead of the release tag. PeloBreak Home has
     * its own version numbers (1.6, 1.7), so a release tag never names its version.
     */
    val versionFromAsset: Boolean = false
)

data class AppUpdate(
    val app: Tracked,
    val version: String,
    val url: String
) {
    /** GitHub tags read "v1.3.0"; a rider should not be shown the v. */
    val shown: String get() = version.removePrefix("v")
}

/**
 * The bike keeping its own apps current.
 *
 * It reads the versions Android already knows for the apps PeloBreak installed, asks each
 * maker what its newest release is, and stops there: nothing is downloaded until the rider
 * taps Install on the card. The check itself is one small JSON request per app and runs at
 * most once every twelve hours, so a bike switched on twice in an afternoon costs nothing
 * the second time.
 */
class UpdateWatch(private val context: Context) {

    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    /**
     * Whether enough time has passed to look again. A fresh bike has never looked, and a
     * bike that has just taken a new build of this app looks at once: otherwise a fix to
     * this check could sit unseen for twelve hours after it arrived.
     */
    fun due(now: Long = System.currentTimeMillis()): Boolean =
        prefs.getInt(KEY_VERSION, 0) != ownVersionCode() ||
            now - prefs.getLong(KEY_CHECKED, 0L) >= INTERVAL

    private fun ownVersionCode(): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(0)

    /**
     * Looks for newer builds of the apps that are actually on the bike. The answer is
     * delivered on the main thread; [onResult]'s second value is false when the bike could
     * not ask anyone at all, which is what lets the caller try again shortly, not tomorrow.
     */
    fun check(onResult: (List<AppUpdate>, Boolean) -> Unit) {
        Thread {
            val installed = installedVersions()
            val found = mutableListOf<AppUpdate>()
            var answered = 0
            for (app in TRACKED) {
                // An app the bike does not have is not an app to offer an update for.
                val have = installed[app.packageId] ?: continue
                val release = newest(app) ?: continue
                answered += 1
                if (alreadyHasVersion(have, release.version)) continue
                found += AppUpdate(app, release.version, release.url)
            }

            val reached = installed.isEmpty() || answered > 0
            Log.i("PeloBreakHome", "Checked ${installed.size} app(s), ${answered} answered, ${found.size} update(s)")
            val now = System.currentTimeMillis()
            prefs.edit()
                .putLong(KEY_CHECKED, if (reached) now else now - INTERVAL + RETRY)
                .putInt(KEY_VERSION, ownVersionCode())
                .apply()

            val visible = found.filterNot(::isSnoozed)
            prefs.edit().putStringSet(KEY_FOUND, visible.map(::storedKey).toSet()).apply()
            main.post { onResult(visible, reached) }
        }.start()
    }

    /** True once the bike holds the build this update was offering. */
    fun isCurrent(update: AppUpdate): Boolean {
        val have = installedVersions()[update.app.packageId] ?: return false
        return alreadyHasVersion(have, update.version)
    }

    /**
     * What the last check found. Twelve hours is a long time to a bike that restarts in
     * the middle of it, and forgetting an offer it had already made would look like the
     * card had never worked.
     */
    fun remembered(): List<AppUpdate> = prefs.getStringSet(KEY_FOUND, emptySet()).orEmpty()
        .mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size != 3) return@mapNotNull null
            val app = TRACKED.firstOrNull { it.packageId == parts[0] } ?: return@mapNotNull null
            AppUpdate(app, parts[1], parts[2])
        }
        .filterNot(::isSnoozed)
        .filterNot(::isCurrent)

    /** "Not now" means not this build: the card stays away until something newer lands. */
    fun snooze(update: AppUpdate) {
        val kept = prefs.getStringSet(KEY_SNOOZED, emptySet()).orEmpty()
        prefs.edit().putStringSet(KEY_SNOOZED, kept + key(update)).apply()
    }

    /**
     * Downloads the build, checks that it really is this app from this author, and hands it
     * to Android's own installer. The bike shows its confirmation screen; [InstallResult] is
     * what hears how it went.
     */
    fun install(update: AppUpdate, onStage: (String) -> Unit, onFailed: (String) -> Unit) {
        Thread {
            fun stage(text: String) = main.post { onStage(text) }

            val apk = try {
                stage("Downloading ${update.app.name}…")
                download(update) { fraction ->
                    stage("Downloading ${update.app.name}… ${(fraction * 100).toInt()}%")
                }
            } catch (_: Throwable) {
                main.post { onFailed("${update.app.name} could not be downloaded from GitHub.") }
                return@Thread
            }

            // GitHub is where a build is fetched from, not who vouches for it: the file has
            // to carry the package name and the signing certificate PeloBreak pinned.
            val refused = trust(update, apk)
            if (refused != null) {
                apk.delete()
                main.post { onFailed(refused) }
                return@Thread
            }

            try {
                stage("Installing ${update.app.name}. Android will ask you to confirm.")
                startSession(update, apk)
            } catch (_: Throwable) {
                main.post {
                    onFailed(
                        "The bike would not start the install, so ${update.app.name} is still " +
                            "the old build. Send PeloBreak Home to the bike again from the phone."
                    )
                }
            }
        }.start()
    }

    /** Why a downloaded file is not the app PeloBreak meant, or null when it is. */
    private fun trust(update: AppUpdate, apk: File): String? {
        val signer = ApkIdentity.read(context, apk)
            ?: return "${update.app.name} was downloaded but Android could not read it, so it was not installed."
        if (signer.packageId != update.app.packageId) {
            return "The download is not ${update.app.name} at all, so it was not installed."
        }
        if (!signer.sha256.equals(update.app.cert, ignoreCase = true)) {
            return "${update.app.name} was downloaded, but it is signed by a different key than " +
                "the one PeloBreak trusts for it, so it was not installed."
        }
        return null
    }

    private fun download(update: AppUpdate, progress: (Float) -> Unit): File {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(directory, "${update.app.packageId}-${update.shown}.apk")
        // A retried install should not download twenty megabytes again.
        if (target.length() > 1_000_000) {
            progress(1f)
            return target
        }

        val temp = File(directory, "${target.name}.part")
        val connection = open(update.url).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${connection.responseCode}")
            }
            val total = connection.contentLengthLong
            var received = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        received += read
                        if (total > 0) {
                            val percent = ((received * 100) / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                progress((received.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                    output.flush()
                }
            }
        } finally {
            connection.disconnect()
        }

        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        progress(1f)
        return target
    }

    /**
     * A session is the only way to install from an app: Android wants a content:// URI and
     * gives the installer its own copy, and this bike answers that intent (it is the file://
     * handling that Peloton removed).
     */
    private fun startSession(update: AppUpdate, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        )
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { output ->
                apk.inputStream().use { input -> input.copyTo(output) }
                session.fsync(output)
            }
            val answer = Intent(context, InstallResult::class.java)
                .putExtra(InstallResult.EXTRA_LABEL, update.app.name)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val callback = PendingIntent.getBroadcast(context, sessionId, answer, flags)
            session.commit(callback.intentSender)
        }
    }

    private class Release(val version: String, val url: String)

    private fun newest(app: Tracked): Release? {
        val repo = app.repo
        val pattern = app.asset
        if (repo != null && pattern != null) return fromGitHub(repo, pattern, app.versionFromAsset)

        // A pinned build has no repository of its own: the store lists every version it
        // publishes, and names the file after the version code.
        val api = app.fdroidApi ?: return null
        val listed = Fdroid.latest(api, app.packageId) ?: return null
        return Release(listed.versionName, listed.url)
    }

    /**
     * The newest release that carries a file for this app.
     *
     * Not simply the newest release: PeloBreak publishes the phone app and the bike app as
     * separate releases, and the newest one is often the phone's, which carries no bike
     * file. Reading only the newest release is why the bike stopped offering PeloBreak Ride
     * the moment a phone release landed.
     */
    private fun fromGitHub(repo: String, pattern: Regex, versionFromAsset: Boolean = false): Release? {
        val connection = open("https://api.github.com/repos/$repo/releases?per_page=30").apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                Log.w("PeloBreakHome", "$repo answered $code")
                return null
            }
            val releases = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            for (index in 0 until releases.length()) {
                val json = releases.optJSONObject(index) ?: continue
                if (json.optBoolean("draft") || json.optBoolean("prerelease")) continue
                val tag = json.optString("tag_name").trim()
                if (tag.isBlank()) continue
                val assets = json.optJSONArray("assets") ?: continue
                for (assetIndex in 0 until assets.length()) {
                    val asset = assets.getJSONObject(assetIndex)
                    val name = asset.optString("name")
                    if (name.contains("apksigner", true) || !pattern.matches(name)) continue
                    val version = if (versionFromAsset) {
                        Regex("""\d+(?:\.\d+)*""").find(name)?.value ?: continue
                    } else {
                        tag
                    }
                    return Release(version, asset.getString("browser_download_url"))
                }
            }
            Log.w("PeloBreakHome", "No release in $repo carries a file for $pattern")
            null
        } catch (error: Throwable) {
            // No Wi-Fi, no answer, rate limited: no update offered, no error on screen. It is
            // written to the log, because a check that never reaches anyone looks exactly
            // like a bike that is up to date.
            Log.w("PeloBreakHome", "Could not read $repo: ${error.message}")
            null
        } finally {
            connection.disconnect()
        }
    }

    /** The versions Android reports for the apps this launcher was sent with. */
    private fun installedVersions(): Map<String, String> {
        val versions = mutableMapOf<String, String>()
        for (app in TRACKED) {
            val info = runCatching {
                context.packageManager.getPackageInfo(app.packageId, 0)
            }.getOrNull() ?: continue
            val name = info.versionName
            if (name.isNullOrBlank() || name == "null") continue
            versions[app.packageId] = name
        }
        return versions
    }

    private fun isSnoozed(update: AppUpdate): Boolean =
        key(update) in prefs.getStringSet(KEY_SNOOZED, emptySet()).orEmpty()

    private fun key(update: AppUpdate): String = "${update.app.packageId}@${update.version}"

    private fun storedKey(update: AppUpdate): String =
        "${update.app.packageId}|${update.version}|${update.url}"

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "PeloBreak-Home")
        }

    private companion object {
        const val INTERVAL = 12L * 60 * 60 * 1000
        const val RETRY = 10L * 60 * 1000
        const val KEY_CHECKED = "checked"
        const val KEY_VERSION = "version"
        const val KEY_SNOOZED = "snoozed"
        const val KEY_FOUND = "found"
    }
}

/**
 * The apps the bike can update by itself, whichever way their maker publishes them: a
 * GitHub release with a predictably named file, or an F-Droid package whose metadata says
 * which version code is current. An app with neither drops out on its own.
 *
 * Read out of the shared catalogue rather than repeated here, so there is one place where
 * an app's package, repository, file name and signing key live.
 */
private val TRACKED: List<Tracked> = (APPS + RIDE_APP + HOME_APP).mapNotNull { app ->
    val packageId = app.packageId ?: return@mapNotNull null
    val cert = app.certSha256 ?: return@mapNotNull null
    val repo = app.repo
    val pattern = app.assetPattern
    val api = app.versionApi
    when {
        repo != null && pattern != null ->
            Tracked(
                app.name, packageId, cert,
                repo = repo, asset = Regex(pattern),
                versionFromAsset = app.id == HOME_APP.id
            )
        api != null -> Tracked(app.name, packageId, cert, fdroidApi = api)
        else -> null
    }
}
