package local.humset.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** How things that slide come to rest: quick, with no bounce, and free to change direction on the way. */
fun <T> glide(threshold: T? = null) = spring(Spring.DampingRatioNoBouncy, 420f, threshold)

/**
 * Pages lie on each other like sheets of paper: a deeper one slides in from the right while the
 * one below moves a third as far, and going back is the same the other way round. The back gesture
 * holds the upper page at the finger, so you can look underneath and let go either way.
 */
@Stable
private class Turn(first: Entry) {
    /** One page at rest, or two with the lower one first. */
    var pages by mutableStateOf(listOf(first))
    /** Where the upper page is: 0 covers the lower one, 1 is off the right edge. */
    val x = Animatable(0f, Float.VectorConverter, 0.0006f)
    val fade = Animatable(1f)
    /** Measured while drawing; only the back gesture reads it. */
    var width = 0f
    private var aim = first

    suspend fun go(to: Entry, move: Move, motion: Boolean) {
        val from = aim
        aim = to
        if (from === to && pages.size == 1) return
        if (!motion || move == Move.ACROSS && to !in pages) {
            pages = listOf(to)
            x.snapTo(0f)
            if (from !== to) { fade.snapTo(if (motion) 0f else 0.4f); fade.animateTo(1f, tween(if (motion) 180 else 90)) }
            return
        }
        fade.snapTo(1f)
        if (pages.size < 2 || to !in pages) {
            // Off to the side first, and one frame to build the new page before anything moves.
            if (move == Move.BACK) { x.snapTo(0f); pages = listOf(to, from) } else { x.snapTo(1f); pages = listOf(from, to) }
            repeat(2) { withFrameNanos { } }
        }
        x.animateTo(if (pages.last() === to) 0f else 1f, glide(0.0006f))
        pages = listOf(to)
        x.snapTo(0f)
    }

    /** The finger is pulling the page away; [under] shows below it. */
    suspend fun pull(under: Entry, at: Float) {
        val top = aim
        if (pages.size != 2 || pages[0] !== under) pages = listOf(under, top)
        x.snapTo(at.coerceIn(0f, 1f))
    }

    suspend fun letGo() {
        x.animateTo(0f, glide(0.0006f))
        pages = listOf(aim)
    }
}

/** [under] is the page the back gesture uncovers, or null when there is none or this layer isn't in front. */
@Composable
fun PageStack(top: Entry, under: Entry?, move: () -> Move, back: () -> Unit, content: @Composable (Entry) -> Unit) {
    val motion = LocalMotion.current
    val turn = remember { Turn(top) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(top) { turn.go(top, move(), motion) }
    PredictiveBackHandler(under != null && motion) { events ->
        var start = -1f
        try {
            events.collect { e ->
                if (start < 0f) start = e.touchX
                if (under != null && turn.width > 0f) turn.pull(under, abs(e.touchX - start) / turn.width)
            }
            back()
        } catch (e: CancellationException) {
            scope.launch { turn.letGo() }
            throw e
        }
    }
    Box(Modifier.fillMaxSize().graphicsLayer { turn.width = size.width }) {
        val pages = turn.pages
        pages.forEachIndexed { i, entry ->
            key(entry.id) {
                val two = pages.size == 2
                val upper = i == 1
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            alpha = turn.fade.value
                            if (two) translationX = if (upper) size.width * turn.x.value else -size.width * DRIFT * (1f - turn.x.value)
                        }
                        .drawWithContent {
                            val v = turn.x.value
                            when {
                                !two -> drawContent()
                                upper -> {
                                    val w = 22.dp.toPx()
                                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.26f * (1f - v))), -w, 0f), Offset(-w, 0f), Size(w, size.height))
                                    drawContent()
                                }
                                // Pages are see-through, so the lower one stops where the upper one begins.
                                else -> clipRect(right = (size.width * (v + DRIFT * (1f - v))).coerceAtLeast(0f)) {
                                    this@drawWithContent.drawContent()
                                    drawRect(Color.Black, alpha = 0.3f * (1f - v))
                                }
                            }
                        },
                ) { content(entry) }
            }
        }
    }
}

private const val DRIFT = 0.3f

/** A row under your finger lights up at once and lets go slowly, instead of rippling. */
object SoftPress : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Light(interactionSource)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 7

    private class Light(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private val a = Animatable(0f)

        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collectLatest {
                    when (it) {
                        is PressInteraction.Press -> a.snapTo(1f)
                        is PressInteraction.Release, is PressInteraction.Cancel -> a.animateTo(0f, tween(340))
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (a.value > 0f) drawRect(currentValueOf(LocalPalette).ink, alpha = 0.1f * a.value)
        }
    }
}
