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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.graphics.layer.GraphicsLayer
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
private val FOLLOW = spring<Float>(0.78f, 820f)
private val SETTLE = spring<Float>(0.6f, 360f)

/** The parts of a [GlassBar]'s movement that its glass has to follow when someone else draws that glass. */
@Stable
class BarPose {
    val lift = Animatable(0f)
    val pull = Animatable(0f)
}

/** Glass drawn by a parent for several parts at once: [layer] is a picture of it, [origin] where it starts. */
@Stable
class Pool(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

/**
 * A floating strip of glass with a few labelled icons and a lens over the one that's on.
 * Touch it and the lens lifts out of the strip, magnifies what it passes over and follows the
 * finger, longer the faster it goes; let go and it swings onto the nearest icon, which is then
 * picked. [upright] stands the strip on its end, for wide screens. With a [pool] the strip has no
 * glass of its own and lies on the one it is given.
 */
@Composable
fun GlassBar(
    items: List<BarItem>, on: Int, modifier: Modifier = Modifier, tabs: Boolean = true, upright: Boolean = false,
    pose: BarPose = remember { BarPose() }, pool: Pool? = null, pick: (Int) -> Unit,
) {
    val feel = rememberFeel()
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val picked by rememberUpdatedState(pick)
    val current by rememberUpdatedState(on)
    val count = items.size

    val pos = remember { Animatable(on.coerceAtLeast(0).toFloat()) }
    val lift = pose.lift
    val pull = pose.pull
    val sway = rememberSway(9f) { pos.value }
    val jelly = if (pool == null) rememberJelly() else null
    var held by remember { mutableStateOf(false) }
    val seen = animateFloatAsState(if (on >= 0 || held) 1f else 0f, label = "seen")
    LaunchedEffect(on) { if (on >= 0 && !held) scope.launch { pos.animateTo(on.toFloat(), SETTLE) } }

    val backdrop = LocalBackdrop.current
    val style = LocalPrefs.current.glass
    val accent = LocalTint.current.accent
    val ink = Ink1.copy(alpha = 0.8f)
    val veil = veil(0.13f)
    val edge = veil(0.4f)
    val dark = LocalPalette.current.dark
    val strip = rememberGraphicsLayer()
    val lit = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }

    /** The lens right now: bigger when lifted, longer and flatter the faster it moves, and the other way as it stops. */
    fun DrawScope.lens(): Rect {
        val pad = PAD.toPx()
        val long = if (upright) size.height else size.width
        val across = if (upright) size.width else size.height
        val each = (long - 2 * pad) / count
        val up = lift.value
        val s = sway.stretch
        val w = (each + (if (upright) 8.dp else 14.dp).toPx() * up) * (1 + 0.3f * s)
        val h = (across - 2 * pad + (if (upright) 14.dp else 24.dp).toPx() * up) * (1 - (0.1f + 0.12f * up.coerceIn(0f, 1f)) * s)
        // Past the ends of the strip it may stick out a little, but never off the screen.
        val out = 5.dp.toPx() * up
        val x = (pad + each * (pos.value + 0.5f)).coerceIn(w / 2 - out, (long - w / 2 + out).coerceAtLeast(w / 2 - out))
        return if (upright) Rect(Offset((across - h) / 2, x - w / 2), Size(h, w)) else Rect(Offset(x - w / 2, (across - h) / 2), Size(w, h))
    }
    fun round(r: Rect) = minOf(r.width, r.height) / 2

    Box(
        modifier.then(if (upright) Modifier.width(76.dp).height(PAD * 2 + 64.dp * count) else Modifier.fillMaxWidth().height(60.dp))
            .gives(jelly, lean = false)
            .pointerInput(count, motion, upright) {
                val pad = PAD.toPx()
                awaitEachGesture {
                    // Taken before the icons see it; they keep their own clicks for TalkBack and keyboards.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val each = ((if (upright) size.height else size.width) - 2 * pad) / count
                    val last = (count - 1).toFloat()
                    fun aim(p: Offset) = ((if (upright) p.y else p.x) - pad) / each - 0.5f
                    /** How far the finger is off the strip, sideways to it. */
                    fun off(p: Offset) = if (upright) maxOf(-p.x, p.x - size.width) else maxOf(-p.y, p.y - size.height)
                    var over = aim(down.position).roundToInt().coerceIn(0, count - 1)
                    val hidden = seen.value < 0.05f
                    held = true
                    feel.tick()
                    val start = aim(down.position).coerceIn(0f, last)
                    scope.launch { if (hidden) pos.snapTo(start) else pos.animateTo(start, FOLLOW) }
                    if (motion) scope.launch { lift.animateTo(1f, spring(0.48f, 460f)) }
                    var chosen = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) { chosen = true; break }
                            // Sliding well away from the strip lets go without picking.
                            if (off(change.position) > 96.dp.toPx()) break
                            val raw = aim(change.position)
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
                        scope.launch { pull.animateTo(0f, spring(0.34f, 320f)) }
                        scope.launch {
                            // Even a quick tap shows the lens arriving before it sinks back.
                            delay(if (chosen) 130 else 0)
                            if (!held) lift.animateTo(0f, spring(0.58f, 260f))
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
                val p = pull.value
                val s = 1 + 0.022f * lift.value
                val long = s + abs(p) * 0.035f
                val across = s - abs(p) * 0.05f
                scaleX = if (upright) across else long
                scaleY = if (upright) long else across
                if (upright) translationY = p * 9.dp.toPx() else translationX = p * 9.dp.toPx()
            }
            .onGloballyPositioned { at = it.positionInRoot() },
    ) {
        if (pool == null) {
            Box(
                Modifier.fillMaxSize()
                    .drawWithContent { strip.record { this@drawWithContent.drawContent() }; drawLayer(strip) }
                    .liquidGlass(30.dp, jelly = jelly),
            )
        }
        // The icons, except where the lens shows its own copy of them.
        val hole = remember { Path() }
        val faces: @Composable (Modifier, @Composable (Modifier) -> Unit) -> Unit = { m, all ->
            if (upright) Column(m) { all(Modifier.weight(1f).fillMaxWidth()) } else Row(m) { all(Modifier.weight(1f).fillMaxHeight()) }
        }
        faces(
            Modifier.fillMaxSize().drawWithContent {
                if (seen.value < 0.99f) return@drawWithContent drawContent()
                val r = lens()
                hole.rewind()
                hole.addRoundRect(RoundRect(r, CornerRadius(round(r))))
                clipPath(hole, ClipOp.Difference) { this@drawWithContent.drawContent() }
            }.padding(PAD),
        ) { m ->
            items.forEachIndexed { i, it ->
                BarFace(
                    it, false, ink,
                    m.clickable(remember { MutableInteractionSource() }, null, role = if (tabs) Role.Tab else Role.Button) { feel.tick(); pick(i) }
                        .then(if (tabs) Modifier.semantics { selected = i == on } else Modifier),
                )
            }
        }
        // The same icons lit up. Only ever seen through the lens.
        faces(Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent { lit.record { this@drawWithContent.drawContent() } }.padding(PAD)) { m ->
            items.forEach { BarFace(it, true, accent, m) }
        }
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val layer = obtainGraphicsLayer()
                val shape = Path()
                val drops = Drops()
                val glass = if (Build.VERSION.SDK_INT >= 33 && style != GlassStyle.SOLID) Lens().also { it.px = 1.dp.toPx(); it.shadeFall = 5.dp.toPx() } else null
                onDrawBehind {
                    val alpha = seen.value
                    if (alpha <= 0.01f) return@onDrawBehind
                    val r = lens()
                    val up = lift.value.coerceIn(0f, 1.2f)
                    shape.rewind()
                    shape.addRoundRect(RoundRect(r, CornerRadius(round(r))))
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
                        scale(zoom, zoom, r.center) {
                            if (pool != null) translate(pool.origin.x - at.x, pool.origin.y - at.y) { drawLayer(pool.layer) } else drawLayer(strip)
                            drawLayer(lit)
                        }
                    }
                    val tint = veil.copy(alpha = veil.alpha * (1 - 0.6f * up.coerceAtMost(1f)))
                    if (glass != null && Build.VERSION.SDK_INT >= 33) {
                        val room = 18.dp.toPx()
                        drops.clear()
                        drops.add(room, room, r.width, r.height, round(r))
                        // The end it is heading for is the heavier one.
                        val lean = sway.lean * 0.13f * up.coerceAtMost(1f)
                        glass.taper = if (upright) Offset(0f, lean) else Offset(lean, 0f)
                        glass.bevel = minOf(r.width, r.height) * 0.36f
                        glass.depth = glass.bevel * 0.62f * up
                        glass.shine = (if (dark) 1.45f else 2f) * up
                        glass.vivid = 1 + 0.18f * up
                        glass.tint = tint
                        glass.shade = 0.3f * up.coerceAtMost(1f)
                        glass.shadeReach = 15.dp.toPx()
                        layer.renderEffect = glass.effect(drops, 0f, null)
                        layer.alpha = alpha
                        layer.record(IntSize(ceil(r.width + 2 * room).toInt().coerceAtLeast(1), ceil(r.height + 2 * room).toInt().coerceAtLeast(1))) {
                            translate(room - r.left, room - r.top) { inside() }
                        }
                        translate(r.left - room, r.top - room) { drawLayer(layer) }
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
