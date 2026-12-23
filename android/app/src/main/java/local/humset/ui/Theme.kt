package local.humset.ui

import local.humset.Skin
import androidx.compose.foundation.LocalIndication
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings as SystemSettings
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import local.humset.AccentSource
import local.humset.App
import local.humset.BackdropStyle
import local.humset.CornerStyle
import local.humset.Prefs
import local.humset.R
import local.humset.ThemeMode
import local.humset.TypeStyle
import local.humset.sized

// ----- the ground everything sits on -----

/** Ink on a ground, at three strengths that all stay readable (4.5:1 or better). */
@Immutable
data class Palette(
    val dark: Boolean,
    val ground: Color,
    val sheet: Color,
    val raised: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val warn: Color,
    /** The theme's own color, for what you press and what's playing. */
    val accent: Color,
) {
    companion object {
        private val Deep = Color(0xFF111114)

        private fun dark(ground: Long, sheet: Long, raised: Long, accent: Long) = Palette(
            true, Color(ground), Color(sheet), Color(raised),
            Color.White.copy(alpha = 0.96f), Color.White.copy(alpha = 0.66f), Color.White.copy(alpha = 0.52f), Color(0xFFFFB86B), Color(accent),
        )

        private fun light(ground: Long, sheet: Long, raised: Long, accent: Long) = Palette(
            false, Color(ground), Color(sheet), Color(raised),
            Deep, Deep.copy(alpha = 0.74f), Deep.copy(alpha = 0.64f), Color(0xFF9A4A00), Color(accent),
        )

        private val darks = mapOf(
            Skin.HUMSET to dark(0xFF09090B, 0xFF1C1C1E, 0xFF2C2C2E, 0xFF64A8FF),
            Skin.ROSE to dark(0xFF0B090A, 0xFF1E1B1C, 0xFF2E2A2B, 0xFFFF6482),
            Skin.MIDNIGHT to dark(0xFF0A101C, 0xFF141C2C, 0xFF202B40, 0xFF8FB6FF),
            Skin.STARLIGHT to dark(0xFF11100D, 0xFF1E1C18, 0xFF2D2A24, 0xFFEBD3A4),
            Skin.GRAPHITE to dark(0xFF111113, 0xFF1F1F22, 0xFF303034, 0xFFE5E5EA),
            Skin.ALPINE to dark(0xFF0A110D, 0xFF141E18, 0xFF202D25, 0xFF7ED9A0),
            Skin.LAVENDER to dark(0xFF100D17, 0xFF1B1725, 0xFF292338, 0xFFC4A9FF),
            Skin.DESERT to dark(0xFF140F0C, 0xFF211A16, 0xFF312721, 0xFFFFAF87),
        )
        private val lights = mapOf(
            Skin.HUMSET to light(0xFFFFFFFF, 0xFFF7F7F9, 0xFFECECF0, 0xFF0062D6),
            Skin.ROSE to light(0xFFFFFFFF, 0xFFFAF7F8, 0xFFF2ECEE, 0xFFD91C45),
            Skin.MIDNIGHT to light(0xFFF4F7FC, 0xFFFBFCFF, 0xFFE3EAF5, 0xFF23509E),
            Skin.STARLIGHT to light(0xFFFAF7F1, 0xFFFFFDF9, 0xFFEFE9DD, 0xFF7D5A1A),
            Skin.GRAPHITE to light(0xFFF5F5F7, 0xFFFDFDFE, 0xFFE6E6EA, 0xFF2C2C2E),
            Skin.ALPINE to light(0xFFF4F9F5, 0xFFFBFEFC, 0xFFE2EDE5, 0xFF1B6B3C),
            Skin.LAVENDER to light(0xFFF8F6FD, 0xFFFEFDFF, 0xFFEAE4F6, 0xFF6740BF),
            Skin.DESERT to light(0xFFFCF6F2, 0xFFFFFDFB, 0xFFF2E6DE, 0xFFA1461C),
        )

        fun of(skin: Skin, dark: Boolean, black: Boolean): Palette {
            if (!dark) return lights.getValue(skin)
            val p = darks.getValue(skin)
            // On black the panels come down too, so they keep the same distance from the page.
            return if (black) p.copy(ground = Color.Black, sheet = lerp(p.sheet, Color.Black, 0.3f), raised = lerp(p.raised, Color.Black, 0.25f)) else p
        }
    }
}

