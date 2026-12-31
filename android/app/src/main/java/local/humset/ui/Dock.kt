package local.humset.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import local.humset.GlassStyle

private val BAR = 60.dp
private val MINI = 58.dp
private val GAP = 8.dp
private val SMALL = 52.dp

/** How far everything above the dock comes down when it is folded. */
val FOLD_DROP = MINI + GAP + BAR - SMALL

/**
 * Whether the tabs are folded away. Reading on folds them, so the page gets the room; scrolling
 * back even a little, or reaching the top, brings them out again.
 */
@Stable
class Fold(private val density: Density) : NestedScrollConnection {
    var on by mutableStateOf(false)
    private var run = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y > 0.5f) { on = false; run = 0f }
        val dy = consumed.y
        if (dy != 0f) {
            run = if (run * dy < 0) dy else run + dy
            with(density) {
                if (run < -(56.dp.toPx())) on = true
                if (run > 28.dp.toPx()) on = false
            }
        }
        return Offset.Zero
    }
}

@Composable
fun rememberFold(): Fold {
    val density = LocalDensity.current
    return remember(density) { Fold(density) }
}

/** 0 with the tabs out, 1 with them folded, and everything in between on the way. */
@Composable
fun foldState(on: Boolean): State<Float> =
    animateFloatAsState(if (on) 1f else 0f, if (LocalMotion.current) spring(0.66f, 270f) else snap(), label = "fold")

/** Where the dock's three pieces are while it is folded by [fold], in pixels. */
private class DockPlan(d: Density, val w: Float, fold: Float, playing: Boolean, val ends: Boolean) {
    // The spring swings past both ends; only a hint of that may show, or the bar would leave the screen.
    private val t = if (fold > 1f) 1f + (fold - 1f) * 0.22f else if (fold < 0f) fold * 0.22f else fold
    val small = with(d) { SMALL.toPx() }
    val gap = with(d) { GAP.toPx() }
    private val barH = with(d) { BAR.toPx() }
    private val miniH = with(d) { MINI.toPx() }
    val h = barH + if (playing) miniH + gap else 0f
    val tabW = lerp(w, small, t)
    val tabH = lerp(barH, small, t)
    val miniX = lerp(0f, small + gap, t)
    val miniY = lerp(h - barH - gap - miniH, h - small, t)
    val miniW = lerp(w, w - (small + gap) * if (ends) 2 else 1, t)
    val miniHeight = lerp(miniH, small, t)
}

/**
 * The mini player over the tabs. Folded, the tabs become one round button and the mini player
 * moves down beside it, with Search at the other end. All three are one body of glass: they run
 * together on the way and come apart again like drops.
 */
