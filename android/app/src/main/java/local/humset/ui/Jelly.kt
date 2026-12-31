package local.humset.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What makes a piece of glass feel wet. It swells under a finger and glows there, leans after the
 * finger when that moves, and once let go wobbles back while a ripple runs outward through it.
 */
@Stable
class Jelly(private val scope: CoroutineScope, density: Density) {
    private val bulge = with(density) { 3.dp.toPx() }
    private val reach = with(density) { 54.dp.toPx() }
    private val crest = with(density) { 1.7.dp.toPx() }
    private val width = with(density) { 17.dp.toPx() }
    private val run = with(density) { 250.dp.toPx() }
    private val far = with(density) { 90.dp.toPx() }

    private val swell = Animatable(0f, 0.002f)
    private val glow = Animatable(0f)
    private val ring = Animatable(1f)
    private val lean = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)
    private var at by mutableStateOf(Offset.Zero)

    fun press(where: Offset) {
        at = where
        scope.launch { swell.animateTo(1f, spring(0.42f, 620f, 0.002f)) }
        scope.launch { glow.animateTo(1f, tween(130)) }
    }

    /** The finger is at [where], [from] being where it came down. */
    fun follow(where: Offset, from: Offset) {
        at = where
        val d = where - from
        val soft = d * (1f / (1f + d.getDistance() / far))
        scope.launch { lean.animateTo(soft, spring(0.7f, 700f, Offset.VisibilityThreshold)) }
    }

    fun release() {
        scope.launch { swell.animateTo(0f, spring(0.2f, 300f, 0.002f)) }
        scope.launch { glow.animateTo(0f, tween(420)) }
        scope.launch { lean.animateTo(Offset.Zero, spring(0.3f, 280f, Offset.VisibilityThreshold)) }
        ripple()
    }

    /** One ring, running outward from the last touch. */
    fun ripple(where: Offset = at) {
        at = where
        scope.launch { ring.snapTo(0f); ring.animateTo(1f, tween(780, easing = LinearOutSlowInEasing)) }
    }

    /** Stretches toward the finger and gets thinner across, keeping about the same amount of glass. */
    internal fun Modifier.leaning(): Modifier = graphicsLayer {
        val d = lean.value
        if (d == Offset.Zero) return@graphicsLayer
        val x = abs(d.x) / (size.width + far)
        val y = abs(d.y) / (size.height + far)
        scaleX = (1f + x * 0.55f - y * 0.3f)
        scaleY = (1f + y * 0.55f - x * 0.3f)
        translationX = d.x * 0.14f
        translationY = d.y * 0.14f
    }

    /** Touch, wave and glow, in the order the shader's numbers are kept. */
    internal fun write(v: FloatArray, i: Int, margin: Float) {
        val left = 1f - ring.value
        v[i] = at.x + margin; v[i + 1] = at.y + margin
        v[i + 2] = swell.value * bulge; v[i + 3] = reach
        v[i + 4] = if (left > 0.002f) crest * left * left else 0f
        v[i + 5] = ring.value * run; v[i + 6] = width * (1f + ring.value)
        v[i + 7] = glow.value * 0.13f
    }
}

/** Null when less motion was asked for, and then the glass holds still. */
@Composable
fun rememberJelly(density: Density = androidx.compose.ui.platform.LocalDensity.current): Jelly? {
    val scope = rememberCoroutineScope()
    val on = LocalMotion.current
    return remember(on, density) { if (on) Jelly(scope, density) else null }
}

/**
 * Lets [jelly] feel the fingers on this element, without taking the touch from anything inside.
 * With [lean] the whole element also stretches after a finger that moves.
 */
@Composable
fun Modifier.gives(jelly: Jelly?, lean: Boolean = true): Modifier {
    if (jelly == null) return this
    return this
        .then(if (lean) with(jelly) { Modifier.leaning() } else Modifier)
        .pointerInput(jelly) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                jelly.press(down.position)
                try {
                    while (true) {
                        val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        jelly.follow(c.position, down.position)
                    }
                } finally {
                    jelly.release()
                }
            }
        }
}

/**
 * How a drop deforms while it moves: [stretch] is how much longer it is along the way it goes, and
 * swings below zero as it stops, when it is briefly short and tall. [lean] is which way its weight lies.
 */
@Stable
class Sway {
    var stretch by mutableFloatStateOf(0f)
        internal set
    var lean by mutableFloatStateOf(0f)
        internal set
}

/**
 * A [Sway] for something whose place is [at]. [full] is the speed, in the same units per second,
 * at which it is about two thirds of the way to its longest.
 */
@Composable
fun rememberSway(full: Float, at: () -> Float): Sway {
    val sway = remember { Sway() }
    val place by rememberUpdatedState(at)
    val top by rememberUpdatedState(full)
    val motion = LocalMotion.current
    LaunchedEffect(motion) {
        sway.stretch = 0f; sway.lean = 0f
        if (!motion) return@LaunchedEffect
        var was = place()
        while (true) {
            // Asleep until it moves, then one step a frame until it is quiet again.
            snapshotFlow { place() }.first { it != was }
            var last = withFrameNanos { it }
            var fast = 0f
            var ds = 0f
            var dl = 0f
            var quiet = 0
            while (quiet < 8) {
                val t = withFrameNanos { it }
                val dt = ((t - last) / 1e9f).coerceIn(0.001f, 0.034f)
                last = t
                val p = place()
                // Touches come unevenly; a short memory keeps the shape from trembling.
                fast += ((p - was) / dt - fast) * (dt / (dt + 0.018f))
                was = p
                val aim = fast / (abs(fast) + top / 2)
                var s = sway.stretch
                var l = sway.lean
                repeat(4) {
                    val h = dt / 4
                    ds += ((abs(aim) - s) * 520f - ds * 11f) * h; s += ds * h
                    dl += ((aim - l) * 420f - dl * 12f) * h; l += dl * h
                }
                sway.stretch = s; sway.lean = l
                quiet = if (abs(fast) < top * 0.004f && abs(s) + abs(l) < 0.004f && abs(ds) + abs(dl) < 0.05f) quiet + 1 else 0
            }
            sway.stretch = 0f; sway.lean = 0f
        }
    }
    return sway
}
