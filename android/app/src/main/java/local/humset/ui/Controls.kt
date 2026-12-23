package local.humset.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.border
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Rows that belong together, on one quiet surface. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(corner(24.dp))
    // Frosted glass: a milky fill, and a rim that catches light at the top and fades along the sides.
    val milk = if (p.dark) Color.White.copy(alpha = 0.075f) else Color.White.copy(alpha = 0.62f)
    val rim = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = if (p.dark) 0.2f else 0.9f), Color.White.copy(alpha = if (p.dark) 0.04f else 0.35f), Color.White.copy(alpha = if (p.dark) 0.08f else 0.6f)),
    )
    val under = surface()
    Column(
        modifier.padding(horizontal = INSET.dp).fillMaxWidth().clip(shape).background(milk).border(if (p.dark) 0.7.dp else 1.dp, rim, shape),
    ) {
        CompositionLocalProvider(LocalSurface provides lerp(under, Color.White, milk.alpha)) { content() }
    }
}

/** The line between two rows of a [Panel], starting where their text does. */
@Composable
fun Hair(start: Int = 16) {
    Box(Modifier.padding(start = start.dp).fillMaxWidth().height(0.7.dp).background(veil(0.1f)))
}

/** The player's own slider: a plain white line that grows under your finger, with no handle. */
@Composable
fun LineSlider(label: String, value: Float, say: String, modifier: Modifier = Modifier, change: (Float) -> Unit, done: () -> Unit = {}) {
    val set by rememberUpdatedState(change)
    val end by rememberUpdatedState(done)
    var held by remember { mutableStateOf(false) }
    val h = animateDpAsState(if (held) 12.dp else 6.dp, spring(0.7f, Spring.StiffnessMediumLow), label = "line")
    Canvas(
        modifier.fillMaxWidth().height(40.dp)
            .semantics {
                contentDescription = label
                stateDescription = say
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                setProgress { set(it.coerceIn(0f, 1f)); end(); true }
            }
            .pointerInput(Unit) { detectTapGestures { set((it.x / size.width).coerceIn(0f, 1f)); end() } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragStart = { held = true }, onDragEnd = { held = false; end() }, onDragCancel = { held = false; end() }) { c, _ ->
                    c.consume(); set((c.position.x / size.width).coerceIn(0f, 1f))
                }
            },
    ) { drawPlainLine(size.width * value.coerceIn(0f, 1f), h.value.toPx()) }
}

/** White up to [x], faint after it. */
fun DrawScope.drawPlainLine(x: Float, thick: Float) {
    val top = (size.height - thick) / 2
    val shape = Path().apply { addRoundRect(RoundRect(0f, top, size.width, top + thick, CornerRadius(thick / 2))) }
    clipPath(shape) {
        drawRect(Color.White.copy(alpha = 0.22f))
        drawRect(Color.White.copy(alpha = 0.92f), size = Size(x, size.height))
    }
}