val LocalPalette = staticCompositionLocalOf { Palette.of(Skin.HUMSET, true, false) }
val LocalPrefs = staticCompositionLocalOf { Prefs() }
/** False when the person, or the phone's accessibility settings, asked for less motion. */
val LocalMotion = staticCompositionLocalOf { true }

val Ink1: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink
val Ink2: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink2
val Ink3: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink3
val Warn: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warn

/** A thin wash of ink, for things that sit a little above the ground. */
@Composable
@ReadOnlyComposable
fun veil(alpha: Float): Color = LocalPalette.current.ink.copy(alpha = alpha)

// ----- cover colors -----

/**
 * A deep base for backgrounds and one accent, for what you press or what's playing.
 */
@Immutable
data class Tint(val base: Color, val accent: Color) {
    /** Text on top of the accent. */
    val onAccent: Color get() = if (contrast(Color(0xFF111114), accent) >= contrast(Color.White, accent)) Color(0xFF111114) else Color.White

    companion object {
        val Fallback = Tint(Color(0xFF121726), Color(0xFF8FB8FF))

        /** The theme's own color, on glass of the same family. */
        fun theme(p: Palette) = Tint(if (p.dark) p.raised else p.sheet, p.accent)

        fun fromHue(hue: Float) = Tint(
            fromHsv(floatArrayOf(hue, 0.55f, 0.13f)), fromHsv(floatArrayOf(hue, 0.5f, 1f)),
        )
    }
}

