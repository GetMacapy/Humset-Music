package local.humset

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class ThemeMode { SYSTEM, LIGHT, DARK }
/** A matched set of grounds and one accent, each in light and dark. The colors are in Theme.kt. */
enum class Skin { HUMSET, ROSE, MIDNIGHT, STARLIGHT, GRAPHITE, ALPINE, LAVENDER, DESERT }
/** HUMSET is the theme's own color, with the player and albums still lit by their covers. */
enum class AccentSource { HUMSET, COVER, WALLPAPER, CUSTOM }
/** CLEAN keeps pages neutral and lights only the player; the others carry the cover everywhere. */
enum class BackdropStyle { CLEAN, AURORA, GLOW, PLAIN }
enum class TypeStyle { LOUD, CLEAN, SYSTEM }
/** LIQUID bends what is behind it; FROSTED only blurs; SOLID is the lightest to draw. */
enum class GlassStyle { LIQUID, FROSTED, SOLID }
enum class CornerStyle { SHARP, SOFT, ROUND }
enum class RowDensity { COMPACT, COMFORTABLE }
enum class CoverStyle { DECK, FULL, VINYL }
enum class ScrubStyle { WAVE, LINE, BARS }
enum class SwipeAction { NONE, PLAY_NEXT, ADD_TO_QUEUE, FAVORITE, DOWNLOAD }
enum class StartTab { HOME, LIBRARY, SEARCH }
enum class Quality { HIGH, SAVER }
enum class LyricSize { SMALL, MEDIUM, LARGE }
/** HIGHEST asks the screen for its fastest refresh rate; STANDARD keeps 60 Hz to save battery. */
enum class Refresh { HIGHEST, STANDARD }
/** When another app plays sound or a call comes in: PAUSE (and lower the volume for short sounds like directions), or IGNORE and keep playing. */
enum class Focus { PAUSE, IGNORE }

/** Everything a person can set. Immutable, so screens can compare and copy it. */
data class Prefs(
    // Appearance
    val theme: ThemeMode = ThemeMode.DARK,
    val skin: Skin = Skin.HUMSET,
    /** Dark is true black, which OLED screens show by switching off. */
    val black: Boolean = false,
    val accent: AccentSource = AccentSource.HUMSET,
    /** Hue of the custom accent, 0 to 360. */
    val hue: Float = 262f,
    val backdrop: BackdropStyle = BackdropStyle.CLEAN,
    val glass: GlassStyle = GlassStyle.LIQUID,
    val type: TypeStyle = TypeStyle.CLEAN,
    val corners: CornerStyle = CornerStyle.SOFT,
    val density: RowDensity = RowDensity.COMFORTABLE,
    val motion: Boolean = true,
    val haptics: Boolean = true,
    val refresh: Refresh = Refresh.HIGHEST,
    /** The tabs fold into one button beside the mini player while you scroll down. */
    val foldBar: Boolean = true,
    // Player screen
    val cover: CoverStyle = CoverStyle.DECK,
    val scrub: ScrubStyle = ScrubStyle.LINE,
    val seekStep: Int = 10,
    val keepScreenOn: Boolean = false,
    val volumeBar: Boolean = true,
    val lyricSize: LyricSize = LyricSize.MEDIUM,
    val lyricsInLatin: Boolean = false,
    // Browsing
    val startTab: StartTab = StartTab.HOME,
    val showMoods: Boolean = false,
    val showRecent: Boolean = true,
    val swipeRight: SwipeAction = SwipeAction.ADD_TO_QUEUE,
    val swipeLeft: SwipeAction = SwipeAction.FAVORITE,
    // Playback
    val wifiQuality: Quality = Quality.HIGH,
    val mobileQuality: Quality = Quality.HIGH,
    val downloadQuality: Quality = Quality.HIGH,
    val downloadOnWifi: Boolean = true,
    val autoplay: Boolean = true,
    val pauseOnUnplug: Boolean = true,
    val focus: Focus = Focus.PAUSE,
    /** Stop the music when Humset Music is swiped away from recent apps. */
    val stopOnSwipe: Boolean = false,
    /** Add what you play to listening history (and so to Recently played). */
    val keepHistory: Boolean = true,
    /** Download every song you like. */
    val downloadLiked: Boolean = false,
    /** Look for a new version of Humset Music once a day. */
    val checkUpdates: Boolean = true,
    val cacheMb: Int = 512,
    /** Keep running quietly so the paired Mac can start music here. */
    val reachable: Boolean = true,
    // Sound
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val skipSilence: Boolean = false,
    val fadeSecs: Int = 0,
    val eqOn: Boolean = false,
    /** Gain in dB at each of [EQ_FREQS]. */
    val eq: List<Float> = List(EQ_FREQS.size) { 0f },
    /** 0 to 1. */
    val bass: Float = 0f,
    /** Extra loudness in dB, 0 to 10. */
    val boost: Float = 0f,
)

