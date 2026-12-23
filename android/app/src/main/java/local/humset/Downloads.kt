package local.humset

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ServiceCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.humset_core.AudioStream
import uniffi.humset_core.CoreException
import uniffi.humset_core.PageId
import uniffi.humset_core.Track

/** Where a song stands. No mark: not downloaded. */
enum class Mark { WAITING, LOADING, FAILED, DONE }

/** A song kept on this phone for good. [shared] is its copy in the phone's own music folder, if it has one. */
data class Saved(val track: Track, val file: String, val bytes: Long, val shared: String? = null)

/** A song to download, and the folder under Music/Humset Music to put a copy in ("" for none of its own). */
data class Wanted(val track: Track, val share: String? = null)

/** An album or playlist downloaded as a whole. */
data class Pack(val key: String, val title: String, val subtitle: String, val thumb: String?, val ids: List<String>)

/** Why the waiting songs aren't moving. */
enum class Hold(val text: String) {
    PAUSED("Paused"),
    WIFI("Waiting for Wi-Fi"),
    OFFLINE("Waiting for a connection"),
    RETRY_LATER("YouTube asked for a pause. Downloads go on by themselves in a few minutes."),
    SPACE("This phone is almost full. Free some space, then resume."),
    HELPER("Getting playback ready first"),
}

const val LOCAL_PACK = "local:"

/** What a page is called among the downloads, or null if it isn't something to download whole. */
val PageId.packKey: String?
    get() = when (this) {
        is PageId.Album -> "album:$id"
        is PageId.Playlist -> "playlist:$id"
        PageId.LikedSongs -> "liked"
        else -> null
    }

/**
 * Songs kept for offline, one file each, apart from the cache that comes and goes. They are
 * fetched one at a time, after whatever is being played, and the list survives a restart.
 * Everything here is used from the main thread; only the files are touched off it.
 */
class Downloads(private val app: App, private val scope: CoroutineScope) {
    private val dir = File(app.noBackupFilesDir, "downloads").apply { mkdirs() }
    private val covers = File(dir, "covers").apply { mkdirs() }
    private val index = File(dir, "index.json")

    val marks = mutableStateMapOf<String, Mark>()
    /** How much of the song being fetched has arrived, 0 to 1. */
    var progress by mutableFloatStateOf(0f)
        private set
    var current by mutableStateOf<Track?>(null)
        private set
    val saved = MutableStateFlow<Map<String, Saved>>(emptyMap())
    val queue = MutableStateFlow<List<Wanted>>(emptyList())
    val failed = MutableStateFlow<Map<String, Pair<Wanted, String>>>(emptyMap())
    val packs = MutableStateFlow<List<Pack>>(emptyList())
    val hold = MutableStateFlow<Hold?>(null)
    /** Something is being fetched right now. */
    val busy = MutableStateFlow(false)
    /** Songs finished since the list was last empty, for "3 of 24". */
    val finished = MutableStateFlow(0)

    private var worker: Job? = null
    private var fetching: Job? = null
    private var again: Job? = null
    private var trouble = 0
    private var copied = 0
    /** Mobile data was allowed for what is waiting now. */
    private var anyNetwork = false
    private val writing = Mutex()
    private var writer: Job? = null

    private val loaded = scope.async {
        val text = withContext(Dispatchers.IO) { runCatching { index.takeIf { it.exists() }?.readText() }.getOrNull() }
        if (text != null) runCatching { read(JSONObject(text)) }.onSuccess { tidy() }
        Unit
    }

    init {
        scope.launch { loaded.await(); app.settings.flow.map { it.downloadOnWifi }.distinctUntilChanged().collect { kick() } }
        scope.launch { app.helper.map { it?.ytdlpVersion != null }.distinctUntilChanged().collect { if (it) kick() } }
        // A downloaded playlist stays complete: songs added to it later come down by themselves.
        scope.launch { loaded.await(); app.playlists.all.collect(::follow) }
    }

    // ----- asking for songs -----

