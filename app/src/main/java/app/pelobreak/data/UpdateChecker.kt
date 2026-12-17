package app.pelobreak.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class RemoteRelease(
    val versionName: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

/**
 * Asks GitHub what the newest release is. The answer is one small JSON document — the
 * tag and where its APK lives — so checking costs nothing on a bike-day. The APK is
 * only fetched when the rider actually taps Update.
 */
class UpdateChecker(
    private val repo: String = "iairj84/pelobreak"
) {

    suspend fun latest(): RemoteRelease? = withContext(Dispatchers.IO) {
        // The newest release is often the bike app alone, which carries no phone build. So
        // the list is read and the newest release that does carry one is the answer: a bike
        // release must not hide a phone update, and the phone must not be offered the bike's
        // file. One request either way.
        val connection = (URL("https://api.github.com/repos/$repo/releases?per_page=30").openConnection()
            as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "PeloBreak-Android")
        }
        try {
            if (connection.responseCode !in 200..299) return@withContext null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val releases = JSONArray(body)

            for (index in 0 until releases.length()) {
                val json = releases.optJSONObject(index) ?: continue
                if (json.optBoolean("draft") || json.optBoolean("prerelease")) continue
                val tag = json.optString("tag_name").trim().removePrefix("v")
                if (tag.isBlank()) continue

                val assets = json.optJSONArray("assets") ?: continue
                for (assetIndex in 0 until assets.length()) {
                    val asset = assets.getJSONObject(assetIndex)
                    val name = asset.optString("name")
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    // Some releases carry only the bike apps. This is the phone asking, so
                    // it takes the phone's file and never PeloBreak Ride or Home.
                    if (name.contains("Ride", ignoreCase = true)) continue
                    if (name.contains("Home", ignoreCase = true)) continue
                    return@withContext RemoteRelease(
                        versionName = tag,
                        downloadUrl = asset.getString("browser_download_url"),
                        sizeBytes = asset.optLong("size")
                    )
                }
            }
            null
        } catch (_: Throwable) {
            // Offline, rate-limited or the repository moved: no update offered, no error
            // in the rider's face. The bike flow matters more than this.
            null
        } finally {
            connection.disconnect()
        }
    }

    suspend fun download(url: String, destination: File, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            destination.parentFile?.mkdirs()
            val temp = File(destination.parentFile, destination.name + ".part")

            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 120_000
                setRequestProperty("User-Agent", "PeloBreak-Android")
            }

            try {
                if (connection.responseCode !in 200..299) {
                    throw IOException("Download failed with HTTP ${connection.responseCode}")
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
                                    onProgress((received.toFloat() / total).coerceIn(0f, 1f))
                                }
                            }
                        }
                        output.flush()
                    }
                }
            } finally {
                connection.disconnect()
            }

            if (destination.exists()) destination.delete()
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }
            onProgress(1f)
            destination
        }
}

/**
 * Release tags are plain versions ("0.5.0"), so compare them number by number rather
 * than as strings — "0.10.0" is newer than "0.9.0" even though it sorts first.
 */
fun isNewerVersion(candidate: String, installed: String): Boolean {
    fun segments(value: String): List<Int> = value.trim()
        .removePrefix("v")
        .substringBefore('-')
        .substringBefore('+')
        .split('.')
        .map { it.toIntOrNull() ?: 0 }

    val remote = segments(candidate)
    val local = segments(installed)
    for (index in 0 until maxOf(remote.size, local.size)) {
        val a = remote.getOrElse(index) { 0 }
        val b = local.getOrElse(index) { 0 }
        if (a != b) return a > b
    }
    return false
}