val EQ_FREQS = listOf(60, 230, 910, 3600, 14000)

val EQ_PRESETS: List<Pair<String, List<Float>>> = listOf(
    "Flat" to listOf(0f, 0f, 0f, 0f, 0f),
    "Bass" to listOf(6f, 4f, 0f, 0f, 1f),
    "Vocal" to listOf(-2f, 1f, 4f, 3f, 0f),
    "Bright" to listOf(-1f, 0f, 1f, 4f, 6f),
    "Rock" to listOf(5f, 2f, -1f, 3f, 5f),
    "Electronic" to listOf(5f, 3f, -1f, 2f, 4f),
    "Acoustic" to listOf(3f, 2f, 1f, 3f, 2f),
    "Late night" to listOf(-4f, -1f, 2f, 1f, -2f),
)

/** Keeps [Prefs] on disk as one JSON value. Unknown or broken values fall back to the default. */
class Settings(context: Context) {
    private val disk = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load(context))
    val flow: StateFlow<Prefs> = state
    val now: Prefs get() = state.value
    private val heard = MutableStateFlow(state.value)
    /**
     * What the player follows: the saved settings, or a slider still under a finger. Previews
     * go only here, so dragging a slider changes the sound without redrawing the whole app.
     */
    val sound: StateFlow<Prefs> = heard

    /** All settings as JSON, for a backup. */
    fun export(): JSONObject = JSONObject(write(state.value))

    /** Settings from a backup; anything missing or unknown keeps its default. */
    fun import(o: JSONObject) {
        val p = read(o)
        update { p }
    }

    fun preview(change: (Prefs) -> Prefs) {
        heard.value = change(state.value)
    }

    fun update(change: (Prefs) -> Prefs) {
        val next = change(state.value)
        if (next == state.value) { heard.value = next; return }
        state.value = next
        heard.value = next
        disk.edit().putString("prefs", write(next)).apply()
    }

    private fun load(context: Context): Prefs {
        val text = disk.getString("prefs", null)
        // The one setting that existed before this file.
        val old = Prefs(lyricsInLatin = context.getSharedPreferences("humset", Context.MODE_PRIVATE).getBoolean("lyricsInLatin", false))
        return text?.let { runCatching { read(JSONObject(it)) }.getOrNull() } ?: old
    }

    private fun write(p: Prefs): String = JSONObject().apply {
        put("theme", p.theme.name); put("skin", p.skin.name); put("black", p.black); put("accent", p.accent.name); put("hue", p.hue.toDouble())
        put("backdrop", p.backdrop.name); put("glass", p.glass.name); put("type", p.type.name); put("corners", p.corners.name)
        put("density", p.density.name); put("motion", p.motion); put("haptics", p.haptics); put("refresh", p.refresh.name); put("foldBar", p.foldBar); put("look", LOOK)
        put("cover", p.cover.name); put("scrub", p.scrub.name); put("seekStep", p.seekStep)
        put("keepScreenOn", p.keepScreenOn); put("volumeBar", p.volumeBar); put("lyricSize", p.lyricSize.name); put("lyricsInLatin", p.lyricsInLatin)
        put("startTab", p.startTab.name); put("showMoods", p.showMoods); put("showRecent", p.showRecent)
        put("swipeRight", p.swipeRight.name); put("swipeLeft", p.swipeLeft.name)
        put("wifiQuality", p.wifiQuality.name); put("mobileQuality", p.mobileQuality.name)
        put("downloadQuality", p.downloadQuality.name); put("downloadOnWifi", p.downloadOnWifi)
        put("autoplay", p.autoplay); put("pauseOnUnplug", p.pauseOnUnplug); put("focus", p.focus.name); put("stopOnSwipe", p.stopOnSwipe); put("keepHistory", p.keepHistory); put("downloadLiked", p.downloadLiked); put("checkUpdates", p.checkUpdates); put("cacheMb", p.cacheMb); put("reachable", p.reachable)
        put("speed", p.speed.toDouble()); put("pitch", p.pitch.toDouble()); put("skipSilence", p.skipSilence)
        put("fadeSecs", p.fadeSecs); put("eqOn", p.eqOn); put("eq", JSONArray(p.eq.map { it.toDouble() }))
        put("bass", p.bass.toDouble()); put("boost", p.boost.toDouble())
    }.toString()

    private inline fun <reified T : Enum<T>> JSONObject.pick(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == optString(key) } ?: default

    private fun JSONObject.num(key: String, default: Float, range: ClosedFloatingPointRange<Float>): Float =
        optDouble(key, default.toDouble()).toFloat().let { if (it.isFinite()) it.coerceIn(range) else default }

    private fun read(o: JSONObject): Prefs {
        val d = Prefs()
        val eq = o.optJSONArray("eq")
        return Prefs(
            theme = o.pick("theme", d.theme), skin = o.pick("skin", d.skin),
            // Black used to be a theme of its own.
            black = o.optBoolean("black", o.optString("theme") == "BLACK"), accent = o.pick("accent", d.accent), hue = o.num("hue", d.hue, 0f..360f),
            backdrop = o.pick("backdrop", d.backdrop), glass = o.pick("glass", d.glass), type = o.pick("type", d.type), corners = o.pick("corners", d.corners),
            density = o.pick("density", d.density), motion = o.optBoolean("motion", d.motion), haptics = o.optBoolean("haptics", d.haptics), refresh = o.pick("refresh", d.refresh),
            foldBar = o.optBoolean("foldBar", d.foldBar), volumeBar = o.optBoolean("volumeBar", d.volumeBar),
            cover = o.pick("cover", d.cover), scrub = o.pick("scrub", d.scrub), seekStep = o.optInt("seekStep", d.seekStep).coerceIn(5, 30),
            keepScreenOn = o.optBoolean("keepScreenOn", d.keepScreenOn), lyricSize = o.pick("lyricSize", d.lyricSize),
            lyricsInLatin = o.optBoolean("lyricsInLatin", d.lyricsInLatin),
            startTab = o.pick("startTab", d.startTab), showMoods = o.optBoolean("showMoods", d.showMoods), showRecent = o.optBoolean("showRecent", d.showRecent),
            swipeRight = o.pick("swipeRight", d.swipeRight), swipeLeft = o.pick("swipeLeft", d.swipeLeft),
            wifiQuality = o.pick("wifiQuality", d.wifiQuality), mobileQuality = o.pick("mobileQuality", d.mobileQuality),
            downloadQuality = o.pick("downloadQuality", d.downloadQuality), downloadOnWifi = o.optBoolean("downloadOnWifi", d.downloadOnWifi),
            autoplay = o.optBoolean("autoplay", d.autoplay), pauseOnUnplug = o.optBoolean("pauseOnUnplug", d.pauseOnUnplug),
            focus = o.pick("focus", d.focus), stopOnSwipe = o.optBoolean("stopOnSwipe", d.stopOnSwipe), keepHistory = o.optBoolean("keepHistory", d.keepHistory),
            downloadLiked = o.optBoolean("downloadLiked", d.downloadLiked), checkUpdates = o.optBoolean("checkUpdates", d.checkUpdates),
            cacheMb = o.optInt("cacheMb", d.cacheMb).coerceIn(128, 4096), reachable = o.optBoolean("reachable", d.reachable),
            speed = o.num("speed", d.speed, 0.5f..2f), pitch = o.num("pitch", d.pitch, 0.5f..2f),
            skipSilence = o.optBoolean("skipSilence", d.skipSilence), fadeSecs = o.optInt("fadeSecs", d.fadeSecs).coerceIn(0, 12),
            eqOn = o.optBoolean("eqOn", d.eqOn),
            eq = if (eq != null && eq.length() == EQ_FREQS.size) List(eq.length()) { eq.optDouble(it, 0.0).toFloat().coerceIn(-12f, 12f) } else d.eq,
            bass = o.num("bass", d.bass, 0f..1f), boost = o.num("boost", d.boost, 0f..10f),
        ).let { if (o.optInt("look", 1) < LOOK) it.renewed() else it }
    }

    /** Someone who never chose a style gets the new one; a style that was chosen stays. */
    private fun Prefs.renewed(): Prefs {
        val untouched = accent == AccentSource.COVER && backdrop == BackdropStyle.GLOW && type == TypeStyle.LOUD && corners == CornerStyle.SOFT
        if (!untouched) return this
        val d = Prefs()
        return copy(accent = d.accent, backdrop = d.backdrop, type = d.type, showMoods = d.showMoods)
    }

    private companion object {
        /** Goes up when the default look changes. */
        const val LOOK = 2
    }
}
