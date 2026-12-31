package local.humset.ui

import androidx.compose.ui.layout.layout
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Immutable
import coil3.request.ImageRequest
import local.humset.packKey
import local.humset.Pack
import androidx.compose.material.icons.rounded.Download
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.absoluteValue
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import local.humset.App
import local.humset.PlayerState
import local.humset.RowDensity
import local.humset.Status
import local.humset.SwipeAction
import local.humset.artistLine
import local.humset.formatTime
import local.humset.friendly
import local.humset.isCancel
import local.humset.sized
import uniffi.humset_core.CachePolicy
import uniffi.humset_core.Item
import uniffi.humset_core.PageId
import uniffi.humset_core.Shelf
import uniffi.humset_core.Summary
import uniffi.humset_core.Track

const val INSET = 20

/** The current cover's colors, for anything that wants to light up with the music. */
val LocalTint = staticCompositionLocalOf { Tint.Fallback }
/** What's playing, as state: a row reads only what it needs and redraws only when that changes. */
val LocalPlayer = staticCompositionLocalOf<State<PlayerState>> { error("no player") }
/** Room the floating player and tabs take at the bottom. */
val LocalDock = staticCompositionLocalOf { 160.dp }
val LocalWindow = staticCompositionLocalOf { DpSize(400.dp, 800.dp) }

/** What the sides of a page keep clear of: the tabs standing on wide screens, a camera hole, side navigation. */
@Immutable
data class Sides(val start: Dp = 0.dp, val end: Dp = 0.dp)

val LocalSides = compositionLocalOf { Sides() }

/** A phone on its side: plenty of width, hardly any height. */
val short: Boolean
    @Composable @ReadOnlyComposable get() = LocalWindow.current.let { it.height < 480.dp && it.width > it.height }

/** A list's own padding: it fills the screen, so things can scroll under the glass, and its content keeps clear of it. */
@Composable
fun dockSpace(top: Dp = 0.dp) = LocalSides.current.let { PaddingValues(start = it.start, top = top, end = it.end, bottom = LocalDock.current + 20.dp) }

/** The same room at the sides, for what isn't in a list. */
@Composable
fun Modifier.sides(): Modifier = LocalSides.current.let { padding(start = it.start, end = it.end) }

/** Undoes [sides] for one element, so that a shelf or a picture runs to both edges of the screen. */
@Composable
fun Modifier.toEdges(): Modifier {
    val s = LocalSides.current
    if (s.start == 0.dp && s.end == 0.dp) return this
    return layout { m, c ->
        val a = s.start.roundToPx()
        val full = c.maxWidth + a + s.end.roundToPx()
        val p = m.measure(c.copy(minWidth = full, maxWidth = full))
        layout(c.maxWidth, p.height) { p.place(-a, 0) }
    }
}

/** The padding inside a sideways-scrolling row that goes [toEdges]. */
@Composable
fun shelfSpace(inset: Dp = INSET.dp, vertical: Dp = 0.dp) =
    LocalSides.current.let { PaddingValues(start = it.start + inset, top = vertical, end = it.end + inset, bottom = vertical) }

// ----- items -----

val Item.key: String
    get() = when (this) {
        is Item.Song -> "s:" + track.id
        is Item.Album -> "a:" + album.id
        is Item.Artist -> "r:" + artist.id
        is Item.Playlist -> "p:" + playlist.id
    }

val Item.summary: Summary?
    get() = when (this) {
        is Item.Song -> null
        is Item.Album -> album
        is Item.Artist -> artist
        is Item.Playlist -> playlist
    }

val Item.pageId: PageId?
    get() = when (this) {
        is Item.Song -> null
        is Item.Album -> PageId.Album(album.id)
        is Item.Artist -> PageId.Artist(artist.id)
        is Item.Playlist -> PageId.Playlist(playlist.id)
    }

val Item.songOrNull: Track? get() = (this as? Item.Song)?.track
val Item.isArtist: Boolean get() = this is Item.Artist

