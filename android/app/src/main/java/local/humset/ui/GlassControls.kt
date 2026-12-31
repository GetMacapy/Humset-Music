package local.humset.ui

import androidx.compose.ui.platform.LocalDensity
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The solid color under a control, which its handle shows magnified once it turns to glass. */
val LocalSurface = staticCompositionLocalOf { Color.Unspecified }

@Composable
fun surface(): Color = LocalSurface.current.takeOrElse { LocalPalette.current.ground }

/** Quick to swell under a finger, softer on the way back. */
private val Swell = spring(0.46f, 520f, 0.001f)
private val Settle = spring(0.6f, 280f, 0.001f)

/**
 * The handle of a slider, switch or picker. Idle it is a solid pill; held, it swells into clear
 * glass that magnifies what lies under it and catches light on its rim, like Apple's controls.
 */
class Knob {
    private val lens = if (Build.VERSION.SDK_INT >= 33) Lens() else null
    private val drops = Drops()

    fun draw(scope: DrawScope, layer: GraphicsLayer, r: Rect, clear: Float, rest: Color, dark: Boolean, lean: Float = 0f, under: DrawScope.() -> Unit): Unit = with(scope) {
        val c = clear.coerceIn(0f, 1f)
        val round = CornerRadius(r.height / 2)
        // A soft shadow that thins out as the handle turns to glass.
        val shade = 1f - c
        for (k in 1..3) {
            val g = k * 1.dp.toPx()
            drawRoundRect(
                Color.Black.copy(alpha = 0.05f * shade), Offset(r.left - g, r.top - g + 1.5.dp.toPx()),
                Size(r.width + 2 * g, r.height + 2 * g), CornerRadius(r.height / 2 + g),
            )
        }
        val lens = lens
        if (lens == null || c < 0.01f) {
            drawRoundRect(if (lens == null) rest.copy(alpha = rest.alpha * (1f - 0.3f * c)) else rest, r.topLeft, r.size, round)
            if (lens == null && c > 0f) drawRoundRect(Color.White.copy(alpha = 0.6f * c), r.topLeft, r.size, round, style = Stroke(1.2.dp.toPx()))
            return@with
        }
        // Room around it, for the end that swells and for its shadow.
        val room = 12.dp.toPx()
        drops.clear()
        drops.add(room, room, r.width, r.height, r.height / 2)
        lens.px = 1.dp.toPx()
        lens.bevel = minOf(r.height * 0.5f, 18.dp.toPx())
        lens.depth = lens.bevel * 0.72f * c
        lens.shine = (if (dark) 1.35f else 2f) * (0.35f + 0.65f * c)
        lens.vivid = 1f + 0.12f * c
        lens.tint = rest.copy(alpha = rest.alpha * (1f - c) + 0.05f * c)
        lens.taper = Offset(lean * 0.14f * c, 0f)
        lens.shade = 0.24f * c
        lens.shadeReach = 10.dp.toPx()
        lens.shadeFall = 3.dp.toPx()
        layer.renderEffect = lens.effect(drops, 0f, null)
        layer.record(IntSize(ceil(r.width + 2 * room).toInt().coerceAtLeast(1), ceil(r.height + 2 * room).toInt().coerceAtLeast(1))) {
            translate(room - r.left, room - r.top) {
                val z = 1f + 0.3f * c
                scale(z, z, r.center) { under() }
            }
        }
        translate(r.left - room, r.top - room) { drawLayer(layer) }
    }
}

