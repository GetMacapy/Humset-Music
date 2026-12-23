package local.humset.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
 * Bends the picture inward along the rim the way a thick, polished edge does, splits the
 * colors slightly where it bends most, and catches light on two opposite corners.
 */
private const val LENS = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float bevel;
uniform float depth;
uniform float px;
uniform float shine;
uniform float vivid;
layout(color) uniform half4 tint;

float box(float2 p) {
    float2 h = size * 0.5;
    float2 q = abs(p - h) - h + radius;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

half4 main(float2 p) {
    float d = -box(p);
    if (d < -1.0) return half4(0.0);
    float2 g = float2(box(p + float2(1.0, 0.0)) - box(p - float2(1.0, 0.0)),
                      box(p + float2(0.0, 1.0)) - box(p - float2(0.0, 1.0)));
    float2 n = g / max(length(g), 0.001);
    float t = clamp(1.0 - d / bevel, 0.0, 1.0);
    float2 bend = -n * depth * (1.0 - sqrt(max(0.0, 1.0 - t * t)));
    half4 mid = content.eval(p + bend);
    // Premultiplied: where the content is see-through, so is the glass, and what lies behind shows.
    half3 c = half3(content.eval(p + bend * 1.12).r, mid.g, content.eval(p + bend * 0.88).b);
    half o = mid.a;
    half grey = dot(c, half3(0.2126, 0.7152, 0.0722));
    c = clamp(mix(half3(grey), c, vivid), 0.0, 1.0);
    c = c * (1.0 - tint.a) + tint.rgb * tint.a;
    o = o * (1.0 - tint.a) + tint.a;
    float facing = abs(dot(n, float2(-0.55, -0.835)));
    float rim = smoothstep(0.9 * px, 0.0, abs(d - 0.5 * px));
    float glow = t * t * t * 0.04;
    half lit = half((rim * (0.07 + 0.34 * pow(facing, 4.0)) + glow * facing) * shine);
    c += half3(lit);
    o += lit;
    half a = clamp(d + 0.5, 0.0, 1.0);
    o = clamp(o, 0.0, 1.0);
    return half4(min(clamp(c, 0.0, 1.0), half3(o)) * a, o * a);
}
"""

@RequiresApi(33)
private fun lens(w: Float, h: Float, radius: Float, blur: Float, bevel: Float, depth: Float, px: Float, shine: Float, tint: Color): RenderEffect {
    val s = RuntimeShader(LENS)
    s.setFloatUniform("size", w, h)
    s.setFloatUniform("radius", radius)
    s.setFloatUniform("bevel", bevel)
    s.setFloatUniform("depth", depth)
    s.setFloatUniform("px", px)
    s.setFloatUniform("shine", shine)
    s.setFloatUniform("vivid", 1.3f)
    s.setColorUniform("tint", android.graphics.Color.valueOf(tint.red, tint.green, tint.blue, tint.alpha))
    return RenderEffect.createChainEffect(
        RenderEffect.createRuntimeShaderEffect(s, "content"),
        RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
    )
}

/**
 * Glass floating over the app. Android 13 and later get the full material, 12 gets blur
 * without the bent edge, and older versions a tinted panel that's nearly opaque.
 */
@Composable
fun Modifier.liquidGlass(radius: Dp, tintAlpha: Float = 0.46f, lift: Dp = 18.dp, color: Color? = null, soften: Dp = 9.dp): Modifier {
    val backdrop = LocalBackdrop.current
    val palette = LocalPalette.current
    val style = LocalPrefs.current.glass
    val shape = RoundedCornerShape(radius)
    val body = color ?: LocalTint.current.base
    val raised = this.then(
        if (lift > 0.dp) Modifier.shadow(lift, shape, clip = false, ambientColor = Color.Black.copy(alpha = if (palette.dark) 0.5f else 0.16f), spotColor = Color.Black.copy(alpha = if (palette.dark) 0.6f else 0.22f)) else Modifier,
    )
    if (backdrop == null || style == GlassStyle.SOLID || Build.VERSION.SDK_INT < 31) {
        return raised.clip(shape).background(color ?: palette.raised).background(body.copy(alpha = 0.35f))
    }
    var at by remember { mutableStateOf(Offset.Zero) }
    val liquid = style == GlassStyle.LIQUID
    return raised
        .onGloballyPositioned { at = it.positionInRoot() }
        .then(if (Build.VERSION.SDK_INT < 33) Modifier.clip(shape) else Modifier)
        .drawWithCache {
            val layer = obtainGraphicsLayer()
            val r = radius.toPx().coerceAtMost(size.minDimension / 2)
            val blur = (if (liquid) soften else maxOf(26.dp, soften)).toPx()
            // Dark text needs a milkier glass than light text does.
            val milk = if (palette.dark) tintAlpha else (tintAlpha + 0.22f).coerceAtMost(0.84f)
            val tint = body.copy(alpha = if (liquid) milk else (milk + 0.14f).coerceAtMost(0.86f))
            if (size.minDimension > 0f) {
                layer.renderEffect = (
                    if (Build.VERSION.SDK_INT >= 33) {
                        val bevel = (if (liquid) size.minDimension * 0.42f else 1f).coerceAtMost(26.dp.toPx())
                        lens(size.width, size.height, r, blur, bevel, if (liquid) bevel * 1.25f else 0f, 1.dp.toPx(), if (palette.dark) 1f else 1.6f, tint)
                    } else RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)
                    ).asComposeRenderEffect()
            }
            val area = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            onDrawBehind {
                val dx = backdrop.origin.x - at.x
                val dy = backdrop.origin.y - at.y
                layer.record(area) { translate(dx, dy) { drawLayer(backdrop.layer) } }
                drawLayer(layer)
                if (Build.VERSION.SDK_INT < 33) drawRect(tint)
            }
        }
}

/** Clear, unblurred glass whose size and strength change from frame to frame: one shader, reused. */
@RequiresApi(33)
class ClearLens {
    private val s = RuntimeShader(LENS)

    fun effect(w: Float, h: Float, bevel: Float, depth: Float, px: Float, shine: Float, vivid: Float, tint: Color): androidx.compose.ui.graphics.RenderEffect {
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("radius", minOf(w, h) / 2)
        s.setFloatUniform("bevel", bevel)
        s.setFloatUniform("depth", depth)
        s.setFloatUniform("px", px)
        s.setFloatUniform("shine", shine)
        s.setFloatUniform("vivid", vivid)
        s.setColorUniform("tint", android.graphics.Color.valueOf(tint.red, tint.green, tint.blue, tint.alpha))
        return RenderEffect.createRuntimeShaderEffect(s, "content").asComposeRenderEffect()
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