/** Loads an album's, artist's or playlist's songs and hands them over, or says what went wrong. */
suspend fun withTracks(id: PageId, use: (List<Track>) -> Unit) {
    val app = App.instance
    try {
        val t = app.client.call { app.client.core.page(it, id, CachePolicy.PREFER_CACHE) }.tracks
        if (t.isEmpty()) app.say("There are no songs to play here.") else use(t)
    } catch (e: Throwable) {
        if (!e.isCancel) app.say("Couldn't load the songs: ${e.friendly()}")
    }
}

fun shareTrack(context: Context, t: Track) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "${t.title} by ${t.artistLine}\nhttps://music.youtube.com/watch?v=${t.id}")
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun toggleLike(t: Track) {
    val app = App.instance
    app.likes.set(t, !app.likes.has(t.id))
}


// ----- touch -----

/** Vibration, when the person wants it. */
class Feel(private val h: HapticFeedback, private val on: Boolean) {
    fun tick() { if (on) h.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    fun thud() { if (on) h.performHapticFeedback(HapticFeedbackType.LongPress) }
}

@Composable
fun rememberFeel(): Feel {
    val h = LocalHapticFeedback.current
    val on = LocalPrefs.current.haptics
    return remember(h, on) { Feel(h, on) }
}

/** Things you press sink a little and spring back, wide before tall, the way something soft would. */
@Composable
fun Modifier.pressable(
    shape: Shape? = null,
    scaleTo: Float = 0.96f,
    haptic: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    label: String? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val sx = animateFloatAsState(if (pressed) scaleTo else 1f, if (pressed) spring(0.8f, 1100f) else spring(0.36f, 420f), label = "press")
    val sy = animateFloatAsState(if (pressed) scaleTo else 1f, if (pressed) spring(1f, 1400f) else spring(0.4f, 250f), label = "press")
    val feel = rememberFeel()
    return this
        .graphicsLayer { scaleX = sx.value; scaleY = sy.value }
        .then(if (shape != null) Modifier.clip(shape) else Modifier)
        .combinedClickable(
            interactionSource = source, indication = null, role = Role.Button, onClickLabel = label,
            onLongClick = onLongClick?.let { l -> { feel.thud(); l() } },
        ) {
            if (haptic) feel.tick()
            onClick()
        }
}

// ----- pieces -----

@Composable
fun Artwork(url: String?, size: Dp, corner: Dp = 8.dp, circle: Boolean = false, modifier: Modifier = Modifier, icon: ImageVector = Icons.Rounded.MusicNote, decode: Dp = size) {
    val shape: Shape = if (circle) CircleShape else RoundedCornerShape(corner(corner))
    val px = with(LocalDensity.current) { decode.roundToPx() }
    val small = with(LocalDensity.current) { 180.dp.roundToPx() }
    val context = LocalContext.current
    // A hairline keeps dark covers from melting into a dark page.
    Box(modifier.size(size).clip(shape).background(LocalPalette.current.raised).border(0.5.dp, veil(0.12f), shape), contentAlignment = Alignment.Center) {
        var lost by remember(url) { mutableStateOf(false) }
        if (url == null || lost) {
            Icon(icon, null, tint = Ink3, modifier = Modifier.size(size / 2.6f))
        } else {
            // One fixed size to decode, so a cover that grows or flies across the screen is never read again on the way.
            AsyncImage(model = remember(url, px) {
                // The player opens from the small bar: until the large cover is read, show the bar's.
                ImageRequest.Builder(context).data(sized(url, px)).size(px).memoryCacheKey("$url@$px").placeholderMemoryCacheKey("$url@$small").build()
            }, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), onError = { lost = true })
        }
    }
}