private fun channel(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
fun Color.luminance(): Double = 0.2126 * channel(red) + 0.7152 * channel(green) + 0.0722 * channel(blue)
fun contrast(a: Color, b: Color): Double {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
}

/** The same color, moved toward the ink only as far as it needs to be read on the ground. */
private fun Color.readableOn(p: Palette): Color {
    val ground = if (p.dark) p.raised else p.ground
    var c = this
    var i = 0
    while (contrast(c, ground) < 4.5 && i < 18) {
        c = lerp(c, if (p.dark) Color.White else Color.Black, 0.08f)
        i++
    }
    return c
}

private fun Tint.on(p: Palette): Tint {
    if (p.dark) return copy(accent = accent.readableOn(p), base = if (p.ground == Color.Black) Color.Black else base)
    val h = hsv(accent.toArgb())
    return Tint(
        base = fromHsv(floatArrayOf(h[0], (h[1] * 0.16f).coerceAtMost(0.12f), 0.97f)),
        accent = fromHsv(floatArrayOf(h[0], h[1].coerceAtLeast(0.6f), 0.72f)).readableOn(p),
    )
}

private fun hsv(c: Int): FloatArray = FloatArray(3).also { android.graphics.Color.colorToHSV(c, it) }
private fun fromHsv(h: FloatArray) = Color(android.graphics.Color.HSVToColor(h))

/** A cover's colors, and the cover itself melted down to a soft wash for backdrops. */
private class CoverLook(val tint: Tint, val wash: ImageBitmap)

private val looks = LruCache<String, CoverLook>(80)

@Composable
private fun rememberLook(url: String?): CoverLook? {
    val context = LocalContext.current
    var look by remember { mutableStateOf(url?.let { looks[it] }) }
    LaunchedEffect(url) {
        if (url == null) { look = null; return@LaunchedEffect }
        looks[url]?.let { look = it; return@LaunchedEffect }
        val req = ImageRequest.Builder(context).data(sized(url, 120)).size(120).allowHardware(false).build()
        val bmp = (context.imageLoader.execute(req) as? SuccessResult)?.image?.toBitmap() ?: return@LaunchedEffect
        look = withContext(Dispatchers.Default) { CoverLook(extract(bmp), wash(bmp)) }.also { looks.put(url, it) }
    }
    return look
}

/**
 * Colors to use for a cover, following the accent setting and the current light or dark ground.
 * [page] is for the player and for albums, which wear their cover's colors with Humset Music's own accent too.
 */
@Composable
fun rememberTint(url: String?, page: Boolean = false): Tint {
    val prefs = LocalPrefs.current
    val palette = LocalPalette.current
    val context = LocalContext.current
    val source = if (page && prefs.accent == AccentSource.HUMSET) AccentSource.COVER else prefs.accent
    val look = rememberLook(if (source == AccentSource.COVER) url else null)
    return remember(look, source, prefs.hue, palette) {
        when (source) {
            AccentSource.HUMSET -> return@remember Tint.theme(palette)
            AccentSource.COVER -> look?.tint ?: Tint.Fallback
            AccentSource.CUSTOM -> Tint.fromHue(prefs.hue)
            AccentSource.WALLPAPER ->
                if (Build.VERSION.SDK_INT >= 31) {
                    val s = dynamicDarkColorScheme(context)
                    Tint(fromHsv(hsv(s.primary.toArgb()).also { it[2] = 0.13f }), s.primary)
                } else Tint.Fallback
        }.on(palette)
    }
}

/**
 * The Mac's recipe: sort the pixels into bins by hue, saturation and brightness. The fullest
 * bin becomes the base, pushed dark enough for white text; the most vivid well-filled one
 * becomes the accent.
 */
private fun extract(bmp: Bitmap): Tint {
    val side = 28
    val small = Bitmap.createScaledBitmap(bmp, side, side, true)
    val px = IntArray(side * side).also { small.getPixels(it, 0, side, 0, 0, side, side) }
    class Bin { var count = 0; var r = 0; var g = 0; var b = 0; var s = 0f; var v = 0f }
    val bins = HashMap<Int, Bin>()
    val h = FloatArray(3)
    for (c in px) {
        android.graphics.Color.colorToHSV(c, h)
        val key = (if (h[1] < 0.18f) 99 else (h[0] / 30).toInt() % 12) * 100 + (h[1] * 3).toInt().coerceAtMost(2) * 10 + (h[2] * 3).toInt().coerceAtMost(2)
        bins.getOrPut(key) { Bin() }.apply { count++; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255; s += h[1]; v += h[2] }
    }
    fun Bin.hsv() = hsv(android.graphics.Color.rgb(r / count, g / count, b / count))
    val d = (bins.values.maxByOrNull { it.count } ?: return Tint.Fallback).hsv()
    val base = fromHsv(floatArrayOf(d[0], (d[1] * 0.9f).coerceAtMost(0.75f), (d[2] * 0.35f).coerceIn(0.08f, 0.2f)))
    val vivid = bins.values.filter { it.count > px.size * 0.015f && it.s / it.count > 0.25f && it.v / it.count > 0.25f }
        .maxByOrNull { it.s / it.count * (it.v / it.count) * kotlin.math.sqrt(it.count.toFloat()) }?.hsv()
    val accent = if (vivid != null) fromHsv(floatArrayOf(vivid[0], vivid[1].coerceIn(0.42f, 0.8f), vivid[2].coerceAtLeast(0.9f)))
    else fromHsv(floatArrayOf(d[0], 0.1f, 0.95f))
    return Tint(base, accent)
}

/**
 * The cover at 32 pixels, blurred here once and stretched when drawn. It looks like a huge
 * blur and costs no more to draw than a picture, on every Android version.
 */
private fun wash(bmp: Bitmap): ImageBitmap {
    val n = 32
    val small = Bitmap.createScaledBitmap(bmp, n, n, true)
    var px = IntArray(n * n).also { small.getPixels(it, 0, n, 0, 0, n, n) }
    repeat(3) {
        for (horizontal in listOf(true, false)) {
            val out = IntArray(n * n)
            for (i in 0 until n) for (j in 0 until n) {
                var r = 0; var g = 0; var b = 0
                for (k in -4..4) {
                    val q = (j + k).coerceIn(0, n - 1)
                    val c = if (horizontal) px[i * n + q] else px[q * n + i]
                    r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255
                }
                val c = (255 shl 24) or (r / 9 shl 16) or (g / 9 shl 8) or (b / 9)
                if (horizontal) out[i * n + j] = c else out[j * n + i] = c
            }
            px = out
        }
    }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}

// ----- type -----

private fun variable(res: Int, vararg weights: Int) = FontFamily(
    weights.map { w -> Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(100f))) },
)