    fun add(tracks: List<Track>, pack: Pack? = null, share: String? = null) {
        scope.launch {
            loaded.await()
            if (pack != null) packs.update { l -> listOf(pack) + l.filterNot { it.key == pack.key } }
            val known = queue.value.associateBy { it.track.id }
            val fresh = tracks.distinctBy { it.id }.filter { t ->
                !t.unavailable && (share != null || t.id !in saved.value) && (t.id !in known || share != null && known[t.id]?.share == null)
            }
            if (fresh.isEmpty()) return@launch save()
            if (queue.value.isEmpty()) { finished.value = 0; anyNetwork = false }
            val ids = fresh.mapTo(HashSet()) { it.id }
            failed.update { it - ids }
            // Asked to copy a song that is already waiting: the same entry, now with a folder.
            queue.update { q -> q.filterNot { it.track.id in ids && it.track.id != current?.id } + fresh.filter { it.id != current?.id }.map { Wanted(it, share) } }
            current?.let { c -> if (share != null && c.id in ids) queue.update { q -> q.map { if (it.track.id == c.id) it.copy(share = share) else it } } }
            fresh.forEach { if (marks[it.id] == null || marks[it.id] == Mark.FAILED) marks[it.id] = if (it.id in saved.value) Mark.DONE else Mark.WAITING }
            if (hold.value == Hold.PAUSED || hold.value == Hold.SPACE) hold.value = null
            save()
            kick()
        }
    }

    /** Use mobile data for what is waiting now. */
    fun useAnyNetwork() { anyNetwork = true; kick() }

    fun pause() {
        hold.value = Hold.PAUSED
        fetching?.cancel()
        save()
    }

    fun resume() {
        hold.value = null
        trouble = 0
        kick()
    }

    fun cancel(ids: Collection<String>) {
        val gone = ids.toHashSet()
        if (current?.id in gone) fetching?.cancel()
        queue.update { q -> q.filterNot { it.track.id in gone } }
        failed.update { it - gone }
        gone.forEach { if (it !in saved.value) marks.remove(it) }
        scope.launch(Dispatchers.IO) { parts().filter { it.name.substringBefore('.') in gone }.forEach { it.delete() } }
        // Stopping an album that never finished leaves the songs that did, not a half-empty album.
        packs.update { l -> l.filter { p -> p.ids.any { it in saved.value || it in marks } } }
        if (queue.value.isEmpty()) hold.value = null
        save()
    }

    fun retry(ids: Collection<String> = failed.value.keys.toList()) {
        val back = ids.mapNotNull { failed.value[it]?.first }
        failed.update { it - ids.toSet() }
        back.forEach { marks[it.track.id] = Mark.WAITING }
        queue.update { it + back }
        save()
        resume()
    }

    /** Delete the songs from the app. A copy in the phone's music folder stays. */
    fun remove(ids: Collection<String>) {
        val gone = ids.mapNotNull { saved.value[it] }
        val set = ids.toHashSet()
        saved.update { it - set }
        set.forEach { if (marks[it] == Mark.DONE) marks.remove(it) }
        packs.update { l -> l.filter { p -> p.ids.any { it in saved.value || it in marks } } }
        save()
        scope.launch(Dispatchers.IO) { gone.forEach { File(dir, it.file).delete() } }
    }

    /** Delete an album's songs, except those another downloaded album or playlist also has. */
    fun removePack(key: String) {
        val p = packs.value.firstOrNull { it.key == key } ?: return
        packs.update { l -> l.filterNot { it.key == key } }
        val elsewhere = packs.value.flatMapTo(HashSet()) { it.ids }
        val ids = p.ids.filter { it !in elsewhere }
        cancel(ids.filter { marks[it] != Mark.DONE })
        remove(ids)
    }

    fun tracks(p: Pack): List<Track> {
        val waiting = queue.value.associate { it.track.id to it.track }
        return p.ids.mapNotNull { saved.value[it]?.track ?: waiting[it] ?: failed.value[it]?.first?.track }
    }

