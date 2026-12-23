package local.humset.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import local.humset.GlassStyle

private val PAD = 4.dp
private val FOLLOW = spring<Float>(0.82f, 900f)
private val SETTLE = spring<Float>(0.68f, 420f)

/**
 * A floating strip of glass with a few labelled icons and a lens over the one that's on.
 * Touch it and the lens lifts out of the strip, magnifies what it passes over and follows the
 * finger; let go and it springs onto the nearest icon, which is then picked.
 */
@Composable
fun GlassBar(items: List<BarItem>, on: Int, modifier: Modifier = Modifier, tabs: Boolean = true, pick: (Int) -> Unit) {
    val feel = rememberFeel()
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val picked by rememberUpdatedState(pick)
    val current by rememberUpdatedState(on)
    val count = items.size

    val pos = remember { Animatable(on.coerceAtLeast(0).toFloat()) }
    val lift = remember { Animatable(0f) }
    val pull = remember { Animatable(0f) }
    var held by remember { mutableStateOf(false) }
    val seen = animateFloatAsState(if (on >= 0 || held) 1f else 0f, label = "seen")
    LaunchedEffect(on) { if (on >= 0 && !held) scope.launch { pos.animateTo(on.toFloat(), SETTLE) } }

    val backdrop = LocalBackdrop.current
    val style = LocalPrefs.current.glass
    val accent = LocalTint.current.accent
    val ink = Ink1.copy(alpha = 0.78f)
    val veil = veil(0.13f)
    val edge = veil(0.4f)
    val dark = LocalPalette.current.dark
    val strip = rememberGraphicsLayer()
    val lit = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }

    /** The lens right now: bigger when lifted, longer and flatter the faster it moves. */
    fun DrawScope.lens(): Rect {
        val pad = PAD.toPx()
        val each = (size.width - 2 * pad) / count
        val up = lift.value
        val rush = if (motion) (abs(pos.velocity) * 0.018f).coerceAtMost(0.16f) else 0f
        val w = (each + 14.dp.toPx() * up) * (1 + rush)
        val h = (size.height - 2 * pad + 26.dp.toPx() * up) * (1 - rush * 0.55f)
        // Past the ends of the strip it may stick out a little, but never off the screen.
        val out = 5.dp.toPx() * up
        val x = (pad + each * (pos.value + 0.5f)).coerceIn(w / 2 - out, (size.width - w / 2 + out).coerceAtLeast(w / 2 - out))
        return Rect(Offset(x - w / 2, (size.height - h) / 2), Size(w, h))
    }

    Box(
        modifier.fillMaxWidth().height(60.dp)
            .pointerInput(count, motion) {
                val pad = PAD.toPx()
                awaitEachGesture {
                    // Taken before the icons see it; they keep their own clicks for TalkBack and keyboards.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val each = (size.width - 2 * pad) / count
                    val last = (count - 1).toFloat()
                    fun aim(x: Float) = (x - pad) / each - 0.5f
                    var over = aim(down.position.x).roundToInt().coerceIn(0, count - 1)
                    val hidden = seen.value < 0.05f
                    held = true
                    feel.tick()
                    val start = aim(down.position.x).coerceIn(0f, last)
                    scope.launch { if (hidden) pos.snapTo(start) else pos.animateTo(start, FOLLOW) }
                    if (motion) scope.launch { lift.animateTo(1f, spring(0.62f, 520f)) }
                    var chosen = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) { chosen = true; break }
                            // Sliding well away from the strip lets go without picking.
                            if (change.position.y < -96.dp.toPx() || change.position.y > size.height + 96.dp.toPx()) break
                            val raw = aim(change.position.x)
                            val to = raw.coerceIn(0f, last)
                            scope.launch { pos.animateTo(to, FOLLOW) }
                            if (motion) {
                                val far = raw - to
                                scope.launch { pull.animateTo(far / (1 + abs(far)), FOLLOW) }
                            }
                            val now = to.roundToInt()
                            if (now != over) { over = now; feel.tick() }
                        }
                    } finally {
                        held = false
                        val goal = if (chosen) over else current
                        scope.launch { pull.animateTo(0f, SETTLE) }
                        scope.launch {
                            // Even a quick tap shows the lens arriving before it sinks back.
                            delay(if (chosen) 110 else 0)
                            if (!held) lift.animateTo(0f, spring(0.72f, 320f))
                        }
                        scope.launch {
                            if (goal >= 0) pos.animateTo(goal.toFloat(), SETTLE)
                            val rest = current
                            if (!held && rest >= 0 && rest != goal) pos.animateTo(rest.toFloat(), SETTLE)
                        }
                    }
                    if (chosen) picked(over)
                }
            }
            .graphicsLayer {
                val s = 1 + 0.022f * lift.value
                scaleX = s + abs(pull.value) * 0.03f
                scaleY = s - abs(pull.value) * 0.03f
                translationX = pull.value * 8.dp.toPx()
            }
            .onGloballyPositioned { at = it.positionInRoot() },
    ) {
        Box(
            Modifier.fillMaxSize()
                .drawWithContent { strip.record { this@drawWithContent.drawContent() }; drawLayer(strip) }
                .liquidGlass(30.dp),
        )
        // The icons, except where the lens shows its own copy of them.
        val hole = remember { Path() }
        Row(
            Modifier.fillMaxSize().drawWithContent {
                if (seen.value < 0.99f) return@drawWithContent drawContent()
                val r = lens()
                hole.rewind()
                hole.addRoundRect(RoundRect(r, CornerRadius(r.height / 2)))
                clipPath(hole, ClipOp.Difference) { this@drawWithContent.drawContent() }
            }.padding(PAD),
        ) {
            items.forEachIndexed { i, it ->
                BarFace(
                    it, false, ink,
                    Modifier.weight(1f).fillMaxHeight()
                        .clickable(remember { MutableInteractionSource() }, null, role = if (tabs) Role.Tab else Role.Button) { feel.tick(); pick(i) }
                        .then(if (tabs) Modifier.semantics { selected = i == on } else Modifier),
                )
            }
        }
        // The same icons lit up. Only ever seen through the lens.
        Row(Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent { lit.record { this@drawWithContent.drawContent() } }.padding(PAD)) {
            items.forEach { BarFace(it, true, accent, Modifier.weight(1f).fillMaxHeight()) }
        }
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val layer = obtainGraphicsLayer()
                val shape = Path()
                val glass = if (Build.VERSION.SDK_INT >= 33 && style != GlassStyle.SOLID) ClearLens() else null
                onDrawBehind {
                    val alpha = seen.value
                    if (alpha <= 0.01f) return@onDrawBehind
                    val r = lens()
                    val up = lift.value.coerceIn(0f, 1.2f)
                    shape.rewind()
                    shape.addRoundRect(RoundRect(r, CornerRadius(r.height / 2)))
                    if (up < 0.01f) {
                        drawPath(shape, veil, alpha = alpha)
                        lit.alpha = alpha
                        clipPath(shape) { drawLayer(lit) }
                        return@onDrawBehind
                    }
                    lit.alpha = 1f
                    val zoom = 1 + 0.2f * up
                    val inside: DrawScope.() -> Unit = {
                        if (backdrop != null) translate(backdrop.origin.x - at.x, backdrop.origin.y - at.y) { drawLayer(backdrop.layer) }
                        scale(zoom, zoom, r.center) { drawLayer(strip); drawLayer(lit) }
                    }
                    val tint = veil.copy(alpha = veil.alpha * (1 - 0.55f * up.coerceAtMost(1f)))
                    if (glass != null && Build.VERSION.SDK_INT >= 33) {
                        val bevel = r.height * 0.3f
                        layer.renderEffect = glass.effect(r.width, r.height, bevel, bevel * 0.42f * up, 1.dp.toPx(), (if (dark) 1.5f else 2f) * up, 1 + 0.15f * up, tint)
                        layer.alpha = alpha
                        layer.record(IntSize(ceil(r.width).toInt().coerceAtLeast(1), ceil(r.height).toInt().coerceAtLeast(1))) {
                            translate(-r.left, -r.top) { inside() }
                        }
                        // A soft shadow below, so it reads as lifted off the strip.
                        for (k in 1..4) {
                            val grow = k * 2.dp.toPx() * up
                            drawRoundRect(
                                Color.Black.copy(alpha = 0.055f * up.coerceAtMost(1f) * alpha),
                                Offset(r.left - grow, r.top - grow + 3.dp.toPx() * up), Size(r.width + 2 * grow, r.height + 2 * grow), CornerRadius(r.height / 2 + grow),
                            )
                        }
                        translate(r.left, r.top) { drawLayer(layer) }
                    } else {
                        clipPath(shape) { inside(); drawRect(tint, r.topLeft, r.size) }
                        drawPath(shape, edge, alpha = alpha * up.coerceAtMost(1f), style = Stroke(1.dp.toPx()))
                    }
                }
            },
        )
    }
}

@Composable
private fun BarFace(item: BarItem, on: Boolean, color: Color, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(if (on) item.iconOn else item.icon, null, tint = color, modifier = Modifier.size(23.dp))
        Text(item.label, style = sans(11, if (on) FontWeight.SemiBold else FontWeight.Medium, color), maxLines = 1)
    }
}
