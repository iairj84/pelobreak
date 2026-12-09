package com.jackwallner.pelojack.workout

import android.content.Context
import com.jackwallner.pelojack.BuildConfig
import com.jackwallner.pelojack.profile.PackInstall
import com.jackwallner.pelojack.profile.SettingsStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Where the packs come from. Each pack is a file in the project's `packs` folder, and
 * `packs/index.json` says which packs exist and how new each one is. A new pack, or a fix to an
 * old one, is a commit to the repo, so a class update needs no app release.
 *
 * The branch is `main`, which does not move: a pack update is a commit there, and the bike reads
 * it the next time the rider opens Settings.
 */
private const val PACK_BASE_URL = "https://raw.githubusercontent.com/iairj84/pelobreak/main/packs/"

/** One instructor's pack, as the index describes it. */
data class PackEntry(
    val id: String,
    val name: String,
    val version: Int,
    val classes: Int,
    val updated: String,
    val file: String,
    val source: String? = null,
)

/**
 * The class packs: groups of classes built on a computer for one instructor. A pack is
 * downloaded, updated when the index carries a higher version, or removed.
 *
 * A pack writes ordinary class files that carry a `pack` field, so the class list shows them
 * like any other class and can filter by instructor. Nothing here writes the library directly;
 * [WorkoutLibrary] does that, and reloads.
 */
class ClassPacks(
    private val context: Context,
    private val library: WorkoutLibrary,
    private val settings: SettingsStore,
) {
    /** What the index offers; empty until a [refresh] succeeds once. */
    private val mutableEntries = MutableStateFlow<List<PackEntry>>(emptyList())
    val entries: StateFlow<List<PackEntry>> = mutableEntries

    /** The id of the pack being downloaded now, if any. */
    private val mutableBusy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = mutableBusy

    /** One line for the rider: what just happened, or why the list could not be read. */
    private val mutableMessage = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = mutableMessage

    /** The folder packs come from. A debug build can point at a folder on a computer instead. */
    private val base: String by lazy {
        val override = File(context.filesDir, "pack-source")
        val folder = if (BuildConfig.DEBUG && override.exists()) override.readText().trim() else PACK_BASE_URL
        folder.trimEnd('/') + "/"
    }

    /** Reads the index. Returns false, and says why, when the list cannot be read. */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        try {
            val root = JSONObject(read(base + "index.json"))
            val array = root.optJSONArray("packs")
            if (array == null) {
                mutableMessage.value = "The class pack list is empty."
                return@withContext false
            }
            val list = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").ifBlank { return@mapNotNull null }
                PackEntry(
                    id = id,
                    name = item.optString("name", id),
                    version = item.optInt("version", 1),
                    classes = item.optInt("classes"),
                    updated = item.optString("updated"),
                    file = item.optString("file", "$id.json"),
                    source = item.optString("source").ifBlank { null },
                )
            }
            mutableEntries.value = list
            mutableMessage.value = null
            true
        } catch (e: Exception) {
            mutableMessage.value = "Could not read the class pack list. Check the bike's connection."
            false
        }
    }

    /** Downloads one pack and writes its classes. */
    suspend fun install(entry: PackEntry) {
        if (mutableBusy.value != null) return
        mutableBusy.value = entry.id
        mutableMessage.value = null
        try {
            val written = withContext(Dispatchers.IO) {
                val root = JSONObject(read(base + entry.file))
                val array = root.optJSONArray("classes") ?: error("that pack has no classes")
                val classes = (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index) ?: return@mapNotNull null
                    runCatching {
                        if (!item.has("pack")) item.put("pack", entry.name)
                        Workout.parse(item.toString(), custom = true)
                    }.getOrNull()
                }
                if (classes.isEmpty()) error("no class in that pack could be read")
                library.installPack(entry.name, classes)
            }
            settings.update { current ->
                current.copy(packs = current.packs + (entry.id to PackInstall(entry.id, entry.name, entry.version, written)))
            }
            mutableMessage.value = if (written == 1) {
                "${entry.name}: 1 class added"
            } else {
                "${entry.name}: $written classes added"
            }
        } catch (e: Exception) {
            mutableMessage.value = "${entry.name}: ${e.message ?: "the download failed"}"
        } finally {
            mutableBusy.value = null
        }
    }

    /** Deletes one pack's classes from the tablet. */
    suspend fun remove(entry: PackEntry) {
        if (mutableBusy.value != null) return
        mutableBusy.value = entry.id
        try {
            val removed = withContext(Dispatchers.IO) { library.removePack(entry.name) }
            settings.update { current -> current.copy(packs = current.packs - entry.id) }
            mutableMessage.value = "${entry.name}: $removed removed"
        } finally {
            mutableBusy.value = null
        }
    }

    private fun read(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != 200) error("the server said ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