    private fun follow(all: List<LocalPlaylist>) {
        val mine = packs.value.filter { it.key.startsWith(LOCAL_PACK) }
        if (mine.isEmpty()) return
        val byId = all.associateBy { LOCAL_PACK + it.id }
        // Only once the playlists themselves have loaded: before that there are none.
        if (!app.playlists.isLoaded) return
        mine.forEach { p ->
            val now = byId[p.key]
            if (now == null) {
                packs.update { l -> l.filterNot { it.key == p.key } }
                return@forEach
            }
            val had = p.ids.toHashSet()
            val next = p.copy(title = now.name, subtitle = "Playlist", thumb = now.covers.firstOrNull(), ids = now.tracks.map { it.id })
            if (next == p) return@forEach
            packs.update { l -> l.map { if (it.key == p.key) next else it } }
            val fresh = now.tracks.filter { it.id !in had }
            if (fresh.isNotEmpty()) add(fresh)
        }
        save()
    }

    // ----- fetching -----

    /** A new route may allow downloading. */
    fun networkChanged() {
        again?.cancel()
        kick()
    }

    /** Carry on with what's waiting, if anything is. */
    fun kick() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            loaded.await()
            try { work() } finally {
                busy.value = false
                current = null
            }
        }
    }

    private suspend fun work() {
        while (true) {
            val w = queue.value.firstOrNull()
            if (w == null) {
                if (copied > 0) app.say(if (copied == 1) "Saved to Music › Humset Music on this phone." else "Saved $copied songs to Music › Humset Music on this phone.")
                copied = 0
                if (hold.value != Hold.PAUSED) hold.value = null
                return
            }
            val why = blocked(w)
            hold.value = why
            if (why != null) {
                queue.value.forEach { if (marks[it.track.id] == Mark.LOADING) marks[it.track.id] = Mark.WAITING }
                return
            }
            if (!busy.value) {
                busy.value = true
                DownloadService.start(app)
            }
            val job = scope.launch { fetch(w) }
            fetching = job
            job.join()
            fetching = null
        }
    }

    private suspend fun blocked(w: Wanted): Hold? {
        if (hold.value == Hold.PAUSED || hold.value == Hold.SPACE) return hold.value
        if (w.track.id in saved.value) return null
        if (dir.usableSpace < 150L * 1024 * 1024) return Hold.SPACE
        if (again?.isActive == true) return Hold.RETRY_LATER
        val id = w.track.id
        val recording = app.client.core.cachedAudioRecording(id)
        if (withContext(Dispatchers.IO) {
            val quality = app.settings.now.downloadQuality
            recording?.let { app.audio.complete(it, quality) }
                ?: if (app.offline.value || w.track.catalogAudio == true) app.audio.complete(id, quality) else null
        } != null) return null
        if (app.offline.value) return Hold.OFFLINE
        if (app.settings.now.downloadOnWifi && !anyNetwork && app.metered) return Hold.WIFI
        if (app.helper.value?.ytdlpVersion == null) {
            app.checkHelpers(force = false)
            if (app.helper.value?.ytdlpVersion == null) return Hold.HELPER
        }
        return null
    }

    private suspend fun fetch(w: Wanted) {
        val id = w.track.id
        current = w.track
        progress = 0f
        try {
            if (id !in saved.value) {
                marks[id] = Mark.LOADING
                val s = obtain(w.track)
                saved.update { it + (id to s) }
                marks[id] = Mark.DONE
            }
            trouble = 0
            val folder = queue.value.firstOrNull { it.track.id == id }?.share ?: w.share
            if (folder != null) {
                val s = saved.value.getValue(id)
                val uri = withContext(Dispatchers.IO) { share(s, folder) }
                saved.update { it + (id to s.copy(shared = uri)) }
                copied++
            }
            queue.update { q -> q.filterNot { it.track.id == id } }
            finished.value++
            save()
        } catch (e: Throwable) {
            current = null
            if (e.isCancel) {
                // Paused: it waits its turn again. Cancelled: the caller has already taken it off the list.
                if (marks[id] == Mark.LOADING) { if (queue.value.any { it.track.id == id }) marks[id] = Mark.WAITING else marks.remove(id) }
                coroutineContext.ensureActive()
                return
            }
            if (id !in saved.value) marks[id] = Mark.WAITING
            when {
                e.needsVerification -> quiet(app.client.core.refusedFor().toLong() + 1)
                e is CoreException.RateLimited -> quiet(e.retryAfterSecs.toLong())
                app.offline.value -> hold.value = Hold.OFFLINE
                else -> {
                    failed.update { it + (id to (w to e.friendly())) }
                    if (id !in saved.value) marks[id] = Mark.FAILED
                    queue.update { q -> q.filterNot { it.track.id == id } }
                    save()
                    // Several in a row is not about the songs: leave YouTube alone for a while.
                    if (++trouble >= 4) { trouble = 0; quiet() }
                }
            }
        }
    }

    private fun quiet(seconds: Long = 12 * 60) {
        hold.value = Hold.RETRY_LATER
        val timer = scope.launch { delay(seconds.coerceIn(1, Long.MAX_VALUE / 1000) * 1000) }
        again = timer
        scope.launch {
            timer.join()
            if (again == timer && (hold.value == Hold.RETRY_LATER || hold.value == null)) kick()
        }
    }

    private suspend fun obtain(t: Track): Saved {
        val id = t.id
        val want = app.settings.now.downloadQuality
        val done = File(dir, "$id.part0")
        // The song someone is waiting to hear goes first.
        while (app.player.state.value.status == Status.Loading) delay(300)
        val online = !app.offline.value
        val source = app.client.call { app.client.core.audioRecording(it, t, online) }
        val have = withContext(Dispatchers.IO) {
            app.audio.complete(source, want) ?: if (!online && source != id) app.audio.complete(id, want) else null
        }
        if (have != null) {
            // Already heard in full: copy it, with nothing to fetch.
            withContext(Dispatchers.IO) { app.audio.copy(source, have, done); progress = 1f }
        } else {
            app.requirePlaybackHelper()
            var s = link(source, want, false)
            val part = partFor(id, s)
            try {
                pull(s, part)
            } catch (e: Refused) {
                s = link(source, want, true)
                pull(s, partFor(id, s))
            }
            withContext(Dispatchers.IO) { if (!partFor(id, s).renameTo(done)) throw IOException("Couldn't save the file.") }
            delay(800)
        }
        return withContext(Dispatchers.IO + NonCancellable) {
            val file = File(dir, id + if (Tagger.isMp4(done)) ".m4a" else ".webm")
            if (!done.renameTo(file)) throw IOException("Couldn't save the file.")
            parts().filter { it.name.startsWith("$id.") }.forEach { it.delete() }
            t.thumbnail?.let(::keepCover)
            Saved(t, file.name, file.length())
        }
    }

    private suspend fun link(id: String, want: Quality, refresh: Boolean): AudioStream {
        app.resolver.ask(id, want)
        try {
            val other = app.resolver.qualityOf(id)?.let { it != want } ?: false
            return app.client.call { app.client.core.stream(it, id, refresh || other) }
        } finally {
            app.resolver.ask(id, null)
        }
    }

    private class Refused(code: Int) : IOException("YouTube answered with an error ($code).")

    /** Keep partial bytes tied to their recording, format and length. */
    private fun partFor(id: String, s: AudioStream): File {
        val u = Uri.parse(s.url)
        val prefix = if (s.trackId == id) id else "$id.${s.trackId}"
        return File(dir, "$prefix.${u.getQueryParameter("itag") ?: "x"}.${u.getQueryParameter("clen") ?: "x"}.part")
    }

    private fun parts(): List<File> = dir.listFiles { f -> f.name.endsWith(".part") || f.name.endsWith(".part0") }?.toList().orEmpty()

    private suspend fun pull(s: AudioStream, part: File) = withContext(Dispatchers.IO) {
        val context = coroutineContext
        var total = Uri.parse(s.url).getQueryParameter("clen")?.toLongOrNull()
        if (total != null && part.length() > total!!) part.delete()
        var at = part.length()
        while (total == null || at < total!!) {
            val end = minOf(at + CHUNK, total ?: Long.MAX_VALUE) - 1
            val c = URL(s.url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                s.httpHeaders.forEach { c.setRequestProperty(it.name, it.value) }
                c.setRequestProperty("Accept-Encoding", "identity")
                c.setRequestProperty("Range", "bytes=$at-$end")
                val code = c.responseCode
                when {
                    code == 416 && total == null -> break
                    code in 400..499 -> throw Refused(code)
                    code != 206 && code != 200 -> throw IOException("YouTube answered with an error ($code).")
                }
                if (code == 200) { part.delete(); at = 0; total = c.contentLengthLong.takeIf { it > 0 } ?: total }
                c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.let { total = it }
                val before = at
                FileOutputStream(part, at > 0).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    c.inputStream.use { input ->
                        while (true) {
                            context.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            at += n
                            total?.let { progress = (at.toFloat() / it).coerceIn(0f, 1f) }
                        }
                    }
                }
                if (code == 200) { if (total == null) total = at; if (at < total!!) throw IOException("The download stopped early.") }
                if (at == before) throw IOException("The download stopped early.")
            } finally {
                c.disconnect()
            }
        }
    }

    // ----- what's on disk -----

    /** The downloaded file of a song, or null. */
    suspend fun file(id: String): File? {
        loaded.await()
        val s = saved.value[id] ?: return null
        return withContext(Dispatchers.IO) { File(dir, s.file).takeIf { it.exists() } }
    }

    private fun coverFile(url: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(unsized(url).toByteArray()).joinToString("") { "%02x".format(it) }
        return File(covers, hash)
    }

    /** A downloaded song's cover, for when the network can't give it. */
    fun cover(url: String): File? = coverFile(url).takeIf { it.exists() }

    private fun keepCover(url: String) {
        val f = coverFile(url)
        if (f.exists() || app.offline.value) return
        runCatching {
            val c = URL(sized(url, 544)).openConnection() as HttpURLConnection
            c.connectTimeout = 6_000
            c.readTimeout = 8_000
            try {
                if (c.responseCode == 200) {
                    val tmp = File(covers, "new")
                    tmp.outputStream().use { o -> c.inputStream.use { it.copyTo(o) } }
                    tmp.renameTo(f)
                }
            } finally { c.disconnect() }
        }
    }

    /** Put a copy with its title, artist and cover in the phone's Music folder, where other apps find it. */
    private fun share(s: Saved, folder: String): String {
        val cr = app.contentResolver
        s.shared?.let { old ->
            val there = runCatching { cr.openFileDescriptor(Uri.parse(old), "r")?.use { true } }.getOrNull() ?: false
            if (there) return old
        }
        val from = File(dir, s.file)
        val mp4 = s.file.endsWith(".m4a")
        val tmp = File(app.cacheDir, "share-${s.track.id}.m4a")
        try {
            val art = s.track.thumbnail?.let(::cover)?.readBytes()
            val file = if (mp4 && runCatching { Tagger.write(from, tmp, s.track, art) }.isSuccess) tmp else from
            val place = Environment.DIRECTORY_MUSIC + "/Humset Music" + if (folder.isBlank()) "" else "/" + plain(folder)
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, plain("${s.track.title} - ${s.track.artistLine}") + if (mp4) ".m4a" else ".webm")
                put(MediaStore.Audio.Media.MIME_TYPE, if (mp4) "audio/mp4" else "audio/webm")
                put(MediaStore.Audio.Media.RELATIVE_PATH, place)
                put(MediaStore.Audio.Media.TITLE, s.track.title)
                put(MediaStore.Audio.Media.ARTIST, s.track.artistLine)
                s.track.album?.let { put(MediaStore.Audio.Media.ALBUM, it.name) }
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: throw IOException("This phone didn't accept the file.")
            try {
                cr.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
                cr.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                runCatching { cr.delete(uri, null, null) }
                throw e
            }
            return uri.toString()
        } finally {
            tmp.delete()
        }
    }

    private fun plain(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').take(90).trim().ifEmpty { "Song" }

    private suspend fun tidy() {
        val here = withContext(Dispatchers.IO) { dir.list()?.toHashSet() ?: hashSetOf() }
        val lost = saved.value.filterValues { it.file !in here }.keys
        if (lost.isNotEmpty()) { saved.update { it - lost }; lost.forEach { marks.remove(it) } }
        val keep = saved.value.values.mapTo(HashSet()) { it.file }
        val waiting = queue.value.mapTo(HashSet()) { it.track.id }
        withContext(Dispatchers.IO) {
            here.filter { it != index.name && it != covers.name && it !in keep && !(it.endsWith(".part") && it.substringBefore('.') in waiting) }.forEach { File(dir, it).delete() }
        }
    }

    private fun read(o: JSONObject) {
        fun <T> JSONObject.list(k: String, make: (JSONObject) -> T): List<T> = optJSONArray(k)?.let { a -> List(a.length()) { make(a.getJSONObject(it)) } }.orEmpty()
        saved.value = o.list("saved") { Saved(trackFrom(it.getJSONObject("t")), it.getString("f"), it.getLong("b"), it.text("s")) }.associateBy { it.track.id }
        queue.value = o.list("queue") { Wanted(trackFrom(it.getJSONObject("t")), if (it.has("s")) it.getString("s") else null) }
        failed.value = o.list("failed") { Wanted(trackFrom(it.getJSONObject("t")), if (it.has("s")) it.getString("s") else null) to it.optString("why") }.associateBy { it.first.track.id }
        packs.value = o.list("packs") { p -> Pack(p.getString("k"), p.optString("n"), p.optString("d"), p.text("i"), p.getJSONArray("ids").let { a -> List(a.length()) { a.getString(it) } }) }
        if (o.optBoolean("paused") && queue.value.isNotEmpty()) hold.value = Hold.PAUSED
        saved.value.keys.forEach { marks[it] = Mark.DONE }
        queue.value.forEach { if (it.track.id !in saved.value) marks[it.track.id] = Mark.WAITING }
        failed.value.keys.forEach { if (it !in saved.value) marks[it] = Mark.FAILED }
    }

    private fun save() {
        writer?.cancel()
        writer = scope.launch {
            delay(250)
            writing.withLock {
                val s = saved.value; val q = queue.value; val f = failed.value; val p = packs.value; val paused = hold.value == Hold.PAUSED
                withContext(Dispatchers.IO + NonCancellable) {
                    fun one(w: Wanted) = JSONObject().put("t", trackJson(w.track)).apply { w.share?.let { put("s", it) } }
                    val o = JSONObject()
                        .put("saved", JSONArray(s.values.map { JSONObject().put("t", trackJson(it.track)).put("f", it.file).put("b", it.bytes).put("s", it.shared) }))
                        .put("queue", JSONArray(q.map(::one)))
                        .put("failed", JSONArray(f.values.map { one(it.first).put("why", it.second) }))
                        .put("packs", JSONArray(p.map { JSONObject().put("k", it.key).put("n", it.title).put("d", it.subtitle).put("i", it.thumb).put("ids", JSONArray(it.ids)) }))
                        .put("paused", paused)
                    val tmp = File(index.path + ".tmp")
                    tmp.writeText(o.toString())
                    tmp.renameTo(index)
                }
            }
        }
    }

    private companion object {
        /** YouTube slows down long requests; it serves pieces of this size at full speed. */
        const val CHUNK = 10L * 1024 * 1024
    }
}

