package local.humset

import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSpec
import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.File
import kotlin.math.abs
import kotlin.math.ln

/**
 * Audio already heard stays on disk, the oldest dropped first, so replaying a song or
 * seeking back costs no network. Nothing is fetched here that isn't being played.
 */
@OptIn(UnstableApi::class)
class AudioCache(private val context: Context, private val settings: Settings) {
    private val headers = object : LinkedHashMap<String, Map<String, String>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>) = size > 64
    }

    // Opened on first use, off the main thread: reading its index would slow the launch.
    private val cache by lazy {
        SimpleCache(
            File(context.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(settings.now.cacheMb * 1024L * 1024L),
            StandaloneDatabaseProvider(context),
        )
    }

    private val factory by lazy {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8_000).setReadTimeoutMs(10_000)
        val withHeaders = ResolvingDataSource.Factory(http) { spec ->
            synchronized(headers) { headers[spec.uri.toString()] }?.let { spec.withAdditionalHeaders(it) } ?: spec
        }
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(withHeaders)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Downloaded files are read as they are; everything else goes through the cache. */
    val sources = DataSource.Factory { DefaultDataSource.Factory(context, factory).createDataSource() }

    fun noteHeaders(url: String, h: Map<String, String>) {
        synchronized(headers) { headers[url] = h }
    }

    /**
     * The same song can come back in another format after a new lookup, and bytes of two
     * formats must never mix: the key carries the format and its length.
     */
    fun key(trackId: String, quality: Quality, url: String): String {
        val u = Uri.parse(url)
        return "$trackId|${quality.name}|${u.getQueryParameter("itag") ?: "?"}|${u.getQueryParameter("clen") ?: "?"}"
    }

    /** The key of a complete copy good enough for [quality], or null. Blocks briefly. */
    fun complete(trackId: String, quality: Quality): String? = runCatching {
        cache.keys.filter { it.startsWith("$trackId|") }
            .filter { quality == Quality.SAVER || it.contains("|HIGH|") }
            .firstOrNull { k ->
                val len = ContentMetadata.getContentLength(cache.getContentMetadata(k))
                len > 0 && cache.isCached(k, 0, len)
            }
    }.getOrNull()

    /** Write a complete copy out to a file. Blocks. */
    fun copy(trackId: String, key: String, to: File) {
        val source = factory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri("humset://saved/$trackId").setKey(key).build())
            val buffer = ByteArray(64 * 1024)
            to.outputStream().use { out ->
                while (true) {
                    val n = source.read(buffer, 0, buffer.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    out.write(buffer, 0, n)
                }
            }
        } finally {
            source.close()
        }
    }

    /** Bytes used. Blocks briefly. */
    fun size(): Long = runCatching { cache.cacheSpace }.getOrDefault(0)

    /** Drops everything but the song that's playing now. Blocks briefly. */
    fun clear(keepTrack: String?) {
        runCatching { cache.keys.filter { keepTrack == null || !it.startsWith("$keepTrack|") }.forEach { cache.removeResource(it) } }
    }
}

/** A link YouTube turns down stays turned down: report it at once, so a fresh one is looked up. */
@OptIn(UnstableApi::class)
class LoadErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (isRefused(info.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(info)

    companion object {
        fun isRefused(e: Throwable?): Boolean =
            generateSequence(e) { it.cause }.take(6).any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode in 400..499 }
    }
}

/**
 * Equalizer, bass and loudness for one audio session. Phones differ in what they offer;
 * an effect the phone lacks is left out, and [available] says whether the equalizer works.
 */
class SoundEffects(private val session: Int) {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var loud: LoudnessEnhancer? = null
    var available = true
        private set

    fun apply(p: Prefs) {
        if (p.eqOn) {
            if (eq == null && available) eq = runCatching { Equalizer(0, session) }.getOrNull().also { available = it != null }
            eq?.let { e ->
                runCatching {
                    val lo = e.bandLevelRange[0].toInt()
                    val hi = e.bandLevelRange[1].toInt()
                    for (b in 0 until e.numberOfBands) {
                        val hz = e.getCenterFreq(b.toShort()) / 1000f
                        e.setBandLevel(b.toShort(), (gainAt(hz, p.eq) * 100).toInt().coerceIn(lo, hi).toShort())
                    }
                    e.enabled = true
                }
            }
        } else {
            runCatching { eq?.enabled = false }
        }
        val wantBass = p.eqOn && p.bass > 0.01f
        if (wantBass && bass == null) bass = runCatching { BassBoost(0, session) }.getOrNull()
        runCatching { bass?.let { if (wantBass) it.setStrength((p.bass * 1000).toInt().toShort()); it.enabled = wantBass } }
        val wantLoud = p.eqOn && p.boost > 0.1f
        if (wantLoud && loud == null) loud = runCatching { LoudnessEnhancer(session) }.getOrNull()
        runCatching { loud?.let { if (wantLoud) it.setTargetGain((p.boost * 100).toInt()); it.enabled = wantLoud } }
    }

    companion object {
        /** The curve between our five points, on a log scale, for whatever bands the phone has. */
        fun gainAt(hz: Float, gains: List<Float>): Float {
            val x = ln(hz.coerceAtLeast(1f))
            val xs = EQ_FREQS.map { ln(it.toFloat()) }
            if (x <= xs.first()) return gains.first()
            if (x >= xs.last()) return gains.last()
            val i = xs.indexOfLast { it <= x }
            val span = xs[i + 1] - xs[i]
            val k = if (abs(span) < 1e-6f) 0f else (x - xs[i]) / span
            return gains[i] + (gains[i + 1] - gains[i]) * k
        }
    }
}