/** One family in two widths, as the Mac does with SF Pro: expanded for titles, normal for text. */
private val Wide = FontFamily(
    listOf(600, 700, 800, 900).map { w ->
        Font(R.font.mona_sans, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(125f)))
    },
)
private val Text = variable(R.font.mona_sans, 400, 500, 600, 700, 800)

/** Titles: wide and heavy, unless the person prefers something quieter. */
@Composable
@ReadOnlyComposable
fun display(size: Int, weight: FontWeight = FontWeight.Bold): TextStyle {
    val style = LocalPrefs.current.type
    return TextStyle(
        fontFamily = when (style) { TypeStyle.LOUD -> Wide; TypeStyle.CLEAN -> Text; TypeStyle.SYSTEM -> FontFamily.Default },
        fontSize = (size * 1.1f).sp, fontWeight = weight,
        letterSpacing = (if (style == TypeStyle.LOUD) (if (size >= 24) -0.025f else -0.01f) else if (size >= 24) -0.022f else -0.014f).em,
        lineHeight = (size * 1.28f).sp,
        color = LocalPalette.current.ink,
    )
}

/** Everything else. */
@Composable
@ReadOnlyComposable
fun sans(size: Int, weight: FontWeight = FontWeight.Normal, color: Color = LocalPalette.current.ink) = TextStyle(
    fontFamily = if (LocalPrefs.current.type == TypeStyle.SYSTEM) FontFamily.Default else Text,
    fontSize = size.sp, fontWeight = weight, color = color, lineHeight = (size * 1.35f).sp,
)

// ----- shape -----

/** A corner radius, following the corner setting. */
@Composable
@ReadOnlyComposable
fun corner(base: Dp): Dp = when (LocalPrefs.current.corners) {
    CornerStyle.SHARP -> base * 0.2f
    CornerStyle.SOFT -> base
    CornerStyle.ROUND -> base * 1.7f
}

// ----- theme -----

@Composable
fun HumsetTheme(content: @Composable () -> Unit) {
    val prefs by App.instance.settings.flow.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val palette = Palette.of(prefs.skin, prefs.theme == ThemeMode.DARK || prefs.theme == ThemeMode.SYSTEM && systemDark, prefs.black)
    val context = LocalContext.current
    val systemMotion = remember { SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    CompositionLocalProvider(LocalPrefs provides prefs, LocalMotion provides (prefs.motion && systemMotion)) {
        PaletteTheme(palette, content)
    }
}

/** Applies one palette, also to the Material parts. The player screen uses this to stay dark. */
@Composable
fun PaletteTheme(p: Palette, content: @Composable () -> Unit) {
    val scheme = if (p.dark) {
        darkColorScheme(
            primary = p.ink, onPrimary = p.ground, background = p.ground, surface = p.sheet, surfaceContainer = p.sheet,
            surfaceContainerHigh = p.raised, surfaceContainerLow = p.sheet, onSurface = p.ink, onBackground = p.ink, onSurfaceVariant = p.ink2,
        )
    } else {
        lightColorScheme(
            primary = p.ink, onPrimary = p.ground, background = p.ground, surface = p.sheet, surfaceContainer = p.sheet,
            surfaceContainerHigh = p.raised, surfaceContainerLow = p.sheet, onSurface = p.ink, onBackground = p.ink, onSurfaceVariant = p.ink2,
        )
    }
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme) { CompositionLocalProvider(LocalIndication provides SoftPress, content = content) }
    }
}

// ----- motion -----

/**
 * A number running 0 to 1 over and over while [running]. Read it while drawing, not while
 * composing, so only the drawing repeats. [stepMs] slows the updates for things that barely move.
 */
@Composable
fun rememberPhase(running: Boolean, periodMs: Int, stepMs: Int = 0): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running, periodMs) {
        if (!running) return@LaunchedEffect
        var last = withFrameMillis { it }
        while (true) {
            if (stepMs > 0) delay(stepMs.toLong())
            withFrameMillis { now ->
                phase.floatValue = (phase.floatValue + (now - last).toFloat() / periodMs) % 1f
                last = now
            }
        }
    }
    return phase
}

