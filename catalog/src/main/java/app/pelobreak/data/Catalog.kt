package app.pelobreak.data

/**
 * The one list of what PeloBreak can put on a bike. It is compiled into both the phone app
 * and the bike's home screen, so the card on the bike and the installer on the phone cannot
 * drift apart: an app's name, package, release repository and pinned signing certificate are
 * written once, here.
 */
data class CatalogApp(
    val id: String,
    val name: String,
    val role: String,
    val description: String,
    val packageId: String?,
    // SHA-256 of the signing certificate the author published with, so a downloaded
    // build is checked against the app that was meant, not just against a URL.
    val certSha256: String? = null,
    val core: Boolean = false,
    val hint: String? = null,
    val minSdk: Int = 26,
    val repo: String? = null,
    val assetPattern: String? = null,
    val pinnedUrl: String? = null,
    val pinnedVersion: String? = null,
    // For a pinned URL that always serves the newest build, the version to display
    // is read from this metadata endpoint instead of pinnedVersion.
    val versionApi: String? = null,
    val fallbackUrl: String? = null,
    val fallbackVersion: String? = null
)

data class UpdaterPackage(
    val packageId: String,
    val label: String
)

val APPS = listOf(
    CatalogApp(
        id = "openride",
        name = "OpenRide",
        role = "The ride screen",
        description = "Live cadence, resistance, power and speed, free cycling videos, ride history and games. Can become the bike's home screen.",
        packageId = "dev.digitalducktape.openride.real",
        certSha256 = "4d33b06722ac36b244d17a35eecc341d008f376e2bc4e4662812c409a1bcdd83",
        core = true,
        minSdk = 29,
        hint = "Bike+ and newer tablets",
        repo = "digitalducktape/OpenRide",
        assetPattern = "^openride-real-\\d+\\.apk$",
        fallbackUrl = "https://github.com/digitalducktape/OpenRide/releases/download/v1.3.0/openride-real-10.apk",
        fallbackVersion = "v1.3.0"
    ),
    CatalogApp(
        id = "grupetto",
        name = "Grupetto",
        role = "Metrics over anything",
        description = "A floating overlay with your live numbers, plus a Bluetooth bridge that sends the bike to Zwift, Garmin or Wahoo.",
        packageId = "com.spop.poverlay",
        certSha256 = "61ae87b671ea3f4d8095440d4c826da6dc938e7a90bc8114bea9bb945b53a2bb",
        core = true,
        hint = "Works alongside OpenRide or a video app",
        repo = "doudar/grupetto",
        assetPattern = "^grupetto-.*\\.apk$",
        fallbackUrl = "https://github.com/doudar/grupetto/releases/download/v0.0.63/grupetto-v0.0.63.apk",
        fallbackVersion = "v0.0.63"
    ),
    CatalogApp(
        id = "aurora",
        name = "Aurora Store",
        role = "An app store, later",
        description = "An open-source front end to Google Play. Add apps and updates from the bike without a computer.",
        packageId = "com.aurora.store",
        certSha256 = "5c83c7672b929955dc0a1db89a5e6ae4389e2eae7ec939956041694e5815f532",
        pinnedUrl = "https://f-droid.org/repo/com.aurora.store_71.apk",
        pinnedVersion = "4.7.5",
        // The pinned file is the build PeloBreak shipped with, never a newer one. F-Droid
        // lists what it publishes now, so the phone and the bike can fetch that instead.
        versionApi = "https://f-droid.org/api/v1/packages/com.aurora.store",
        hint = "Optional"
    ),
    CatalogApp(
        id = "newpipe",
        name = "NewPipe",
        role = "YouTube, no account",
        description = "A lightweight YouTube client with no sign-in, no ads and background audio. Good for classes and music.",
        packageId = "org.schabi.newpipe",
        certSha256 = "cb84069bd68116bafae5ee4ee5b08a567aa6d898404e7cb12f9e756df5cf5cab",
        repo = "TeamNewPipe/NewPipe",
        assetPattern = "^NewPipe_v[\\d.]+(?:_apksigner31)?\\.apk$",
        fallbackUrl = "https://github.com/TeamNewPipe/NewPipe/releases/download/v0.29.3/NewPipe_v0.29.3.apk",
        fallbackVersion = "v0.29.3",
        hint = "Optional"
    ),
    CatalogApp(
        id = "square",
        name = "Square",
        role = "Music that keeps playing",
        description = "An open-source YouTube Music client: search, playlists, offline downloads, lyrics and a sleep timer. No account needed to press play, and it opens music shared from other apps.",
        packageId = "dev.lelonio.square",
        certSha256 = "9f3469d5049fa93e6b63effd1ad10a1913c9a65b0f7c9a5f2f770cd8ea27cf0c",
        minSdk = 26,
        hint = "Android 8+",
        repo = "Lelonio/Square",
        // The universal build carries both processor types; the bike app never has to pick.
        assetPattern = "^square-[\\d.]+-universal\\.apk$",
        pinnedVersion = "v2.12.0",
        fallbackUrl = "https://github.com/Lelonio/Square/releases/download/v2.12.0/square-2.12.0-universal.apk"
    ),
    CatalogApp(
        id = "duckduckgo",
        name = "DuckDuckGo",
        role = "A browser with nothing to prove",
        description = "Private search, tabs and bookmarks with tracker blocking. This is the F-Droid build, so it needs no Google services on the bike.",
        packageId = "com.duckduckgo.mobile.android",
        certSha256 = "f0707d021c0bf3e6f8dcc11ba3f5700425d597dca301a31e210556934ebb1b0a",
        minSdk = 28,
        pinnedUrl = "https://f-droid.org/repo/com.duckduckgo.mobile.android_53030000.apk",
        pinnedVersion = "5.303.0",
        versionApi = "https://f-droid.org/api/v1/packages/com.duckduckgo.mobile.android",
        hint = "Android 9+"
    ),
    CatalogApp(
        id = "fdroid",
        name = "F-Droid",
        role = "A store without Google",
        description = "The open-source app store: browse, install and update FOSS apps on the bike with no Google account, no Play Services and no sideloading from this phone.",
        packageId = "org.fdroid.fdroid",
        certSha256 = "43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab",
        minSdk = 24,
        pinnedUrl = "https://f-droid.org/F-Droid.apk",
        // That URL always serves the newest build, so read the version from F-Droid's
        // metadata; the constant is only for when the lookup fails.
        pinnedVersion = "2.0.3",
        versionApi = "https://f-droid.org/api/v1/packages/org.fdroid.fdroid",
        hint = "Android 7+"
    )
)