/** A switch whose handle turns to glass while your finger is on it. */
@Composable
fun Toggle(on: Boolean, pressed: Boolean = false) {
    val tint = LocalTint.current
    val dark = LocalPalette.current.dark
    val ground = surface()
    val off = veil(0.17f)
    val k by animateFloatAsState(if (on) 1f else 0f, spring(0.7f, 430f), label = "toggle")
    // Even a quick tap lets the handle swell before it slides.
    var swollen by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (pressed) swollen = true else { delay(120); swollen = false }
    }
    val held by animateFloatAsState(if (swollen) 1f else 0f, if (swollen) Swell else Settle, label = "held")
    val knob = remember { Knob() }
    val layer = rememberGraphicsLayer()
    val sway = rememberSway(6f) { k }
    Canvas(Modifier.size(66.dp, 36.dp)) {
        val tw = 62.dp.toPx()
        val th = 28.dp.toPx()
        val track = Rect(Offset((size.width - tw) / 2, (size.height - th) / 2), Size(tw, th))
        val fill = lerp(off, tint.accent, k)
        val paint: DrawScope.() -> Unit = { drawRoundRect(fill, track.topLeft, track.size, CornerRadius(th / 2)) }
        paint()
        val kw = (38.dp + 14.dp * held).toPx() * (1 + 0.16f * sway.stretch)
        val kh = (24.dp + 12.dp * held).toPx() * (1 - 0.14f * sway.stretch)
        val inset = 2.dp.toPx()
        val cx = track.left + inset + kw / 2 + (track.width - 2 * inset - kw) * k
        knob.draw(this, layer, Rect(Offset(cx - kw / 2, size.height / 2 - kh / 2), Size(kw, kh)), held, Color.White, dark, sway.lean) {
            paint()
        }
    }
}

/**
 * A few choices side by side. Tap one, or put a finger on the lit one and slide it: it turns to
 * glass, magnifying the labels it passes over, and settles on the one you let go of.
 */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, now: T, pick: (T) -> Unit) {
    val feel = rememberFeel()
    val dark = LocalPalette.current.dark
    val ground = surface()
    val n = options.size
    val at = options.indexOfFirst { it.first == now }
    val pos = remember { Animatable(at.coerceAtLeast(0).toFloat()) }
    val held = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(at) { if (!dragging && at >= 0) pos.animateTo(at.toFloat(), spring(0.62f, 360f)) }
    val labels = rememberGraphicsLayer()
    val layer = rememberGraphicsLayer()
    val knob = remember { Knob() }
    val hole = remember { Path() }
    val sway = rememberSway(8f) { pos.value }
    val track = veil(0.085f)
    val rest = if (dark) lerp(ground, Color.White, 0.22f) else Color.White
    val choose by rememberUpdatedState(pick)
    val all by rememberUpdatedState(options)

    fun DrawScope.lens(): Rect {
        val pad = 3.dp.toPx()
        val each = (size.width - 2 * pad) / n
        val h = held.value
        val w = (each + 12.dp.toPx() * h) * (1 + 0.16f * sway.stretch)
        val hh = (size.height - 2 * pad + 14.dp.toPx() * h) * (1 - 0.13f * sway.stretch)
        val cx = pad + each * (pos.value + 0.5f)
        return Rect(Offset(cx - w / 2, (size.height - hh) / 2), Size(w, hh))
    }

    Box(
        Modifier.fillMaxWidth().height(40.dp)
            .pointerInput(n) {
                val pad = 3.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val each = (size.width - 2 * pad) / n
                    fun index(x: Float) = ((x - pad) / each - 0.5f).coerceIn(0f, n - 1f)
                    val start = index(down.position.x).roundToInt()
                    val grabbed = abs(start - pos.value) < 0.6f
                    if (grabbed) scope.launch { held.animateTo(1f, Swell) }
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
                    fun finish(i: Int, swing: Boolean) {
                        dragging = false
                        feel.tick()
                        all.getOrNull(i)?.let { choose(it.first) }
                        scope.launch { pos.animateTo(i.toFloat(), spring(0.6f, 360f)) }
                        scope.launch {
                            if (swing) held.animateTo(1f, Swell)
                            delay(90)
                            held.animateTo(0f, Settle)
                        }
                    }
                    if (drag != null && grabbed) {
                        dragging = true
                        var over = start
                        horizontalDrag(drag.id) { c ->
                            c.consume()
                            val x = index(c.position.x)
                            scope.launch { pos.snapTo(x) }
                            val r = x.roundToInt()
                            if (r != over) { over = r; feel.tick() }
                        }
                        finish(over, false)
                    } else if (drag == null && currentEvent.changes.any { it.id == down.id && !it.pressed && !it.isConsumed }) {
                        finish(start, !grabbed)
                    } else {
                        scope.launch { held.animateTo(0f, Settle) }
                    }
                }
            }
            .drawBehind {
                drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
                if (at < 0) return@drawBehind
                knob.draw(this, layer, lens(), held.value, rest, dark, sway.lean) {
                    drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
                    drawLayer(labels)
                }
            },
    ) {
        Row(
            Modifier.fillMaxSize().drawWithContent {
                labels.record { this@drawWithContent.drawContent() }
                if (held.value < 0.02f || at < 0) return@drawWithContent drawLayer(labels)
                // The glass shows its own, magnified copy of the labels under it.
                val r = lens()
                hole.rewind()
                hole.addRoundRect(RoundRect(r, CornerRadius(r.height / 2)))
                clipPath(hole, ClipOp.Difference) { drawLayer(labels) }
            }.padding(3.dp),
        ) {
            options.forEachIndexed { i, (v, label) ->
                val on = v == now
                val c by animateColorAsState(if (on) Ink1 else Ink2, label = label)
                Box(
                    Modifier.weight(1f).fillMaxHeight().semantics {
                        role = Role.RadioButton
                        selected = on
                        onClick(label) { choose(v); true }
                    },
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = sans(13, if (on) FontWeight.SemiBold else FontWeight.Medium, c), maxLines = 1) }
            }
        }
    }
}