@Composable
fun FoldingDock(tabs: List<BarItem>, on: Int, search: Int, playing: Boolean, shown: Boolean, folded: Boolean, fold: State<Float>, unfold: () -> Unit, open: () -> Unit, pick: (Int) -> Unit) {
    val moving by remember { derivedStateOf { fold.value > 0.01f } }
    val out by remember { derivedStateOf { fold.value < 0.35f } }
    val ends = on != search
    val motion = LocalMotion.current
    // The mini player's glass rises out of the tabs when the first song starts.
    val rise = animateFloatAsState(if (shown && playing) 1f else 0f, if (motion) spring(0.62f, 240f) else snap(), label = "rise")
    val jelly = rememberJelly()
    val pose = remember { BarPose() }
    val swipe = remember { Animatable(0f) }
    val sway = rememberSway(with(LocalDensity.current) { 1400.dp.toPx() }) { swipe.value }
    val picture = rememberGraphicsLayer()
    val pool = remember(picture) { Pool(picture) }
    val full = LocalPrefs.current.glass == GlassStyle.LIQUID && motion
    Layout(
        modifier = Modifier.gives(jelly, lean = false),
        content = {
            Box(
                Modifier.onGloballyPositioned { pool.origin = it.positionInRoot() }
                    .drawWithContent { picture.record { this@drawWithContent.drawContent() }; drawLayer(picture) }
                    .liquidPool(jelly = jelly) { d, size ->
                        with(d) {
                            val t = fold.value
                            val p = DockPlan(d, size.width, t, playing, ends)
                            val r = 30.dp.toPx()
                            // The bar gives a little when the lens is pulled past its end, as its icons do.
                            val pull = pose.pull.value * (1 - t).coerceIn(0f, 1f)
                            val s = 1 + 0.022f * pose.lift.value * (1 - t).coerceIn(0f, 1f)
                            val bw = p.tabW * (s + abs(pull) * 0.035f)
                            val bh = p.tabH * (s - abs(pull) * 0.05f)
                            add((p.tabW - bw) / 2 + pull * 9.dp.toPx(), p.h - p.tabH + (p.tabH - bh) / 2, bw, bh, r)
                            val up = rise.value
                            if (up > 0.01f) {
                                val go = swipe.value
                                val wide = p.miniW * (0.7f + 0.3f * up) * (1 + sway.stretch * 0.03f)
                                val high = p.miniHeight * up.coerceAtLeast(0.02f) * (1 - sway.stretch * 0.1f)
                                val y = lerp(p.h - p.tabH, p.miniY, up)
                                add(p.miniX + (p.miniW - wide) / 2 + go * 0.12f, y + (p.miniHeight * up - high) / 2, wide, high, 29.dp.toPx())
                            }
                            if (ends && t > 0.01f) {
                                val k = p.small * (0.8f + 0.2f * t)
                                add(p.w - p.small + (p.small - k) / 2, p.h - p.small + (p.small - k) / 2, k, k, r)
                            }
                            // Apart at rest; the faster it changes, the more the pieces cling to each other.
                            if (full) melt = 30.dp.toPx() * maxOf(sin(t.coerceIn(0f, 1f) * PI).toFloat(), sin(up.coerceIn(0f, 1f) * PI).toFloat())
                        }
                    },
            )
            Box { if (out) GlassBar(tabs, on, pose = pose, pool = pool, pick = pick) }
            Box { if (moving) RoundPiece(tabs[on], "Show tabs", true, unfold) }
            Box { if (moving && ends) RoundPiece(tabs[search], tabs[search].label, false) { pick(search) } }
            Box {
                androidx.compose.animation.AnimatedVisibility(shown && playing, enter = fadeIn(), exit = fadeOut()) {
                    MiniPlayer(folded, Modifier.fillMaxSize(), glass = false, dx = swipe, open = open)
                }
            }
        },
    ) { (glass, bar, tab, find, mini), c ->
        val t = fold.value
        val p = DockPlan(this, c.maxWidth.toFloat(), t, playing, ends)
        val w = c.maxWidth
        val h = p.h.roundToInt()
        fun fix(a: Float, b: Float) = Constraints.fixed(a.roundToInt().coerceAtLeast(1), b.roundToInt().coerceAtLeast(1))
        val g = glass.measure(Constraints.fixed(w, h))
        val b = bar.measure(Constraints.fixed(w, BAR.roundToPx()))
        val a = tab.measure(fix(p.small, p.small))
        val s = find.measure(fix(p.small, p.small))
        val m = mini.measure(fix(p.miniW, p.miniHeight))
        layout(w, h) {
            g.place(0, 0)
            // It sets off from its own place among the tabs, and shows only once the cover has gone past.
            val left = 1 - t.coerceIn(0f, 1f)
            a.placeWithLayer((w * (on + 0.5f) / tabs.size - p.small / 2).times(left * left).roundToInt(), h - a.height) { alpha = ((t - 0.5f) / 0.4f).coerceIn(0f, 1f) }
            if (t < 0.35f) b.placeWithLayer(0, h - b.height) { alpha = (1 - t * 3.2f).coerceIn(0f, 1f) }
            s.placeWithLayer(w - s.width, h - s.height) {
                alpha = ((t - 0.35f) / 0.5f).coerceIn(0f, 1f)
                val k = 0.6f + 0.4f * t
                scaleX = k; scaleY = k
            }
            m.place(p.miniX.roundToInt(), p.miniY.roundToInt())
        }
    }
}

/** One round button on the dock's glass. */
@Composable
private fun RoundPiece(item: BarItem, label: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxSize().pressable(scaleTo = 0.88f, haptic = true, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(if (on) item.iconOn else item.icon, label, tint = if (on) LocalTint.current.accent else Ink1, modifier = Modifier.size(25.dp))
    }
}
