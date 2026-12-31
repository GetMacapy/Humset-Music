package local.humset.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * How far the player is open: 0 is the play bar, 1 fills the screen. The bar grows into the
 * player and shrinks back into it; a finger moves this same number, and springs finish the move
 * from whatever speed the finger had, so there is never a jump between touch and animation.
 */
@Stable
class Expand(private val scope: CoroutineScope) {
    val p = Animatable(0f, 0.0004f)
    /** Where the move is heading. */
    var open = false
        private set

    // All in window pixels. Plain fields: they are read only while drawing, which the moving number already redoes.
    /** The play bar and its cover, where the player starts and ends. */
    var bar = Rect.Zero
        private set
    var barArt = Rect.Zero
        private set
    /** The whole app, which sinks back under the player; places on it are measured as if it didn't. */
    var ground: LayoutCoordinates? = null
    var barRound = 0f
    /** The big cover, as it sits in the open player, and how round it is. */
    var art = Rect.Zero
    var artRound = 0f
    /** State, unlike the rest: when the phone turns with the player open, nothing else asks for a new drawing. */
    var screen by mutableStateOf(Size.Zero)
    /** The screen's own corner radius, which the card has while it moves. */
    var corner = 0f

    fun barAt(c: LayoutCoordinates, round: Float) { bar = still(c); barRound = round }
    fun artAt(c: LayoutCoordinates) { barArt = still(c) }

    // Kept up to date with the player open too: the phone may turn meanwhile, and the bar with it.
    private fun still(c: LayoutCoordinates): Rect =
        ground?.takeIf { it.isAttached }?.localBoundingBoxOf(c, clipBounds = false) ?: c.boundsInRoot()

    /** Clamped, for geometry; the spring itself may overshoot a hair. */
    val e: Float get() = p.value.coerceIn(0f, 1f)

    private val from: Rect
        get() = if (bar.width > 0f) bar else Rect(screen.width * 0.04f, screen.height * 0.86f, screen.width * 0.96f, screen.height * 0.92f)

    /** How far the card's top travels between the bar and the top of the screen. */
    val travel: Float get() = from.top.coerceAtLeast(1f)

    /** The card right now. Its top follows the finger exactly; its sides and bottom get there sooner. */
    fun card(): Rect {
        val t = e
        val k = 1f - (1f - t) * (1f - t)
        val f = from
        return Rect(lerp(f.left, 0f, k), lerp(f.top, 0f, t), lerp(f.right, screen.width, k), lerp(f.bottom, screen.height, k))
    }

    fun radius(): Float = if (e >= 0.999f) 0f else lerp(barRound, corner, (e * 1.6f).coerceAtMost(1f))

    /** The cover in flight from the bar to its place in the player, which moves with the card's top. */
    fun flight(): Rect {
        val t = e
        val g = 1f - (1f - t) * (1f - t)
        val a = if (barArt.width > 0f) barArt else Rect(from.left + 12f, from.top + 8f, from.left + 12f + from.height - 16f, from.bottom - 8f)
        val target = if (art.width > 0f) art else {
            val side = screen.width * 0.86f
            Rect((screen.width - side) / 2, screen.height * 0.12f, (screen.width + side) / 2, screen.height * 0.12f + side)
        }
        val c = card()
        val b = target.translate(0f, c.top)
        val r = Rect(lerp(a.left, b.left, g), lerp(a.top, b.top, g), lerp(a.right, b.right, g), lerp(a.bottom, b.bottom, g))
        // Never hanging out of the card while it is still short.
        val margin = (a.top - from.top).coerceAtLeast(8f)
        val over = r.bottom - (c.bottom - margin)
        return if (over > 0f) r.translate(0f, -minOf(over, (r.top - c.top).coerceAtLeast(0f))) else r
    }

    fun flightRound(): Float = lerp(barRound * 0.32f, artRound, e)

    /** Opens or closes from where it is now, carrying [velocity] (openness per second). */
    fun settle(open: Boolean, velocity: Float = 0f) {
        this.open = open
        scope.launch {
            p.animateTo(if (open) 1f else 0f, if (open) spring(0.84f, 260f, 0.0004f) else spring(0.95f, 300f, 0.0004f), velocity)
        }
    }

    /** A finger moved the card down by [dy] pixels (up when negative). */
    fun drag(dy: Float) {
        scope.launch { p.snapTo((p.value - dy / travel).coerceIn(0f, 1f)) }
    }

    /** The back gesture, [progress] of the way: the player sinks a little toward the bar. */
    fun peek(progress: Float) {
        scope.launch { p.snapTo(1f - 0.22f * progress) }
    }

    /** What a finger lifting at [speed] pixels per second (down is positive) means: open or not, and how fast. */
    fun release(speed: Float): Boolean {
        val v = -speed / travel
        val open = if (kotlin.math.abs(v) > 0.9f) v > 0f else e > 0.5f
        settle(open, v)
        return open
    }
}

val LocalExpand = staticCompositionLocalOf<Expand> { error("No Expand") }

/** A rounded rectangle somewhere inside a layer, for clipping the card as it grows. */
class CardShape(private val r: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(r, CornerRadius(radius)))
}