/**
 * PeloBreak's own class app for the bike's screen.
 *
 * Deliberately not in [APPS]: it is not an app to offer the phone. It is listed here so the
 * bike's home screen can keep it current the same way it keeps OpenRide and the rest current —
 * from our GitHub release, checked against the key this project signs its builds with.
 */
val RIDE_APP = CatalogApp(
    id = "ride",
    name = "PeloBreak Ride",
    role = "Classes on the bike",
    description = "Jack Wallner's class library and ride screen on the bike's own screen: segments and targets as prompts, live cadence, resistance, power and heart rate, music controls, and ride history. The resistance is yours to turn.",
    packageId = "app.pelobreak.ride",
    // Rotated on 2026-12-08: the 0.8.18 key's passphrase was lost. Every earlier copy must
    // be uninstalled before 0.8.19 installs, because Android refuses an update from a new key.
    certSha256 = "4e340e9e78e0be1226cd242c0806c76621f5cc1d005640133a48603ae55627ed",
    minSdk = 26,
    hint = "Bike only",
    repo = "iairj84/pelobreak",
    assetPattern = "^PeloBreak-Ride-.*\\.apk$"
)

/**
 * PeloBreak's own home screen for the bike.
 *
 * Like [RIDE_APP], it is not offered to the phone. It is listed here so the bike's home
 * screen can update itself from our GitHub release, checked against the same pinned key.
 */
val HOME_APP = CatalogApp(
    id = "home",
    name = "PeloBreak Home",
    role = "The bike's home screen",
    description = "The bike's own home screen: a clock, one tile per app, and a card when a newer build of a PeloBreak app is ready.",
    packageId = "app.pelobreak.home",
    certSha256 = "4e340e9e78e0be1226cd242c0806c76621f5cc1d005640133a48603ae55627ed",
    minSdk = 26,
    hint = "Bike only",
    repo = "iairj84/pelobreak",
    assetPattern = "^PeloBreak-Home-.*\\.apk$"
)

val UPDATERS = listOf(
    UpdaterPackage("com.peloton.updater", "Peloton updater"),
    UpdaterPackage("com.onepeloton.OTAService", "OTA service"),
    UpdaterPackage("com.onepeloton.bgupdater", "Background updater"),
    UpdaterPackage("com.onepeloton.fwupdateservice", "Firmware update service")
)

// The stock Peloton app. On most bikes it keeps the sensor stream and draws a
// full-screen overlay, which is why OpenRide and Grupetto read zero until it is off.
val PELOTON_CORE = listOf(
    UpdaterPackage("com.peloton.activity", "Peloton app"),
    UpdaterPackage("com.peloton.main", "Peloton app (older build)")
)

/**
 * Peloton's plugin cleanup, which closes streaming apps on a bike that is not signed in.
 * Switching it off is the documented fix and it is never done by default: on a Tread the
 * speed and incline bar and the Tread Lock indicator go with it.
 */
val STREAMING_PLUGIN = UpdaterPackage("com.onepeloton.systempluginui", "Peloton's app plugin")

/** The apps it is known to close, used only to decide whether the offer is worth showing. */
val STREAMING_APPS = listOf(
    "com.netflix.mediaclient",
    "com.amazon.avod.thirdpartyclient",
    "com.hulu.plus",
    "com.disney.disneyplus"
)

val CORE_IDS = setOf("openride", "grupetto")

fun appById(id: String): CatalogApp? = APPS.firstOrNull { it.id == id }

/**
 * Whether what the bike holds is the build offered, or a newer one.
 *
 * Tags and version names disagree in their words: OpenRide ships v1.3.0 on GitHub and
 * calls itself 1.3.0-real once installed. Comparing the numbers is what recognises the
 * copy already on the bike, where comparing the strings never did and sent it again
 * every time. A name with no numbers at all falls back to the words.
 */
fun alreadyHasVersion(installed: String, offered: String): Boolean {
    val have = versionNumbers(installed)
    val want = versionNumbers(offered)
    if (have.isEmpty() || want.isEmpty()) {
        return installed.trim().removePrefix("v").removePrefix("V") ==
            offered.trim().removePrefix("v").removePrefix("V")
    }
    val width = maxOf(have.size, want.size)
    for (index in 0 until width) {
        val mine = have.getOrNull(index) ?: 0
        val theirs = want.getOrNull(index) ?: 0
        if (mine != theirs) return mine > theirs
    }
    return true
}

/** "v1.3.0", "1.3.0-real" and " 1.3.0 " all read as 1.3.0. */
private fun versionNumbers(text: String): List<Int> {
    val value = Regex("""\d+(?:\.\d+)*""").find(text)?.value ?: return emptyList()
    return value.split('.').mapNotNull { it.toIntOrNull() }
}
