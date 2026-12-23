package local.humset

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.humset_core.AlbumRef
import uniffi.humset_core.ArtistRef
import uniffi.humset_core.Track

/** The list hearts used to fill, before hearts became YouTube likes. Read once, to hand its songs over. */
private const val FAVORITES = "favorites"

data class LocalPlaylist(val id: String, val name: String, val tracks: List<Track>) {
    val covers: List<String> get() = tracks.asSequence().mapNotNull { it.thumbnail }.distinct().take(4).toList()
}

/** Playlists kept on this phone, with no account needed. */
class Playlists(private val file: File, private val scope: CoroutineScope) {
    private val state = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    val all: StateFlow<List<LocalPlaylist>> = state
    private var favorites: List<Track> = emptyList()

    /** The saved playlists have been read; until then there are none. */
    var isLoaded = false
        private set
    private val writing = Mutex()
    private val loaded = scope.async {
        val saved = withContext(Dispatchers.IO) { read() }
        isLoaded = true
        if (saved != null) publish(saved)
    }

    private fun publish(list: List<LocalPlaylist>) {
        favorites = list.firstOrNull { it.id == FAVORITES }?.tracks ?: favorites
        state.value = list.filterNot { it.id == FAVORITES }
    }

    /** Edits wait for the saved copy to load, so an early tap can't overwrite it. */
    private fun edit(change: (List<LocalPlaylist>) -> List<LocalPlaylist>) {
        scope.launch {
            loaded.await()
            publish(change(state.value))
            writing.withLock {
                // The old favorites stay in the file until they are kept as likes.
                val now = state.value.let { l -> if (favorites.isEmpty()) l else listOf(LocalPlaylist(FAVORITES, "Favorites", favorites)) + l }
                withContext(Dispatchers.IO) { write(now) }
            }
        }
    }

    private fun editOne(id: String, change: (LocalPlaylist) -> LocalPlaylist) =
        edit { l -> l.map { if (it.id == id) change(it) else it } }

    fun create(name: String, tracks: List<Track> = emptyList()): String {
        val id = UUID.randomUUID().toString()
        edit { it + LocalPlaylist(id, name.trim().ifEmpty { "New playlist" }, tracks.distinctBy { t -> t.id }) }
        return id
    }

    fun rename(id: String, name: String) = editOne(id) { it.copy(name = name.trim().ifEmpty { it.name }) }

    fun delete(id: String) {
        edit { l -> l.filterNot { it.id == id } }
    }

    fun restore(p: LocalPlaylist, at: Int) = edit { l ->
        if (l.any { it.id == p.id }) l else l.toMutableList().apply { add(at.coerceIn(0, size), p) }
    }

    fun add(id: String, tracks: List<Track>) = editOne(id) { p ->
        val have = p.tracks.mapTo(HashSet()) { it.id }
        p.copy(tracks = p.tracks + tracks.filter { have.add(it.id) })
    }

    fun remove(id: String, trackId: String) = editOne(id) { p -> p.copy(tracks = p.tracks.filterNot { it.id == trackId }) }

    /** Every playlist as JSON, for a backup. */
    fun export(): JSONArray = JSONArray().also { a ->
        state.value.forEach { p -> a.put(JSONObject().put("id", p.id).put("name", p.name).put("tracks", JSONArray(p.tracks.map(::trackJson)))) }
    }

    /** The playlists from a backup, in place of these. */
    fun replace(a: JSONArray) {
        val list = List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val ts = o.getJSONArray("tracks")
            LocalPlaylist(o.getString("id"), o.getString("name"), List(ts.length()) { trackFrom(ts.getJSONObject(it)) })
        }
        edit { list.filterNot { it.id == FAVORITES } }
    }

    /** The songs of the old Favorites list, which become likes. */
    suspend fun oldFavorites(): List<Track> {
        loaded.await()
        return favorites
    }

    /** Called once the old favorites are safely kept as likes: the next save leaves them out. */
    fun dropFavorites() {
        if (favorites.isEmpty()) return
        favorites = emptyList()
        edit { it }
    }

    // ----- disk -----

    private fun read(): List<LocalPlaylist>? {
        if (!file.exists()) return null
        return runCatching {
            val a = JSONArray(file.readText())
            val list = List(a.length()) { i ->
                val o = a.getJSONObject(i)
                val ts = o.getJSONArray("tracks")
                LocalPlaylist(o.getString("id"), o.getString("name"), List(ts.length()) { trackFrom(ts.getJSONObject(it)) })
            }
            list
        }.onFailure {
            // Keep what couldn't be read instead of writing over it.
            runCatching { file.copyTo(File(file.path + ".unreadable"), overwrite = true) }
        }.getOrNull()
    }

    private fun write(list: List<LocalPlaylist>) {
        val a = JSONArray()
        list.forEach { p ->
            a.put(JSONObject().put("id", p.id).put("name", p.name).put("tracks", JSONArray(p.tracks.map(::trackJson))))
        }
        // Write beside it, then swap, so a crash mid-write can't lose the playlists.
        val tmp = File(file.path + ".tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file)
    }
}

// ----- songs as JSON, for the files kept on this phone -----

internal fun trackJson(t: Track) = JSONObject().apply {
    put("id", t.id); put("title", t.title)
    put("artists", JSONArray(t.artists.map { JSONObject().put("id", it.id).put("name", it.name) }))
    t.album?.let { put("album", JSONObject().put("id", it.id).put("name", it.name)) }
    t.durationSecs?.let { put("secs", it.toLong()) }
    put("thumb", t.thumbnail); put("explicit", t.explicit)
    t.catalogAudio?.let { put("catalogAudio", it) }
}

internal fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }

internal fun trackFrom(o: JSONObject): Track {
    val ar = o.optJSONArray("artists") ?: JSONArray()
    return Track(
        id = o.getString("id"), title = o.getString("title"),
        artists = List(ar.length()) { i -> ar.getJSONObject(i).let { ArtistRef(it.text("id"), it.optString("name")) } },
        album = o.optJSONObject("album")?.let { AlbumRef(it.text("id"), it.optString("name")) },
        durationSecs = if (o.has("secs")) o.getLong("secs").toUInt() else null,
        thumbnail = o.text("thumb"), explicit = o.optBoolean("explicit"), unavailable = false,
        catalogAudio = if (o.has("catalogAudio")) o.optBoolean("catalogAudio") else null,
    )
}