/**
 * A slider with a white handle that swells into a lens of glass while you hold it. [change] runs
 * as it moves; [done] once the finger lifts, which is when settings are saved.
 */
@Composable
fun ThinSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, say: String, modifier: Modifier = Modifier, step: Float = 0f,
    done: () -> Unit = {}, change: (Float) -> Unit,
) {
    val tint = LocalTint.current
    val dark = LocalPalette.current.dark
    val ground = surface()
    val track = veil(0.16f)
    val set by rememberUpdatedState(change)
    val end by rememberUpdatedState(done)
    val held = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val feel = rememberFeel()
    val knob = remember { Knob() }
    val layer = rememberGraphicsLayer()
    val span = range.endInclusive - range.start
    val sway = rememberSway(1.6f) { (value - range.start) / span }
    val restPx = with(LocalDensity.current) { 36.dp.toPx() }
    fun at(x: Float, w: Float): Float {
        val rest = restPx
        val v = range.start + ((x - rest / 2) / (w - rest)).coerceIn(0f, 1f) * span
        return if (step > 0) ((v / step).roundToInt() * step).coerceIn(range) else v
    }
    var last by remember { mutableStateOf(value) }
    fun move(v: Float) {
        // A tick at the ends, and on each step of a stepped slider.
        if (v != last && (step > 0 || v == range.start || v == range.endInclusive)) feel.tick()
        last = v
        set(v)
    }
    Canvas(
        modifier.fillMaxWidth().height(44.dp)
            .semantics {
                contentDescription = label
                stateDescription = say
                progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                setProgress { set(it.coerceIn(range)); end(); true }
            }
            .pointerInput(range, step) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val swell = scope.launch { delay(60); held.animateTo(1f, Swell) }
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
                    if (drag != null) {
                        if (!swell.isCompleted) { swell.cancel(); scope.launch { held.animateTo(1f, Swell) } }
                        move(at(drag.position.x, size.width.toFloat()))
                        horizontalDrag(drag.id) { c -> c.consume(); move(at(c.position.x, size.width.toFloat())) }
                        end()
                    } else if (currentEvent.changes.any { it.id == down.id && !it.pressed && !it.isConsumed }) {
                        move(at(down.position.x, size.width.toFloat()))
                        end()
                    }
                    swell.cancel()
                    scope.launch { held.animateTo(0f, Settle) }
                }
            },
    ) {
        val h = held.value
        val t = 6.dp.toPx()
        val mid = size.height / 2
        val rest = 36.dp.toPx()
        val kw = (36.dp + 20.dp * h).toPx() * (1 + 0.22f * sway.stretch)
        val kh = (22.dp + 14.dp * h).toPx() * (1 - 0.16f * sway.stretch)
        val cx = rest / 2 + (size.width - rest) * ((value - range.start) / span).coerceIn(0f, 1f)
        val line: DrawScope.() -> Unit = {
            drawRoundRect(track, Offset(0f, mid - t / 2), Size(size.width, t), CornerRadius(t / 2))
            drawRoundRect(tint.accent, Offset(0f, mid - t / 2), Size(cx, t), CornerRadius(t / 2))
        }
        line()
        knob.draw(this, layer, Rect(Offset(cx - kw / 2, mid - kh / 2), Size(kw, kh)), h, Color.White, dark, sway.lean) { line() }
    }
}
