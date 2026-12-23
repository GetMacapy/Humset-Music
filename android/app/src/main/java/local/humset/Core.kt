package local.humset

import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import uniffi.humset_core.Core
import uniffi.humset_core.CoreException
import uniffi.humset_core.Resolver
import uniffi.humset_core.Track

/**
 * Wraps the Rust core. Every request gets an id so that cancelling the coroutine
 * also stops the work in Rust, as on the Mac.
 */
class CoreClient(val core: Core) {
    private val ids = AtomicLong(1)

    suspend fun <T> call(block: suspend (ULong) -> T): T {
        val id = ids.incrementAndGet().toULong()
        try {
            return block(id)
        } catch (e: CancellationException) {
            core.cancel(id)
            throw e
        }
    }
}

/**
 * Looks up audio links with the same yt-dlp worker script the Mac runs, inside the app's
 * embedded Python. yt-dlp itself is downloaded by the core's updater and checked against
 * its published checksum.
 */
class PyResolver(
    private val context: Context,
    private val helpers: File,
    private val quality: () -> Quality,
) : Resolver {
    private val zipapp = File(helpers, "yt-dlp")
    private val workerLock = ReentrantReadWriteLock(true)
    private var worker: PyObject? = null
    private var loadedArchive: Archive? = null
    private var loadedVersion: String? = null
    private var startupError = "yt-dlp is not installed yet"

    private data class Archive(val inode: Long, val size: Long, val modified: Long)

    /** The quality each song was last looked up at; a link for the other one isn't reused. */
    private val resolvedAt = ConcurrentHashMap<String, Quality>()
    fun qualityOf(videoId: String): Quality? = resolvedAt[videoId]

    /** A download may want another quality than the one songs are played at now. */
    private val asked = ConcurrentHashMap<String, Quality>()
    fun ask(videoId: String, q: Quality?) { if (q != null) asked[videoId] = q else asked.remove(videoId) }

    private fun module(): PyObject {
        worker?.let { return it }
        // Started here, on the core's background thread, so the first screen doesn't wait for it.
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        val py = Python.getInstance()
        val env = py.getModule("os").get("environ")!!
        env.callAttr("__setitem__", "HUMSET_HELPERS", helpers.absolutePath)
        env.callAttr("__setitem__", "HUMSET_YTDLP", zipapp.absolutePath)
        return py.getModule("ytdlp_worker").also { worker = it }
    }

    override fun resolve(videoId: String): String = workerLock.read {
        val m = worker
        if (m == null || loadedVersion == null) return@read errorReply(startupError)
        try {
            val q = asked[videoId] ?: quality()
            m.callAttr("resolve", videoId, q == Quality.SAVER).toString().also { resolvedAt[videoId] = q }
        } catch (e: Exception) {
            errorReply(e.message ?: "Playback helper lookup failed")
        }
    }

    private fun errorReply(detail: String): String = JSONObject()
        .put("ok", false)
        .put("kind", "error")
        .put("error", detail.take(400))
        .toString()

    /** The network changed: the old one's connections are dead, so don't wait on them. */
    fun networkChanged() = workerLock.read {
        worker?.let { runCatching { it.callAttr("network_changed") } }
    }

    override fun version(): String? = workerLock.write {
        if (!zipapp.isFile) {
            loadedArchive = null
            loadedVersion = null
            startupError = "yt-dlp is not installed yet"
            return@write null
        }
        try {
            val stat = Os.stat(zipapp.absolutePath)
            val archive = Archive(stat.st_ino, stat.st_size, stat.st_mtime)
            if (archive == loadedArchive) return@write loadedVersion
            val began = SystemClock.elapsedRealtime()
            val version = module().callAttr("reload_package").toString()
            loadedArchive = archive
            loadedVersion = version
            resolvedAt.clear()
            Log.i("Humset", "Playback helper $version ready in ${SystemClock.elapsedRealtime() - began} ms")
            version
        } catch (e: Exception) {
            loadedArchive = null
            loadedVersion = null
            startupError = e.message ?: "Playback helper failed to start"
            Log.e("Humset", "Playback helper failed to start", e)
            null
        }
    }
}

/** What to tell the person when a core call fails. */
fun Throwable.friendly(): String = when (this) {
    is CoreException.Offline -> if (App.instance.offline.value) "You're offline." else "Couldn't reach YouTube. Check your connection."
    is CoreException.Timeout -> "YouTube didn't answer in time."
    is CoreException.RateLimited -> "YouTube is limiting playback requests. Try again in ${waitText(retryAfterSecs.toLong())}."
    is CoreException.Http -> "YouTube answered with an error ($status)."
    is CoreException.Parse -> "YouTube changed its page format."
    is CoreException.NotFound -> "Not found."
    is CoreException.NotCached -> "Not saved yet."
    is CoreException.Unavailable -> reason
    is CoreException.Cancelled -> "Cancelled."
    is CoreException.Helper -> if (needsVerification) "YouTube wants to check you're a person. Try again in a few minutes, or open the song in YouTube Music." else plainDetail(detail)
    is CoreException.SignedOut -> "Sign in to see your library."
    is CoreException.Storage -> "Storage problem: $detail"
    is CoreException.Internal -> detail
    is CoreException.Sync -> detail
    else -> message ?: toString()
}

/** "40 s" or "3 min". */
fun waitText(secs: Long): String = if (secs < 90) "${maxOf(secs, 1)} s" else "${(secs + 59) / 60} min"

/** yt-dlp's words for a network that isn't there. */
val Throwable.isUnreachable: Boolean
    get() = this is CoreException.Helper && listOf("Unable to connect", "Network is unreachable", "No address associated", "Failed to resolve",
        "Connection refused", "connection abort", "Connection reset", "timed out").any { detail.contains(it, true) }

val Throwable.needsVerification: Boolean
    get() = this is CoreException.Helper && detail.contains("not a bot", true)

/** yt-dlp's messages carry ids, links and advice for a command line. Keep the first sentence. */
private fun plainDetail(detail: String): String {
    val unreachable = listOf("No address associated", "Network is unreachable", "Failed to resolve", "Unable to connect", "Connection refused", "timed out")
    if (App.instance.offline.value) return "You're offline, and this song isn't saved here."
    if (unreachable.any { detail.contains(it, true) }) return "Couldn't reach YouTube. Check your connection."
    val s = detail.replace(Regex("^(ERROR: )?(\\[[^]]*] ?)?([\\w-]{11}: )?"), "").substringBefore("http").substringBefore(". ").substringBefore('\n').trim().trimEnd('.', ';')
    return if (s.isEmpty()) "This song couldn't be loaded." else "Couldn't load this song: ${s.take(120)}."
}

val Throwable.isCancel: Boolean get() = this is CancellationException || this is CoreException.Cancelled

val Track.artistLine: String get() = artists.joinToString(", ") { it.name }

fun formatTime(s: Double): String {
    if (!s.isFinite() || s < 0) return "0:00"
    val t = s.toLong()
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
}

/** YouTube thumbnail links take a size; ask for one close to what's drawn. */
fun sized(url: String?, px: Int): String? {
    url ?: return null
    // A few fixed sizes, so a cover seen small in one list is reused in the next.
    val step = SIZES.firstOrNull { it >= px } ?: SIZES.last()
    return SIZE_PART.replace(url, "=w$step-h$step")
}

/** The cover itself, whatever size was asked for. */
fun unsized(url: String): String = SIZE_PART.replace(url, "")

private val SIZE_PART = Regex("=w\\d+-h\\d+")
private val SIZES = intArrayOf(64, 120, 226, 400, 544, 800, 1080)
