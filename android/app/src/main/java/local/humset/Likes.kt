package local.humset

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.humset_core.CachePolicy
import uniffi.humset_core.CoreException
import uniffi.humset_core.PageId
import uniffi.humset_core.Track

/** A like or unlike that YouTube hasn't heard about yet, because there was no sign-in or no network. */
private data class Waiting(val track: Track, val liked: Boolean)

/**
 * Hearts are YouTube likes. Without a sign-in, or offline, a like is kept here and sent once
 * YouTube can take it, so a heart never has to say no.
 */
class Likes(private val app: App, private val scope: CoroutineScope) {
    private val core get() = app.client.core
    private val file = File(app.filesDir, "humset/likes-waiting.json")
    private var waiting = linkedMapOf<String, Waiting>()
    private val sending = Mutex()

    private val shown = MutableStateFlow<Set<String>>(emptySet())
    /** What every heart shows: YouTube's likes as last seen, with the ones still waiting applied. */
    val ids: StateFlow<Set<String>> = shown
    private val held = MutableStateFlow<List<Track>>(emptyList())
    /** Liked here but not on YouTube yet, newest first. */
    val unsent: StateFlow<List<Track>> = held

    fun has(id: String) = id in shown.value

    fun start() {
        scope.launch {
            waiting = withContext(Dispatchers.IO) { read() }
            publish()
            // Favorites were a list of their own before hearts became likes.
            val old = app.playlists.oldFavorites()
            if (old.isNotEmpty()) {
                old.asReversed().forEach { if (!has(it.id)) waiting[it.id] = Waiting(it, true) }
                save()
                publish()
                app.playlists.dropFavorites()
            }
            // Whenever the account or the synced library changes, catch up.
            combine(app.account.who, app.sync.generation) { _, _ -> }.collect {
                publish()
                send()
            }
        }
    }

    /** Like or unlike [t]; the heart changes at once, YouTube follows. */
    fun set(t: Track, on: Boolean) {
        waiting.remove(t.id)
        waiting[t.id] = Waiting(t, on)
        publish()
        scope.launch {
            save()
            val sent = send()
            if (on && !sent && !core.signedIn()) {
                app.say("Liked. It goes to YouTube once you sign in.", "Sign in") { app.nav.openSettings(local.humset.ui.SettingsPage.ACCOUNT) }
            } else if (!on) {
                app.say("Removed from Liked songs.", "Undo") { set(t, true) }
            }
        }
        if (on && app.settings.now.downloadLiked) app.downloads.add(listOf(t))
    }

    /** Sends what is waiting, oldest first. True if nothing is left. */
    private suspend fun send(): Boolean = sending.withLock {
        if (waiting.isEmpty()) return true
        if (!core.signedIn() || app.offline.value) return false
        for ((id, w) in waiting.entries.toList()) {
            try {
                core.setLiked(id, w.liked)
                waiting.remove(id)
            } catch (e: CoreException.SignedOut) {
                break
            } catch (e: Throwable) {
                // Tried again on the next change; never in a loop.
                break
            }
            if (waiting.isNotEmpty()) delay(250)
        }
        save()
        publish()
        waiting.isEmpty()
    }

    /** Every liked song, downloaded. Used when that setting is turned on. */
    fun downloadAll() {
        scope.launch {
            val liked = runCatching { app.client.call { core.page(it, PageId.LikedSongs, CachePolicy.PREFER_CACHE) } }.getOrNull()
            val tracks = (held.value + liked?.tracks.orEmpty()).distinctBy { it.id }
            if (tracks.isNotEmpty()) app.downloads.add(tracks, Pack("liked", "Liked songs", "Playlist", tracks.firstNotNullOfOrNull { it.thumbnail }, tracks.map { it.id }))
        }
    }

    private fun publish() {
        val base = runCatching { core.likedIds() }.getOrDefault(emptyList()).toMutableSet()
        waiting.values.forEach { if (it.liked) base.add(it.track.id) else base.remove(it.track.id) }
        shown.value = base
        held.value = waiting.values.filter { it.liked }.map { it.track }.reversed()
    }

    // ----- disk -----

    private suspend fun save() {
        val now = waiting.values.toList()
        withContext(Dispatchers.IO) {
            val a = JSONArray()
            now.forEach { a.put(JSONObject().put("liked", it.liked).put("track", trackJson(it.track))) }
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(file)
        }
    }

    private fun read(): LinkedHashMap<String, Waiting> {
        val out = linkedMapOf<String, Waiting>()
        if (!file.exists()) return out
        runCatching {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val t = trackFrom(o.getJSONObject("track"))
                out[t.id] = Waiting(t, o.getBoolean("liked"))
            }
        }
        return out
    }
}