/** Keeps the phone awake and the app alive while songs come down, with a notification to show for it. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watching: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val d = App.instance.downloads
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        if (runCatching { ServiceCompat.startForeground(this, NOTE, note(d), type) }.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE) d.pause()
        if (watching?.isActive != true) watching = scope.launch {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "humset:downloads").apply { setReferenceCounted(false) }
            awake = lock
            while (d.busy.value) {
                lock.acquire(5 * 60_000L)
                runCatching { getSystemService(NotificationManager::class.java).notify(NOTE, note(d)) }
                delay(900)
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun note(d: Downloads): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
        val total = d.finished.value + d.queue.value.size
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(if (total > 1) "Downloading ${(d.finished.value + 1).coerceAtMost(total)} of $total" else "Downloading")
            .setContentText(d.current?.title ?: "")
            .setProgress(1000, (d.progress * 1000).toInt(), d.progress == 0f)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_mark), "Pause", pause).build())
            .build()
    }

    /** The system allows this kind of work a few hours a day. What's left waits for the app to be opened. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        App.instance.downloads.pause()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        awake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTE = 42
        private const val PAUSE = "pause"

        fun start(context: Context) {
            // Refused when the app is in the background; the download then goes on while the app lives.
            runCatching { context.startForegroundService(Intent(context, DownloadService::class.java)) }
        }
    }
}