/** A playlist's cover: its first four songs, or one, or a note. */
@Composable
fun Mosaic(covers: List<String>, size: Dp, corner: Dp = 8.dp, icon: ImageVector = Icons.AutoMirrored.Rounded.QueueMusic) {
    if (covers.size < 4) return Artwork(covers.firstOrNull(), size, corner, icon = icon)
    val px = with(LocalDensity.current) { (size / 2).roundToPx() }
    Column(Modifier.size(size).clip(RoundedCornerShape(corner(corner)))) {
        covers.take(4).chunked(2).forEach { pair ->
            Row(Modifier.weight(1f)) {
                pair.forEach { AsyncImage(sized(it, px), null, Modifier.weight(1f).fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
}

@Composable
fun ShelfHeading(title: String, modifier: Modifier = Modifier, detail: String? = null, open: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(horizontal = INSET.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(
                if (open != null) Modifier.clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = open) else Modifier,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = display(20), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).semantics { heading() })
                if (open != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Ink3, modifier = Modifier.size(26.dp))
            }
            if (detail != null) Text(detail, style = sans(13, FontWeight.Normal, Ink3))
        }
        trailing()
    }
}

/** Three bars that dance while the current song plays. */
@Composable
fun Bars(playing: Boolean, color: Color, height: Dp = 14.dp) {
    val phase = rememberPhase(playing && LocalMotion.current, 1100, 30)
    Canvas(Modifier.size(width = height, height = height)) {
        val w = size.width / 4.4f
        repeat(3) { i ->
            val h = size.height * if (playing) 0.35f + 0.65f * sin((phase.value * (i + 1) + i * 0.3f) * 2 * PI).toFloat().absoluteValue else 0.35f
            drawRoundRect(color, Offset(i * w * 1.7f, size.height - h), Size(w, h), CornerRadius(w / 2))
        }
    }
}

@Composable
fun ExplicitMark() {
    Box(
        Modifier.padding(end = 5.dp).size(15.dp).clip(RoundedCornerShape(3.dp)).background(veil(0.2f)),
        contentAlignment = Alignment.Center,
    ) { Text("E", style = sans(9, FontWeight.SemiBold)) }
}

/** The cover in a row, with moving bars over it while that song is the current one. */
@Composable
private fun RowCover(track: Track, size: Dp, current: Boolean) {
    Box(contentAlignment = Alignment.Center) {
        Artwork(track.thumbnail, size, 6.dp)
        if (current) {
            val playing by LocalPlayer.current.let { ps -> remember(ps) { derivedStateOf { ps.value.status == Status.Playing } } }
            Box(Modifier.size(size).clip(RoundedCornerShape(corner(6.dp))).background(Color.Black.copy(alpha = 0.5f)))
            Bars(playing, Color.White)
        }
    }
}

private fun SwipeAction.run(t: Track) {
    val player = App.instance.player
    when (this) {
        SwipeAction.PLAY_NEXT -> player.playNext(listOf(t))
        SwipeAction.ADD_TO_QUEUE -> player.addToQueue(listOf(t))
        SwipeAction.FAVORITE -> toggleLike(t)
        SwipeAction.DOWNLOAD -> download(listOf(t))
        SwipeAction.NONE -> Unit
    }
}

private val SwipeAction.icon: ImageVector
    get() = when (this) {
        SwipeAction.PLAY_NEXT -> Icons.Rounded.SkipNext
        SwipeAction.FAVORITE -> Icons.Rounded.Favorite
        SwipeAction.DOWNLOAD -> Icons.Rounded.Download
        else -> Icons.AutoMirrored.Rounded.PlaylistAdd
    }

/** A song row: tap to play, hold (or the dots) for everything else, swipe for the two actions you chose. */
@Composable
fun TrackRow(
    track: Track,
    number: Int? = null,
    artwork: Boolean = true,
    extra: (@Composable ColumnScope.(close: () -> Unit) -> Unit)? = null,
    onPlay: () -> Unit,
) {
    val prefs = LocalPrefs.current
    val ps = LocalPlayer.current
    val accent = LocalTint.current.accent
    val current by remember(track.id, ps) { derivedStateOf { ps.value.current?.track?.id == track.id } }
    val dead by remember(track.id, ps) { derivedStateOf { track.unavailable || track.id in ps.value.unavailable } }
    var menu by remember { mutableStateOf(false) }
    val feel = rememberFeel()
    val scope = rememberCoroutineScope()
    val dx = remember { Animatable(0f) }
    val reach = with(LocalDensity.current) { 76.dp.toPx() }
    val compact = prefs.density == RowDensity.COMPACT
    val cover = if (compact) 40.dp else 48.dp
    val toRight by rememberUpdatedState(prefs.swipeRight)
    val toLeft by rememberUpdatedState(prefs.swipeLeft)
    val song by rememberUpdatedState(track)

    Box(Modifier.fillMaxWidth()) {
        val action by remember { derivedStateOf { if (dx.value > 0) toRight else if (dx.value < 0) toLeft else SwipeAction.NONE } }
        if (action != SwipeAction.NONE) {
            val armed by remember { derivedStateOf { dx.value.absoluteValue >= reach } }
            Box(
                Modifier.matchParentSize().background(if (armed) accent else veil(0.08f)).padding(horizontal = 26.dp),
                contentAlignment = if (action == toRight && dx.value > 0) Alignment.CenterStart else Alignment.CenterEnd,
            ) { Icon(action.icon, null, tint = if (armed) LocalTint.current.onAccent else Ink2) }
        }
        val ground = LocalPalette.current.ground
        val hair = veil(0.09f)
        val textAt = INSET.dp + if (artwork) cover + 14.dp else if (number != null) 34.dp else 0.dp
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = dx.value }
                .drawBehind {
                    if (dx.value != 0f) drawRect(ground)
                    drawLine(hair, Offset(textAt.toPx(), size.height), Offset(size.width, size.height), 0.7.dp.toPx())
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val a = if (dx.value >= reach) toRight else if (dx.value <= -reach) toLeft else SwipeAction.NONE
                            scope.launch { dx.animateTo(0f, spring(0.78f, 420f)) }
                            a.run(song)
                        },
                        onDragCancel = { scope.launch { dx.animateTo(0f, spring(0.78f, 420f)) } },
                    ) { change, amount ->
                        val to = dx.value + amount
                        val allowed = (to > 0 && toRight != SwipeAction.NONE) || (to < 0 && toLeft != SwipeAction.NONE)
                        if (allowed) {
                            change.consume()
                            val was = dx.value.absoluteValue >= reach
                            val next = to.coerceIn(-reach * 1.5f, reach * 1.5f)
                            if (!was && next.absoluteValue >= reach) feel.tick()
                            scope.launch { dx.snapTo(next) }
                        }
                    }
                }
                .combinedClickable(onClickLabel = "Play", onLongClickLabel = "More", onClick = onPlay, onLongClick = { feel.thud(); menu = true })
                .graphicsLayer { alpha = if (dead) 0.45f else 1f }
                .padding(start = INSET.dp, end = 4.dp)
                .heightIn(min = if (compact) 52.dp else 62.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (number != null && !artwork) {
                Box(Modifier.width(34.dp), contentAlignment = Alignment.CenterStart) {
                    if (current) {
                        val playing by remember(ps) { derivedStateOf { ps.value.status == Status.Playing } }
                        Bars(playing, accent)
                    } else Text("$number", style = sans(14, FontWeight.Medium, Ink3))
                }
            }
            if (artwork) {
                RowCover(track, cover, current)
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(track.title, style = sans(15, FontWeight.Medium, if (current) accent else Ink1), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.explicit) ExplicitMark()
                    Text(
                        if (dead) "Not available" else track.artistLine,
                        style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DownloadMark(track.id)
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreHoriz, "More for ${track.title}", tint = Ink3, modifier = Modifier.size(21.dp)) }
        }
    }
    if (menu) TrackSheet(track, extra) { menu = false }
}

