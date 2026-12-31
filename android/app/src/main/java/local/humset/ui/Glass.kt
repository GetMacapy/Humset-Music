package local.humset.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import local.humset.GlassStyle

/**
 * A live picture of what's behind the glass. [capture] goes on the content; anything floating
 * over it can then draw that same content again, blurred and bent. The floating parts must
 * sit outside the captured content, or they'd try to show themselves.
 */
@Stable
class Backdrop(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

/** What the glass here looks through. Null inside ordinary content, where panels are plain fills. */
val LocalBackdrop = compositionLocalOf<Backdrop?> { null }

/** What sheets look through: the page, or the player when that is up. */
val LocalScene = compositionLocalOf<Backdrop?> { null }

@Composable
fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

fun Modifier.capture(b: Backdrop): Modifier = this
    .onGloballyPositioned { b.origin = it.positionInRoot() }
    .drawWithContent {
        b.layer.record { this@drawWithContent.drawContent() }
        drawLayer(b.layer)
    }

/**
 * One body of glass made of up to three rounded pieces, which run together like drops where they
 * come close. Its outline swells under a finger and carries a ripple outward. The rim bends the
 * picture inward the way a thick, polished edge does, splits the colors slightly where it bends
 * most, and catches light from the top left with a fainter echo at the bottom right.
 */
private const val LENS = """
uniform shader content;
uniform float4 pieces[3];
uniform float3 radii;
uniform float count;
uniform float melt;
uniform float2 taper;
uniform float4 touch;
uniform float3 wave;
uniform float glow;
uniform float bevel;
uniform float depth;
uniform float px;
uniform float shine;
uniform float vivid;
uniform float3 shade;
layout(color) uniform half4 tint;

float piece(float2 p, float4 b, float r) {
    float2 o = clamp((p - b.xy) / b.zw, -1.0, 1.0);
    float2 h = b.zw * (1.0 + taper.yx * o.yx);
    r = min(r * (1.0 + taper.x * o.x + taper.y * o.y), min(h.x, h.y));
    float2 q = abs(p - b.xy) - h + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

float join(float a, float b) {
    float h = max(melt - abs(a - b), 0.0) / max(melt, 0.001);
    return min(a, b) - h * h * melt * 0.25;
}

float outline(float2 p) {
    float d = piece(p, pieces[0], radii.x);
    if (count > 1.5) d = join(d, piece(p, pieces[1], radii.y));
    if (count > 2.5) d = join(d, piece(p, pieces[2], radii.z));
    if (touch.z != 0.0 || wave.x != 0.0) {
        float r = length(p - touch.xy);
        float k = r / touch.w;
        float w = (r - wave.y) / wave.z;
        d -= touch.z * exp(-k * k) - wave.x * w * exp(-w * w);
    }
    return d;
}

half4 main(float2 p) {
    float d = -outline(p);
    half dark = 0.0;
    if (d < 0.5 && shade.x > 0.0) {
        float s = clamp(1.0 - outline(p - float2(0.0, shade.z)) / shade.y, 0.0, 1.0);
        dark = half(shade.x * s * s * s);
    }
    if (d < -0.5) return half4(0.0, 0.0, 0.0, dark);

    float t = clamp(1.0 - d / bevel, 0.0, 1.0);
    float2 n = float2(0.0);
    float2 bend = float2(0.0);
    if (t > 0.0) {
        float2 g = float2(outline(p + float2(1.0, 0.0)) + d, outline(p + float2(0.0, 1.0)) + d);
        n = g / max(length(g), 0.001);
        bend = -n * depth * (1.0 - sqrt(max(0.0, 1.0 - t * t)));
    }
    float2 v = p - touch.xy;
    float r = max(length(v), 1.0);
    float crest = 0.0;
    if (wave.x != 0.0) {
        float w = (r - wave.y) / wave.z;
        crest = w * exp(-w * w);
        bend += v / r * crest * wave.x * 6.0;
    }

    half4 mid = content.eval(p + bend);
    half3 c = mid.rgb;
    // Premultiplied: where the content is see-through, so is the glass, and what lies behind shows.
    if (t > 0.0) c = half3(content.eval(p + bend * 1.09).r, mid.g, content.eval(p + bend * 0.91).b);
    half o = mid.a;
    half grey = dot(c, half3(0.2126, 0.7152, 0.0722));
    // The rim gathers color from what it bends, so it is a little more vivid than the middle.
    c = clamp(mix(half3(grey), c, half(vivid + 0.35 * t * t)), 0.0, 1.0);
    half body = tint.a * half(1.0 - 0.28 * t * t);
    c = c * (1.0 - body) + tint.rgb * body;
    o = o * (1.0 - body) + body;

    float facing = dot(n, float2(-0.5, -0.866));
    float key = max(facing, 0.0);
    float echo = max(-facing, 0.0);
    float rim = smoothstep(px, 0.0, abs(d - 0.7 * px));
    float inner = (d - bevel * 0.24) / (bevel * 0.17);
    float lit = rim * (0.09 + 0.52 * key * key * key + 0.3 * echo * echo * echo)
        + exp(-inner * inner) * (0.075 * key * key + 0.045 * echo * echo) + 0.03 * t * t * t;
    lit += crest * wave.x / px * 0.035;
    lit *= shine;
    if (glow > 0.0) {
        float k = r / (touch.w * 1.25);
        lit += glow * exp(-k * k) * (1.0 + 0.8 * t);
    }
    c *= half(1.0 - 0.12 * t * t * echo);
    c += half3(half(lit));
    o = clamp(o + half(max(lit, 0.0)), 0.0, 1.0);
    half a = half(clamp(d + 0.5, 0.0, 1.0));
    return half4(clamp(c, half3(0.0), half3(o)) * a, o * a + dark * (1.0 - a));
}
"""

/** The pieces of one body of glass, in its own pixels, and how eagerly they run together. */
class Drops {
    internal val box = FloatArray(12)
    internal val round = FloatArray(3)
    var count = 0
        private set
    var melt = 0f

    fun clear() { count = 0; melt = 0f }

    fun add(left: Float, top: Float, width: Float, height: Float, radius: Float) {
        if (count == 3 || width <= 0f || height <= 0f) return
        val i = count * 4
        box[i] = left + width / 2; box[i + 1] = top + height / 2; box[i + 2] = width / 2; box[i + 3] = height / 2
        round[count] = minOf(radius, width / 2, height / 2)
        count++
    }

    /** For Android versions without shaders: the same pieces, side by side. */
    internal fun into(path: Path) {
        path.rewind()
        for (i in 0 until count) {
            val (x, y, w, h) = box.slice(i * 4 until i * 4 + 4)
            path.addRoundRect(RoundRect(x - w, y - h, x + w, y + h, CornerRadius(round[i])))
        }
    }
}

/** Everything the shader needs. An effect is only made again when one of its numbers changed. */
@RequiresApi(33)
class Lens(private val blur: Float = 0f) {
    private val s = RuntimeShader(LENS)
    private val soft = if (blur > 0f) RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP) else null
    private val now = FloatArray(41)
    private val was = FloatArray(41)
    private var made: androidx.compose.ui.graphics.RenderEffect? = null

    var bevel = 1f
    var depth = 0f
    var px = 1f
    var shine = 1f
    var vivid = 1f
    var tint = Color.Transparent
    /** How much wider one end is than the other, along x and along y. */
    var taper = Offset.Zero
    var shade = 0f
    var shadeReach = 1f
    var shadeFall = 0f

    fun effect(drops: Drops, margin: Float, jelly: Jelly?): androidx.compose.ui.graphics.RenderEffect {
        val v = now
        for (i in 0 until 12) v[i] = if (i / 4 >= drops.count) 1f else if (i % 4 < 2) drops.box[i] + margin else drops.box[i].coerceAtLeast(0.5f)
        for (i in 0 until 3) v[12 + i] = drops.round[i]
        v[15] = drops.count.toFloat(); v[16] = drops.melt.coerceAtLeast(0f)
        v[17] = taper.x; v[18] = taper.y
        if (jelly != null) jelly.write(v, 19, margin) else { v.fill(0f, 19, 27); v[22] = 1f; v[25] = 1f }
        v[27] = bevel; v[28] = depth; v[29] = px; v[30] = shine; v[31] = vivid
        v[32] = shade; v[33] = shadeReach; v[34] = shadeFall
        v[35] = tint.red; v[36] = tint.green; v[37] = tint.blue; v[38] = tint.alpha
        made?.let { if (v.contentEquals(was)) return it }
        v.copyInto(was)
        s.setFloatUniform("pieces", v.copyOfRange(0, 12))
        s.setFloatUniform("radii", v[12], v[13], v[14])
        s.setFloatUniform("count", v[15])
        s.setFloatUniform("melt", v[16])
        s.setFloatUniform("taper", v[17], v[18])
        s.setFloatUniform("touch", v[19], v[20], v[21], v[22])
        s.setFloatUniform("wave", v[23], v[24], v[25])
        s.setFloatUniform("glow", v[26])
        s.setFloatUniform("bevel", v[27])
        s.setFloatUniform("depth", v[28])
        s.setFloatUniform("px", v[29])
        s.setFloatUniform("shine", v[30])
        s.setFloatUniform("vivid", v[31])
        s.setFloatUniform("shade", v[32], v[33], v[34])
        s.setColorUniform("tint", android.graphics.Color.valueOf(tint.red, tint.green, tint.blue, tint.alpha))
        val lens = RenderEffect.createRuntimeShaderEffect(s, "content")
        return (if (soft != null) RenderEffect.createChainEffect(lens, soft) else lens).asComposeRenderEffect().also { made = it }
    }
}

