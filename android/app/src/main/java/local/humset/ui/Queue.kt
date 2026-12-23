package local.humset.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import local.humset.App
import local.humset.Status
import local.humset.artistLine
import local.humset.formatTime

/** The queue: tap to jump, hold the handle and drag to reorder, swipe away to remove. */
@Composable
fun QueueSheet(close: () -> Unit) {
    val app = App.instance
    val player = app.player
    val ps by LocalPlayer.current
    val tint = LocalTint.current
    val sheet = sheetColor()
    val raised = LocalPalette.current.raised
    val entries = ps.queue.entries
    val index = ps.queue.current?.toInt() ?: 0
    val list = rememberLazyListState(initialFirstVisibleItemIndex = index.coerceIn(0, entries.lastIndex.coerceAtLeast(0)))
    val rowPx = with(LocalDensity.current) { 64.dp.toPx() }
    var dragUid by remember { mutableStateOf<ULong?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    val feel = rememberFeel()
    if (saving) return PlaylistPicker(entries.map { it.track }, close)

    Sheet(close, scroll = false) { hide ->
        Row(Modifier.padding(start = INSET.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Queue", style = display(20))
                val left = remember(entries, index) { entries.drop(index + 1).sumOf { (it.track.durationSecs ?: 0u).toLong() } }
                val after = (entries.size - index - 1).coerceAtLeast(0)
                Text(
                    if (after == 0) "Nothing after this song" else songs(after) + " left" + if (left > 0) ", " + formatTime(left.toDouble()) else "",
                    style = sans(13, FontWeight.Medium, Ink2),
                )
            }
            IconButton(onClick = { saving = true }, enabled = entries.isNotEmpty()) { Icon(Icons.Rounded.Add, "Save queue to a playlist", tint = Ink2) }
            IconButton(onClick = {
                val gone = player.clearUpcoming()
                if (gone.isNotEmpty()) app.say("Cleared ${songs(gone.size)}.", "Undo") { player.append(gone) }
                hide()
            }, enabled = index < entries.lastIndex) { Icon(Icons.Rounded.DeleteSweep, "Clear upcoming songs", tint = Ink2) }
        }
        if (entries.isEmpty()) EmptyState("The queue is empty", "Play a song and what comes next shows up here.")
        Box(Modifier.weight(1f, fill = false)) {
        LazyColumn(state = list, contentPadding = WindowInsets.navigationBars.add(WindowInsets(bottom = 8.dp)).asPaddingValues()) {
            itemsIndexed(entries, key = { _, e -> e.uid.toLong() }) { i, e ->
                val cur = i == index
                val dragging = e.uid == dragUid
                val dismiss = rememberSwipeToDismissBoxState()
                val remove = {
                    val at = player.state.value.queue.entries.indexOfFirst { it.uid == e.uid }
                    if (at >= 0) {
                        player.remove(e.uid)
                        app.say("Removed “${e.track.title}”.", "Undo") { player.putBack(e.track, at) }
                    }
                }
                LaunchedEffect(dismiss.currentValue) { if (dismiss.currentValue != SwipeToDismissBoxValue.Settled) remove() }
                SwipeToDismissBox(
                    dismiss,
                    enableDismissFromStartToEnd = false,
                    gesturesEnabled = !cur,
                    modifier = Modifier.then(if (dragging) Modifier else Modifier.animateItem(fadeInSpec = null)).zIndex(if (dragging) 1f else 0f).graphicsLayer {
                        translationY = if (dragging) dragY else 0f
                        if (dragging) { scaleX = 1.02f; scaleY = 1.02f; shadowElevation = 24f }
                    },
                    backgroundContent = {
                        if (dismiss.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                            Box(Modifier.fillMaxSize().background(Color(0xFF8C1D18)).padding(end = 24.dp), contentAlignment = Alignment.CenterEnd) {
                                Text("Remove", style = sans(14, FontWeight.SemiBold, Color.White))
                            }
                        }
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().height(64.dp)
                            // Opaque while it slides, or the red underneath would show through.
                            .background(
                                when {
                                    dragging -> raised
                                    dismiss.dismissDirection != SwipeToDismissBoxValue.Settled -> sheet
                                    cur -> veil(0.08f)
                                    else -> Color.Transparent
                                },
                            )
                            .clickable(onClickLabel = "Play") { if (cur) player.togglePlayPause() else player.jump(e.uid) }
                            .graphicsLayer { alpha = if (i < index) 0.55f else 1f }
                            .semantics {
                                customActions = listOfNotNull(
                                    if (i > 0) CustomAccessibilityAction("Move up") { player.move(i, i - 1); true } else null,
                                    if (i < entries.lastIndex) CustomAccessibilityAction("Move down") { player.move(i, i + 1); true } else null,
                                    CustomAccessibilityAction("Remove") { remove(); true },
                                )
                            }
                            .padding(start = INSET.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Artwork(e.track.thumbnail, 46.dp, 8.dp)
                            if (cur) {
                                Box(Modifier.size(46.dp).clip(RoundedCornerShape(corner(8.dp))).background(Color.Black.copy(alpha = 0.55f)))
                                Bars(ps.status == Status.Playing, Color.White)
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                            Text(e.track.title, style = sans(15, FontWeight.Medium, if (cur) tint.accent else Ink1), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.track.artistLine, style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(
                            Modifier.size(48.dp).pointerInput(e.uid) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { dragUid = e.uid; dragY = 0f; feel.thud() },
                                    onDragEnd = { dragUid = null; dragY = 0f },
                                    onDragCancel = { dragUid = null; dragY = 0f },
                                ) { change, amount ->
                                    change.consume()
                                    dragY += amount.y
                                    val q = player.state.value.queue.entries
                                    val at = q.indexOfFirst { it.uid == e.uid }
                                    if (dragY > rowPx / 2 && at in 0 until q.lastIndex) {
                                        player.move(at, at + 1); dragY -= rowPx; feel.tick()
                                    } else if (dragY < -rowPx / 2 && at > 0) {
                                        player.move(at, at - 1); dragY += rowPx; feel.tick()
                                    }
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.DragHandle, "Hold to reorder", tint = Ink3) }
                    }
                }
            }
        }
            // This sheet covers the app's own message bar.
            NoticeBar(Modifier.align(Alignment.BottomCenter))
        }
    }
}