// ----- sheets -----

/** Sheets take on the room's color, so they belong to the song behind them. */
@Composable
fun sheetColor(): Color = LocalTint.current.base.copy(alpha = 0.6f).compositeOver(LocalPalette.current.sheet)

/**
 * A sheet of glass floating just inside the screen's edges, with the page showing through it.
 * Its content scrolls, so nothing is out of reach on a small phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(close: () -> Unit, scroll: Boolean = true, content: @Composable ColumnScope.(hide: () -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val hide: () -> Unit = { scope.launch { sheet.hide() }.invokeOnCompletion { close() } }
    val scene = LocalScene.current
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val tall = LocalWindow.current.height - status - 12.dp
    val round = 34.dp
    ModalBottomSheet(
        onDismissRequest = close, sheetState = sheet, containerColor = Color.Transparent, contentColor = Ink1, shape = RectangleShape, tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = if (LocalPalette.current.dark) 0.45f else 0.22f), dragHandle = null, contentWindowInsets = { WindowInsets.ime },
    ) {
        CompositionLocalProvider(LocalBackdrop provides scene) {
            Box(Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp).fillMaxWidth().heightIn(max = tall).liquidGlass(round, 0.8f, 0.dp, sheetColor(), 30.dp)) {
                CompositionLocalProvider(LocalBackdrop provides null) {
                    Column(Modifier.clip(RoundedCornerShape(round))) {
                        Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 16.dp).size(36.dp, 5.dp).background(veil(0.26f), CircleShape))
                        Column(
                            Modifier.fillMaxWidth().weight(1f, fill = false)
                                // A list of its own runs on to the sheet's edge and adds the room itself.
                                .then(if (scroll) Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 10.dp) else Modifier),
                        ) { content(hide) }
                    }
                }
            }
        }
    }
}

@Composable
fun SheetTitle(title: String, detail: String? = null) {
    Column(Modifier.padding(horizontal = INSET.dp).padding(bottom = 14.dp)) {
        Text(title, style = display(21), modifier = Modifier.semantics { heading() })
        if (detail != null) Text(detail, style = sans(14, FontWeight.Normal, Ink2), modifier = Modifier.padding(top = 4.dp))
    }
}

/** Everything you can do with a song, with the song on top. */
@Composable
fun TrackSheet(track: Track, extra: (@Composable ColumnScope.(close: () -> Unit) -> Unit)? = null, close: () -> Unit) {
    val app = App.instance
    val nav = LocalNav.current
    val context = LocalContext.current
    val liked by app.likes.ids.collectAsState()
    var picking by remember { mutableStateOf(false) }
    if (picking) return PlaylistPicker(listOf(track), close)
    Sheet(close) { hide ->
        fun done(action: () -> Unit) { action(); hide() }
        Row(Modifier.padding(horizontal = INSET.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(track.thumbnail, 60.dp, 10.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, style = display(16), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    track.artistLine + (track.durationSecs?.let { "  ·  " + formatTime(it.toDouble()) } ?: ""),
                    style = sans(14, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val on = track.id in liked
            IconButton(onClick = { toggleLike(track) }) {
                Icon(if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (on) "Unlike" else "Like", tint = if (on) LocalTint.current.accent else Ink2)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.padding(horizontal = INSET.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigAction(Icons.Rounded.SkipNext, "Play next", Modifier.weight(1f)) { done { app.player.playNext(listOf(track)) } }
            BigAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Queue", Modifier.weight(1f)) { done { app.player.addToQueue(listOf(track)) } }
            BigAction(Icons.Rounded.Radio, "Radio", Modifier.weight(1f)) { done { app.player.startRadio(track) } }
        }
        Spacer(Modifier.height(8.dp))
        SheetRow(Icons.Rounded.Add, "Add to playlist") { picking = true }
        DownloadRows(listOf(track), hide = hide)
        extra?.invoke(this, hide)
        track.album?.let { a -> a.id?.let { id -> SheetRow(Icons.Rounded.Album, "Go to album", a.name) { done { nav.open(PageId.Album(id)) } } } }
        track.artists.forEach { a -> a.id?.let { id -> SheetRow(Icons.Rounded.Person, "Go to artist", a.name) { done { nav.open(PageId.Artist(id)) } } } }
        SheetRow(Icons.Rounded.Share, "Share") { done { shareTrack(context, track) } }
    }
}

/** Which of your playlists the songs go to, or a new one. */
@Composable
fun PlaylistPicker(tracks: List<Track>, close: () -> Unit) {
    val app = App.instance
    val all by app.playlists.all.collectAsState()
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        return NameSheet("New playlist", "", "Create", close) { name ->
            app.playlists.create(name, tracks)
            app.say("Saved to “${name.trim()}”.")
        }
    }
    Sheet(close) { hide ->
        SheetTitle("Add to playlist")
        SheetRow(Icons.Rounded.Add, "New playlist") { naming = true }
        all.forEach { p ->
            val have = tracks.size == 1 && p.tracks.any { it.id == tracks[0].id }
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !have, role = Role.Button) {
                    app.playlists.add(p.id, tracks)
                    app.say("Added to “${p.name}”.")
                    hide()
                }.padding(horizontal = INSET.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Mosaic(p.covers, 46.dp, icon = Icons.AutoMirrored.Rounded.QueueMusic)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = sans(15, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (have) "Already in here" else songs(p.tracks.size), style = sans(13, FontWeight.Normal, Ink2))
                }
            }
        }
    }
}

fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

/** Ask for a name. */
@Composable
fun NameSheet(title: String, initial: String, action: String, close: () -> Unit, hint: String = "Name", about: String? = null, secret: Boolean = false, done: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(250); runCatching { focus.requestFocus() } }
    Sheet(close) { hide ->
        fun go() { if (text.isNotBlank()) { done(text.trim()); hide() } }
        if (about != null) SheetTitle(title, about) else SheetTitle(title)
        Column(Modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.fillMaxWidth().glass(RoundedCornerShape(corner(14.dp))).padding(16.dp)) {
                if (text.isEmpty()) Text(hint, style = sans(16, FontWeight.Normal, Ink3))
                BasicTextField(
                    text, { text = it.take(if (secret) 400 else 80) }, singleLine = true, textStyle = sans(16, FontWeight.Medium), cursorBrush = SolidColor(Ink1),
                    visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        capitalization = if (secret) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, imeAction = ImeAction.Done,
                        keyboardType = if (secret) androidx.compose.ui.text.input.KeyboardType.Password else androidx.compose.ui.text.input.KeyboardType.Text, autoCorrectEnabled = !secret,
                    ),
                    keyboardActions = KeyboardActions(onDone = { go() }), modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            PrimaryPill(action, Modifier.align(Alignment.End), enabled = text.isNotBlank()) { go() }
        }
    }
}

/** What you can do with an album or playlist without opening it. */
@Composable
fun CollectionSheet(item: Item, close: () -> Unit) {
    val app = App.instance
    val nav = LocalNav.current
    val s = item.summary ?: return
    val id = item.pageId ?: return
    Sheet(close) { hide ->
        // The sheet is gone before the songs arrive, so the work belongs to the app.
        fun load(use: (List<Track>) -> Unit) { app.scope.launch { withTracks(id, use) }; hide() }
        Row(Modifier.padding(horizontal = INSET.dp).padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(s.thumbnail, 60.dp, 10.dp, circle = item.isArtist)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, style = display(16), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(s.subtitle, style = sans(14, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SheetRow(Icons.Rounded.PlayArrow, "Play") { load { app.player.play(it) } }
        SheetRow(Icons.Rounded.Shuffle, "Shuffle") { load { app.player.shufflePlay(it) } }
        SheetRow(Icons.Rounded.SkipNext, "Play next") { load { app.player.playNext(it) } }
        SheetRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to queue") { load { app.player.addToQueue(it) } }
        if (!item.isArtist) {
            SheetRow(Icons.Rounded.Download, "Download", "Plays offline") { load { download(it, packOf(id, s.title, s.subtitle, s.thumbnail, it)) } }
            SheetRow(Icons.Rounded.Add, "Save to your playlists") {
                load { app.playlists.create(s.title, it); app.say("Saved “${s.title}” to your playlists.") }
            }
        }
        SheetRow(if (item.isArtist) Icons.Rounded.Person else Icons.Rounded.Album, "Open") { nav.open(id); hide() }
    }
}

/** An album or playlist as the downloads know it. */
fun packOf(id: PageId, title: String, subtitle: String, thumb: String?, tracks: List<Track>): Pack? =
    id.packKey?.let { k -> Pack(k, title, subtitle, thumb, tracks.filterNot { it.unavailable }.map { it.id }.distinct()) }

@Composable
private fun BigAction(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(corner(14.dp))
    Column(
        modifier.pressable(shape, haptic = true, onClick = onClick).glass(shape).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = Ink1)
        Text(label, style = sans(13, FontWeight.Medium), textAlign = TextAlign.Center, maxLines = 1)
    }
}

@Composable
fun SheetRow(icon: ImageVector, label: String, detail: String? = null, tint: Color = Ink1, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = INSET.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (tint == Ink1) Ink2 else tint)
        Spacer(Modifier.width(18.dp))
        Text(label, style = sans(16, FontWeight.Medium, tint))
        if (detail != null) {
            Spacer(Modifier.width(10.dp))
            Text(detail, style = sans(14, FontWeight.Normal, Ink3), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ----- shelves -----

/** Cover art is the card, with nothing on top of it. Tap to open or play, hold for the rest. */
@Composable
fun ItemCard(item: Item, size: Dp = 156.dp) {
    val nav = LocalNav.current
    val app = App.instance
    var menu by remember { mutableStateOf(false) }
    val song = item.songOrNull
    val title = song?.title ?: item.summary?.title ?: ""
    val sub = song?.artistLine ?: item.summary?.subtitle ?: ""
    Column(
        Modifier.width(size).pressable(scaleTo = 0.97f, onLongClick = { menu = true }) {
            if (song != null) app.player.startRadio(song) else item.pageId?.let { nav.open(it) }
        },
        horizontalAlignment = if (item.isArtist) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Artwork(song?.thumbnail ?: item.summary?.thumbnail, size, 12.dp, circle = item.isArtist)
        Spacer(Modifier.height(8.dp))
        Text(
            title, style = sans(14, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (item.isArtist) TextAlign.Center else TextAlign.Start,
        )
        if (sub.isNotEmpty()) Text(sub, style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (menu) if (song != null) TrackSheet(song) { menu = false } else CollectionSheet(item) { menu = false }
}

@Composable
fun Carousel(shelf: Shelf) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (shelf.title.isNotEmpty()) ShelfHeading(shelf.title)
        LazyRow(Modifier.toEdges(), contentPadding = shelfSpace(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // YouTube sometimes lists the same thing twice in a shelf; a plain key would crash.
            itemsIndexed(shelf.items, key = { i, it -> "$i:${it.key}" }) { _, it -> ItemCard(it) }
        }
    }
}

/** Songs in columns of four that scroll sideways. */
@Composable
fun SongColumns(title: String, songs: List<Track>, detail: String? = null) {
    val app = App.instance
    val width = (LocalWindow.current.width - 44.dp).coerceIn(240.dp, 340.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShelfHeading(title, detail = detail)
        LazyRow(Modifier.toEdges(), contentPadding = shelfSpace(6.dp)) {
            items(songs.chunked(4)) { column ->
                Column(Modifier.width(width)) { column.forEachIndexed { i, t -> CompactSong(t, i < column.lastIndex) { app.player.startRadio(t) } } }
            }
        }
    }
}

@Composable
private fun CompactSong(t: Track, line: Boolean, onPlay: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val ps = LocalPlayer.current
    val current by remember(t.id, ps) { derivedStateOf { ps.value.current?.track?.id == t.id } }
    val hair = veil(if (line) 0.09f else 0f)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(corner(12.dp)))
            .combinedClickable(onClickLabel = "Play", onLongClickLabel = "More", onClick = onPlay, onLongClick = { menu = true })
            .drawBehind { drawLine(hair, Offset(76.dp.toPx(), size.height), Offset(size.width - 6.dp.toPx(), size.height), 0.7.dp.toPx()) }
            .padding(start = 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowCover(t, 50.dp, current)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = sans(15, FontWeight.Medium, if (current) LocalTint.current.accent else Ink1), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.explicit) ExplicitMark()
                Text(t.artistLine, style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DownloadMark(t.id)
        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreHoriz, "More for ${t.title}", tint = Ink3, modifier = Modifier.size(21.dp)) }
    }
    if (menu) TrackSheet(t) { menu = false }
}

// ----- states -----

@Composable
fun Loading(modifier: Modifier = Modifier.fillMaxSize()) {
    Box(modifier, contentAlignment = Alignment.Center) { Bars(true, LocalTint.current.accent, 22.dp) }
}

/** The shape of what's coming, gently breathing. */
@Composable
private fun Modifier.ghost(shape: Shape): Modifier {
    val ink = LocalPalette.current.ink
    val phase = rememberPhase(LocalMotion.current, 1600, 40)
    return clip(shape).drawBehind { drawRect(ink, alpha = 0.06f + 0.05f * sin(phase.value * PI).toFloat()) }
}

@Composable
fun GhostShelves(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(corner(12.dp))
    Column(modifier.padding(start = INSET.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        repeat(2) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(150.dp, 18.dp).ghost(CircleShape))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { repeat(2) { Box(Modifier.size(152.dp).ghost(shape)) } }
            }
        }
    }
}

@Composable
fun GhostRows(n: Int = 8, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(corner(8.dp))
    Column(modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(n) { i ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(50.dp).ghost(shape))
                Spacer(Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size((170 - i % 3 * 30).dp, 13.dp).ghost(CircleShape))
                    Box(Modifier.size((110 + i % 2 * 24).dp, 11.dp).ghost(CircleShape))
                }
            }
        }
    }
}