// ----- surfaces -----

/** What pages lie on: neutral with the clean background, else the cover's base color. */
val Room: Color
    @Composable @ReadOnlyComposable get() = if (LocalPrefs.current.backdrop == BackdropStyle.CLEAN) LocalPalette.current.ground else LocalTint.current.base

/** A cover melted down to light at the top of its own page, gone before the songs begin. */
@Composable
fun CoverWash(url: String?, modifier: Modifier) {
    val wash = rememberLook(url)?.wash
    val p = LocalPalette.current
    val ground = Room
    val seen by androidx.compose.animation.core.animateFloatAsState(if (wash != null) 1f else 0f, tween(500), label = "wash")
    Canvas(modifier.clipToBounds()) {
        if (wash == null) return@Canvas
        drawImage(
            wash, dstOffset = IntOffset((-size.width * 0.2f).toInt(), (-size.height * 0.2f).toInt()),
            dstSize = IntSize((size.width * 1.4f).toInt(), (size.height * 1.4f).toInt()),
            alpha = seen * if (p.dark) 0.62f else 0.5f, colorFilter = Vivid, filterQuality = FilterQuality.High,
        )
        drawRect(Brush.verticalGradient(0f to ground.copy(alpha = 0.15f), 0.45f to ground.copy(alpha = 0.4f), 1f to ground))
    }
}

private val Vivid = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.35f) })

/** The Mac's room: the cover's base color, the cover itself melted over it, one light from the top corner. */
@Composable
fun AmbientBackdrop(url: String?, tint: Tint, strength: Float = 1f, player: Boolean = false, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val style = LocalPrefs.current.backdrop
    if (style == BackdropStyle.PLAIN || (style == BackdropStyle.CLEAN && !player)) {
        Box(modifier.fillMaxSize().background(if (p.dark || style == BackdropStyle.CLEAN) p.ground else tint.base))
        return
    }
    val wash = rememberLook(url)?.wash
    val base by animateColorAsState(tint.base, tween(1200), label = "base")
    val accent by animateColorAsState(tint.accent, tween(1200), label = "accent")
    // Slow enough that twelve steps a second look smooth.
    val drift = rememberPhase(player && style == BackdropStyle.AURORA && LocalMotion.current, 40_000, 80)
    val k = strength * if (p.dark) 1f else 0.5f
    Canvas(modifier.fillMaxSize()) {
        // There and back again, so the loop has no seam.
        val d = 0.5f - 0.5f * kotlin.math.cos(drift.value * 2 * Math.PI).toFloat()
        drawRect(base)
        if (wash != null) {
            // Larger than the screen, so only the soft middle shows.
            val w = size.width * 1.5f
            val h = size.height * 1.3f
            drawImage(
                wash, dstOffset = IntOffset((-size.width * (0.1f + 0.3f * d)).toInt(), (-size.height * 0.15f).toInt()), dstSize = IntSize(w.toInt(), h.toInt()),
                alpha = (0.5f * k).coerceIn(0f, 0.85f), colorFilter = Vivid, filterQuality = FilterQuality.High,
            )
        }
        drawRect(
            Brush.radialGradient(
                listOf(accent.copy(alpha = (0.2f * k).coerceAtMost(1f)), Color.Transparent),
                center = Offset(size.width * (1f - 0.5f * d), 0f), radius = size.maxDimension * 0.75f,
            ),
        )
        val shade = if (p.dark) Color.Black else p.ground
        drawRect(Brush.verticalGradient(listOf(shade.copy(alpha = 0.18f), shade.copy(alpha = if (p.ground == Color.Black) 0.85f else 0.6f))))
    }
}

/** A quiet fill, a little lighter than what it sits on. The floating glass is [liquidGlass]. */
@Composable
@ReadOnlyComposable
fun Modifier.glass(shape: Shape, alpha: Float = 0.09f): Modifier = background(LocalPalette.current.ink.copy(alpha = alpha), shape)
