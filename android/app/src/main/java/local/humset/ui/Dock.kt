package local.humset.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt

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
    animateFloatAsState(if (on) 1f else 0f, if (LocalMotion.current) spring(0.8f, 380f) else snap(), label = "fold")

/**
 * The mini player over the tabs. Folded, the tabs become one round button and the mini player
 * moves down beside it, with Search at the other end.
 */
@Composable
fun FoldingDock(tabs: List<BarItem>, on: Int, search: Int, playing: Boolean, shown: Boolean, folded: Boolean, fold: State<Float>, unfold: () -> Unit, open: () -> Unit, pick: (Int) -> Unit) {
    val moving by remember { derivedStateOf { fold.value > 0.01f } }
    val out by remember { derivedStateOf { fold.value < 0.35f } }
    val ends = on != search
    Layout(
        content = {
            Box { if (out) GlassBar(tabs, on, pick = pick) }
            Box { if (moving) RoundPiece(tabs[on], "Show tabs", true, unfold) }
            Box { if (moving && ends) RoundPiece(tabs[search], tabs[search].label, false) { pick(search) } }
            Box {
                androidx.compose.animation.AnimatedVisibility(shown && playing, enter = fadeIn(), exit = fadeOut()) {
                    MiniPlayer(folded, Modifier.fillMaxSize(), open)
                }
            }
        },
    ) { (bar, tab, find, mini), c ->
        val t = fold.value
        val w = c.maxWidth
        val small = SMALL.roundToPx()
        val gap = GAP.roundToPx()
        val barH = BAR.roundToPx()
        val miniH = MINI.roundToPx()
        val h = barH + if (playing) miniH + gap else 0
        fun mix(a: Int, b: Int) = lerp(a.toFloat(), b.toFloat(), t).roundToInt().coerceAtLeast(1)
        val b = bar.measure(Constraints.fixed(w, barH))
        val tabW = mix(w, small)
        val tabH = mix(barH, small)
        val p = tab.measure(Constraints.fixed(tabW, tabH))
        val s = find.measure(Constraints.fixed(small, small))
        val m = mini.measure(Constraints.fixed(mix(w, w - (small + gap) * if (ends) 2 else 1), mix(miniH, small)))
        layout(w, h) {
            p.placeWithLayer(0, h - tabH) { alpha = (t * 4).coerceIn(0f, 1f) }
            if (t < 0.35f) b.placeWithLayer(0, h - barH) { alpha = (1 - t * 3.2f).coerceIn(0f, 1f) }
            s.placeWithLayer(w - small, h - small) {
                alpha = ((t - 0.35f) / 0.5f).coerceIn(0f, 1f)
                val k = 0.6f + 0.4f * t
                scaleX = k; scaleY = k
            }
            m.place(lerp(0f, (small + gap).toFloat(), t).roundToInt(), lerp(0f, (h - small).toFloat(), t).roundToInt())
        }
    }
}

/** One round button of glass. The tab's own one starts as wide as the bar it comes from. */
@Composable
private fun RoundPiece(item: BarItem, label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxSize().pressable(scaleTo = 0.92f, haptic = true, onClick = onClick).liquidGlass(30.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (on) item.iconOn else item.icon, label, tint = if (on) LocalTint.current.accent else Ink1, modifier = Modifier.size(25.dp))
    }
}