/** Glass floating over the app, in one rounded piece. With a [jelly] it gives under a finger. */
@Composable
fun Modifier.liquidGlass(
    radius: Dp, tintAlpha: Float = 0.42f, lift: Dp = 18.dp, color: Color? = null, soften: Dp = 8.dp, jelly: Jelly? = null,
): Modifier = liquidPool(tintAlpha, lift, color, soften, jelly) { d, s -> add(0f, 0f, s.width, s.height, with(d) { radius.toPx() }) }

/**
 * Glass floating over the app, in the pieces that [shape] lays out each time it is drawn. Android
 * 13 and later get the full material, 12 gets blur without the bent edge, and older versions a
 * tinted panel that's nearly opaque.
 */
@Composable
fun Modifier.liquidPool(
    tintAlpha: Float = 0.42f, lift: Dp = 18.dp, color: Color? = null, soften: Dp = 8.dp, jelly: Jelly? = null, shape: Drops.(Density, Size) -> Unit,
): Modifier {
    val backdrop = LocalBackdrop.current
    val palette = LocalPalette.current
    val style = LocalPrefs.current.glass
    val body = color ?: LocalTint.current.base
    var at by remember { mutableStateOf(Offset.Zero) }
    val sees = backdrop != null && style != GlassStyle.SOLID && Build.VERSION.SDK_INT >= 31
    val liquid = style == GlassStyle.LIQUID
    return this
        .onGloballyPositioned { at = it.positionInRoot() }
        .drawWithCache {
            val drops = Drops()
            val path = Path()
            val layer = obtainGraphicsLayer()
            val blur = (if (liquid) soften else maxOf(26.dp, soften)).toPx()
            // Dark text needs a milkier glass than light text does.
            val milk = if (palette.dark) tintAlpha else (tintAlpha + 0.22f).coerceAtMost(0.84f)
            val tint = body.copy(alpha = if (liquid) milk else (milk + 0.16f).coerceAtMost(0.86f))
            val room = ceil(maxOf(lift.toPx() * 1.35f, if (jelly != null) 8.dp.toPx() else 0f))
            val shade = if (lift <= 0.dp) 0f else if (palette.dark) 0.42f else 0.17f
            val lens = if (sees && Build.VERSION.SDK_INT >= 33) Lens(blur).also {
                it.px = 1.dp.toPx()
                it.shine = if (palette.dark) 1f else 1.6f
                it.vivid = 1.35f
                it.tint = tint
                it.shade = shade
                it.shadeReach = (lift.toPx() * 1.05f).coerceAtLeast(1f)
                it.shadeFall = lift.toPx() * 0.28f
            } else null
            if (sees && lens == null) layer.renderEffect = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP).asComposeRenderEffect()
            val solid = body.copy(alpha = 0.35f).compositeOver(color ?: palette.raised)
            val edge = Color.White.copy(alpha = if (palette.dark) 0.12f else 0.5f)
            onDrawBehind {
                drops.clear()
                drops.shape(this, size)
                if (drops.count == 0) return@onDrawBehind
                if (lens != null && Build.VERSION.SDK_INT >= 33) {
                    val thin = minOf(drops.box[2], drops.box[3]) * 2
                    lens.bevel = (if (liquid) thin * 0.44f else 1f).coerceIn(1f, 26.dp.toPx())
                    lens.depth = if (liquid) lens.bevel * 1.5f else 0f
                    layer.renderEffect = lens.effect(drops, room, jelly)
                    layer.record(IntSize(ceil(size.width + 2 * room).toInt().coerceAtLeast(1), ceil(size.height + 2 * room).toInt().coerceAtLeast(1))) {
                        backdrop?.let { b -> translate(b.origin.x - at.x + room, b.origin.y - at.y + room) { drawLayer(b.layer) } }
                    }
                    translate(-room, -room) { drawLayer(layer) }
                    return@onDrawBehind
                }
                if (shade > 0f) softShadow(drops, shade)
                drops.into(path)
                if (sees) {
                    layer.record(IntSize(ceil(size.width).toInt().coerceAtLeast(1), ceil(size.height).toInt().coerceAtLeast(1))) {
                        backdrop?.let { b -> translate(b.origin.x - at.x, b.origin.y - at.y) { drawLayer(b.layer) } }
                    }
                    clipPath(path) { drawLayer(layer); drawPath(path, tint) }
                } else drawPath(path, solid)
                drawPath(path, edge, style = Stroke(1.dp.toPx()))
            }
        }
}