@Composable
fun ErrorState(message: String, retry: (() -> Unit)? = null) =
    EmptyState("Couldn't load this", message) { retry?.let { GhostPill("Try again", onClick = it) } }

@Composable
fun EmptyState(title: String, message: String, icon: ImageVector? = null, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = LocalTint.current.accent, modifier = Modifier.size(36.dp))
        Text(title, style = display(18), textAlign = TextAlign.Center)
        Text(message, style = sans(14, FontWeight.Normal, Ink2), textAlign = TextAlign.Center)
        action?.invoke()
    }
}

// ----- buttons -----

/** The plain button: a soft fill and nothing else. */
@Composable
fun GhostPill(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        modifier.pressable(CircleShape, haptic = true, onClick = onClick).glass(CircleShape, alpha = 0.11f)
            .heightIn(min = 48.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = Ink1, modifier = Modifier.size(19.dp))
        Text(label, style = sans(15, FontWeight.SemiBold), maxLines = 1)
    }
}

/** The one thing to press on a page: in the accent, or plain [ink] where a cover already brings the color. */
@Composable
fun PrimaryPill(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, ink: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    val fill = if (ink) p.ink else LocalTint.current.accent
    val on = if (ink) (if (p.dark) Color.Black else Color.White) else LocalTint.current.onAccent
    Row(
        modifier.graphicsLayer { alpha = if (enabled) 1f else 0.4f }.pressable(CircleShape, haptic = true) { if (enabled) onClick() }
            .background(fill, CircleShape).heightIn(min = 48.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = on, modifier = Modifier.size(22.dp))
        Text(label, style = sans(16, FontWeight.SemiBold, on), maxLines = 1)
    }
}