private fun DrawScope.softShadow(d: Drops, strength: Float) {
    for (i in 0 until d.count) for (k in 1..5) {
        val g = k * 2.dp.toPx()
        val w = d.box[i * 4 + 2] + g
        val h = d.box[i * 4 + 3] + g
        drawRoundRect(
            Color.Black.copy(alpha = strength * 0.12f), Offset(d.box[i * 4] - w, d.box[i * 4 + 1] - h + 3.dp.toPx()), Size(w * 2, h * 2), CornerRadius(d.round[i] + g),
        )
    }
}

/** Content melting away under the top of the screen: blurred, then fading out, with no bar. */
@Composable
fun Modifier.softEdge(): Modifier {
    val ground = Room
    val backdrop = LocalBackdrop.current
    val solid = LocalPrefs.current.glass == GlassStyle.SOLID
    if (backdrop == null || solid || Build.VERSION.SDK_INT < 31) {
        return background(Brush.verticalGradient(0f to ground.copy(alpha = 0.92f), 0.6f to ground.copy(alpha = 0.7f), 1f to Color.Transparent))
    }
    var at by remember { mutableStateOf(Offset.Zero) }
    return this
        .onGloballyPositioned { at = it.positionInRoot() }
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val layer = obtainGraphicsLayer()
            val blur = 14.dp.toPx()
            layer.renderEffect = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP).asComposeRenderEffect()
            val area = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            onDrawBehind {
                layer.record(area) { translate(backdrop.origin.x - at.x, backdrop.origin.y - at.y) { drawLayer(backdrop.layer) } }
                drawLayer(layer)
                drawRect(ground.copy(alpha = 0.35f))
                drawRect(Brush.verticalGradient(0f to Color.Black, 0.55f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            }
        }
}