/** A round icon button: glass where it floats over the page, a soft fill where it's part of it. */
@Composable
fun RoundButton(icon: ImageVector, label: String, size: Dp = 44.dp, modifier: Modifier = Modifier, tint: Color = Ink1, onClick: () -> Unit) {
    val floating = LocalBackdrop.current != null
    val jelly = if (floating) rememberJelly() else null
    Box(
        modifier.size(size).gives(jelly).pressable(scaleTo = if (floating) 1.06f else 0.9f, haptic = true, onClick = onClick)
            .then(if (floating) Modifier.liquidGlass(size / 2, tintAlpha = 0.26f, lift = 9.dp, soften = 5.dp, jelly = jelly) else Modifier.glass(CircleShape, alpha = 0.11f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = tint, modifier = Modifier.size(size * 0.5f)) }
}

@Composable
fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    val tint = LocalTint.current
    Box(
        Modifier.pressable(CircleShape, haptic = true, onClick = onClick).background(if (on) tint.accent else veil(0.1f), CircleShape)
            .heightIn(min = 38.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = sans(14, FontWeight.SemiBold, if (on) tint.onAccent else Ink1), maxLines = 1) }
}

@Composable
fun SoftChip(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.pressable(CircleShape, onClick = onClick).background(veil(0.1f), CircleShape).heightIn(min = 38.dp).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

// ----- floating bars -----

/** One place in a [GlassBar]. */
class BarItem(val icon: ImageVector, val iconOn: ImageVector, val label: String)
