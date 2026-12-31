package local.humset.ui

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.EnterExitState
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Palette as PaletteIcon
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.absoluteValue
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import local.humset.App
import local.humset.CoverStyle
import local.humset.PlayerController
import local.humset.PlayerState
import local.humset.ScrubStyle
import local.humset.Status
import local.humset.artistLine
import local.humset.formatTime
import local.humset.friendly
import local.humset.openInYouTubeMusic
import local.humset.sized
import uniffi.humset_core.PageId
import uniffi.humset_core.RepeatMode
import uniffi.humset_core.Track

/** The whole screen for the song. Always dark, so the cover is the brightest thing on it. */
@Composable
fun NowPlayingScreen() {
    val palette = LocalPrefs.current.let { Palette.of(it.skin, true, it.black) }
    PaletteTheme(palette) {
        val entry = LocalPlayer.current.value.current ?: return@PaletteTheme
        CompositionLocalProvider(LocalTint provides rememberTint(entry.track.thumbnail, page = true)) { Stage(entry.track) }
    }
}

/** Swipe down, tap here or go back: all three close the player. */
@Composable
private fun Handle(modifier: Modifier) {
    val nav = LocalNav.current
    Box(
        modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", role = Role.Button) { nav.nowPlaying = false }
            .semantics { contentDescription = "Close player" },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(38.dp, 5.dp).background(veil(0.34f), CircleShape)) }
}

private enum class Open { QUEUE, MORE, SLEEP, SOUND, DEVICES }

@Composable
private fun Stage(track: Track) {
    val app = App.instance
    val nav = LocalNav.current
    val prefs = LocalPrefs.current
    val tint = LocalTint.current
    val ps by LocalPlayer.current
    var lyrics by rememberSaveable { mutableStateOf(false) }
    var open by remember { mutableStateOf<Open?>(null) }
    val expand = LocalExpand.current

    val glass = rememberBackdrop()
    val view = LocalView.current
    val awake = prefs.keepScreenOn && ps.status == Status.Playing
    DisposableEffect(awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }

    // Back pulls the player down a little before it lets go, so you can change your mind.
    PredictiveBackHandler(nav.nowPlaying && nav.settings.isEmpty() && LocalMotion.current) { events ->
        try {
            events.collect { expand.peek(it.progress) }
            nav.back()
        } catch (e: CancellationException) {
            expand.settle(true)
            throw e
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize()
            // Nothing behind this screen should answer a touch.
            .pointerInput(Unit) { detectTapGestures { } }
            .pointerInput(Unit) {
                // The player shrinks back toward the bar under your finger; a flick finishes the job.
                val speed = VelocityTracker()
                detectVerticalDragGestures(
                    onDragStart = { speed.resetTracking() },
                    onDragEnd = { if (!expand.release(speed.calculateVelocity().y)) nav.nowPlaying = false },
                    onDragCancel = { expand.settle(true) },
                ) { c, dy ->
                    speed.addPosition(c.uptimeMillis, c.position + Offset(0f, expand.card().top))
                    expand.drag(dy)
                }
            },
    ) {
        // On its side the phone shows the cover and the controls next to each other, each with the full height.
        val wide = maxWidth > maxHeight && maxWidth > 560.dp
        val low = wide && maxHeight < 480.dp
        val small = maxHeight < 700.dp || maxWidth < 350.dp
        val column = minOf(maxWidth, 560.dp)
        val full = prefs.cover == CoverStyle.FULL && !wide
        Box(Modifier.fillMaxSize().capture(glass)) {
            AmbientBackdrop(track.thumbnail, tint, strength = 1.6f, player = true)
            if (full) {
                androidx.compose.animation.AnimatedVisibility(!lyrics, enter = fadeIn(tween(250)), exit = fadeOut(tween(200))) {
                    CoverPager(ps, Modifier.fillMaxWidth().height(this@BoxWithConstraints.maxHeight * 0.62f))
                }
            }
        }

        CompositionLocalProvider(LocalBackdrop provides glass, LocalScene provides glass) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!low) Handle(Modifier.size(160.dp, 44.dp))
            val stage: @Composable (Modifier) -> Unit = { m ->
                AnimatedContent(lyrics, m, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(180)) }, label = "stage") { l ->
                    if (l) Box(Modifier.padding(top = if (low) 24.dp else 0.dp)) { LyricsPanel(track.id) } else if (full) Spacer(Modifier.fillMaxSize()) else CoverPager(ps, Modifier.fillMaxSize(), fade = wide)
                }
            }
            val controls: @Composable (Modifier) -> Unit = { m ->
                Column(m) {
                    TitleRow(track, small) { open = Open.MORE }
                    (ps.status as? Status.Failed)?.let { f ->
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(f.reason, style = sans(13, FontWeight.Medium, Warn), maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (f.verification) {
                                GhostPill("Open in YouTube Music") { app.openInYouTubeMusic(track.id) }
                            } else {
                                GhostPill("Retry") { app.player.retry() }
                            }
                        }
                    }
                    Spacer(Modifier.height(if (small) 8.dp else 16.dp))
                    Scrubber(ps, track.id)
                    Spacer(Modifier.height(if (small) 4.dp else 10.dp))
                    Transport(ps, small)
                    if (prefs.volumeBar && (!small || low && this@BoxWithConstraints.maxHeight >= 370.dp)) { Spacer(Modifier.height(if (small) 2.dp else 14.dp)); VolumeLine() }
                    Spacer(Modifier.height(if (small) 10.dp else 16.dp))
                    BottomActions(lyrics) { if (it == null) lyrics = !lyrics else open = it }
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    stage(Modifier.weight(1f).fillMaxHeight())
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { controls(Modifier.widthIn(max = 520.dp)) }
                }
            } else {
                stage(Modifier.weight(1f).fillMaxWidth())
                Spacer(Modifier.height(if (small) 6.dp else 14.dp))
                controls(Modifier.width(column).padding(horizontal = if (small) 20.dp else 26.dp))
            }
        }
        // There is no height to spare for a row of its own.
        if (low) Box(Modifier.fillMaxWidth(0.5f).statusBarsPadding(), contentAlignment = Alignment.TopCenter) { Handle(Modifier.size(120.dp, 24.dp)) }
        }
    }
    CompositionLocalProvider(LocalScene provides glass) { when (open) {
        Open.QUEUE -> QueueSheet { open = null }
        Open.SLEEP -> SleepSheet { open = null }
        Open.DEVICES -> DevicesSheet { open = null }
        Open.SOUND -> Sheet({ open = null }) { SheetTitle("Sound"); SoundControls() }
        Open.MORE -> TrackSheet(track, extra = { hide ->
            SheetRow(Icons.Rounded.PaletteIcon, "Change this screen's look") { nav.openSettings(SettingsPage.PLAYER); hide() }
        }) { open = null }
        null -> Unit
    } }
}

// ----- the cover -----

/** Covers you can swipe to change song; with [fade] the ones beside it melt away at the edges. Double-tap a side to jump in the song, or the middle to like it. */
@Composable
private fun CoverPager(ps: PlayerState, modifier: Modifier, fade: Boolean = false) {
    val app = App.instance
    val player = app.player
    val style = LocalPrefs.current.cover
    val expand = LocalExpand.current
    val coverRound = with(LocalDensity.current) { corner(16.dp).toPx() }
    LaunchedEffect(style, coverRound) { expand.artRound = if (style == CoverStyle.VINYL) -1f else coverRound }
    val step by rememberUpdatedState(LocalPrefs.current.seekStep)
    val entries = ps.queue.entries
    if (entries.isEmpty()) return
    val index = (ps.queue.current?.toInt() ?: 0).coerceIn(0, entries.lastIndex)
    val pager = rememberPagerState(initialPage = index) { entries.size }
    val feel = rememberFeel()
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hint) { if (hint != null) { delay(700); hint = null } }

    // Only a finger may change the song. Following the queue also moves the pager, and
    // that must never be mistaken for a choice.
    var byHand by remember { mutableStateOf(false) }
    LaunchedEffect(pager) { pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) byHand = true } }
    LaunchedEffect(index, entries.size) {
        if (pager.currentPage != index) {
            byHand = false
            if ((pager.currentPage - index).absoluteValue > 3) pager.scrollToPage(index) else pager.animateScrollToPage(index)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress to pager.settledPage }.collectLatest { (moving, page) ->
            if (moving || !byHand) return@collectLatest
            byHand = false
            val q = player.state.value.queue
            if (page != q.current?.toInt()) {
                feel.tick()
                q.entries.getOrNull(page)?.let { player.jump(it.uid) }
            }
        }
    }

    val playing = ps.status == Status.Playing
    val lift = animateFloatAsState(if (playing) 1f else 0.84f, spring(0.62f, 260f), label = "lift")
    val spin = rememberPhase(playing && style == CoverStyle.VINYL && LocalMotion.current, 9_000)
    val track by rememberUpdatedState(ps.current?.track)
    BoxWithConstraints(
        modifier.pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { o ->
                feel.thud()
                when {
                    o.x < size.width * 0.35f -> { player.nudge(-step); hint = "−$step s" }
                    o.x > size.width * 0.65f -> { player.nudge(step); hint = "+$step s" }
                    else -> track?.let { if (!App.instance.likes.has(it.id)) toggleLike(it) else hint = "♥" }
                }
            })
        },
        contentAlignment = Alignment.Center,
    ) {
        val full = style == CoverStyle.FULL && maxHeight > maxWidth * 0.8f
        val side = if (full) maxWidth else minOf(maxWidth - 52.dp, maxHeight - if (fade) 40.dp else 16.dp).coerceAtLeast(80.dp)
        HorizontalPager(
            pager,
            Modifier.fillMaxSize().then(
                if (full) {
                    // The picture melts into the backdrop instead of ending in an edge.
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                        drawContent()
                        drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.55f), 0.2f to Color.Black, 0.62f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                    }
                } else if (fade) {
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                        drawContent()
                        drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.07f to Color.Black, 0.93f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                    }
                } else Modifier,
            ),
            contentPadding = PaddingValues(horizontal = (maxWidth - side) / 2),
            beyondViewportPageCount = 1,
            key = { entries.getOrNull(it)?.uid?.toLong() ?: -it.toLong() - 1 },
        ) { page ->
            val e = entries.getOrNull(page) ?: return@HorizontalPager
            val here = page == index
            if (full) {
                AsyncImage(
                    sized(e.track.thumbnail, 1080), null,
                    Modifier.fillMaxSize().then(if (here) Modifier.onGloballyPositioned { c -> expand.art = c.coverRect(expand); expand.artRound = 0f } else Modifier)
                        .graphicsLayer { alpha = if (here && expand.e > 0.001f && expand.e < 0.999f) 0f else 1f },
                    contentScale = ContentScale.Crop,
                )
                return@HorizontalPager
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val place = Modifier.graphicsLayer {
                    val off = (pager.currentPage - page) + pager.currentPageOffsetFraction
                    val k = off.absoluteValue.coerceIn(0f, 1f)
                    val s = (if (here) lift.value else 0.9f) * (1f - 0.1f * k)
                    scaleX = s; scaleY = s
                    // While the player opens or closes, the flying cover stands in for this one.
                    val flying = here && expand.e > 0.001f && expand.e < 0.999f
                    alpha = if (flying) 0f else 1f - 0.5f * k
                }.then(if (here) Modifier.onGloballyPositioned { c -> expand.art = c.coverRect(expand) } else Modifier)
                if (style == CoverStyle.VINYL) {
                    Vinyl(e.track.thumbnail, side, place) { if (here) spin.value * 360f else 0f }
                } else {
                    val shape = RoundedCornerShape(corner(16.dp))
                    Artwork(
                        e.track.thumbnail, side, 16.dp,
                        modifier = place.shadow(if (here) 28.dp else 8.dp, shape),
                    )
                }
            }
        }
        AnimatedVisibility(hint != null, enter = fadeIn(tween(80)), exit = fadeOut(tween(250))) {
            var shown by remember { mutableStateOf("") }
            hint?.let { shown = it }
            Text(shown, style = display(22), modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 22.dp, vertical = 12.dp))
        }
    }
}

/** Where this cover sits in the open player: its place now, less how far the card has yet to rise. */
private fun LayoutCoordinates.coverRect(expand: Expand): Rect {
    val a = localToRoot(Offset.Zero)
    val b = localToRoot(Offset(size.width.toFloat(), size.height.toFloat()))
    val r = Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y)).translate(0f, -expand.card().top)
    if (expand.artRound < 0f || expand.artRound >= r.width / 2) expand.artRound = r.width / 2
    return r
}

/** The cover as the label of a record that turns while it plays. */
@Composable
private fun Vinyl(url: String?, side: Dp, modifier: Modifier, angle: () -> Float) {
    Box(modifier.size(side).shadow(24.dp, CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            drawCircle(Color(0xFF0B0B0D), r)
            var g = r * 0.64f
            while (g < r * 0.97f) {
                drawCircle(Color.White.copy(alpha = 0.055f), g, style = Stroke(1f))
                g += r * 0.028f
            }
            // Light catching the grooves stays put while the record turns under it.
            drawCircle(
                Brush.sweepGradient(
                    0f to Color.Transparent, 0.1f to Color.White.copy(alpha = 0.13f), 0.2f to Color.Transparent,
                    0.5f to Color.Transparent, 0.6f to Color.White.copy(alpha = 0.13f), 0.7f to Color.Transparent, 1f to Color.Transparent,
                ), r,
            )
        }
        Artwork(url, side * 0.6f, circle = true, modifier = Modifier.graphicsLayer { rotationZ = angle() })
        Box(Modifier.size(side * 0.045f).clip(CircleShape).background(Color(0xFF0B0B0D)))
    }
}

// ----- title -----

@Composable
private fun TitleRow(track: Track, small: Boolean, more: () -> Unit) {
    val nav = LocalNav.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        AnimatedContent(track, Modifier.weight(1f), transitionSpec = {
            (fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 10 }) togetherWith fadeOut(tween(120))
        }, contentKey = { it.id }, label = "title") { t ->
            Column {
                Text(
                    t.title, style = display(if (small) 18 else 20), maxLines = 1,
                    modifier = if (LocalMotion.current) Modifier.basicMarquee() else Modifier, overflow = if (LocalMotion.current) TextOverflow.Clip else TextOverflow.Ellipsis,
                )
                val artist = t.artists.firstOrNull { it.id != null }
                Text(
                    t.artistLine, style = sans(if (small) 15 else 18, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = artist != null, onClickLabel = "Go to artist") { nav.open(PageId.Artist(artist!!.id!!)) }.padding(vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        LikeButton(track)
        Box(Modifier.size(44.dp).pressable(CircleShape, 0.88f, haptic = true, onClick = more), contentAlignment = Alignment.Center) {
            Box(Modifier.size(32.dp).background(veil(0.13f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MoreHoriz, "More", tint = Ink1, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Likes the song on YouTube; without a sign-in the like waits on this phone until there is one. */
@Composable
private fun LikeButton(track: Track) {
    val app = App.instance
    val liked by app.likes.ids.collectAsState()
    val on = track.id in liked
    val feel = rememberFeel()
    val pop = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(remember { MutableInteractionSource() }, null, role = Role.Checkbox) {
            feel.thud()
            app.likes.set(track, !on)
            scope.launch { pop.snapTo(0.7f); pop.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(32.dp).background(veil(0.13f), CircleShape))
        Icon(
            if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (on) "Unlike" else "Like",
            tint = if (on) LocalTint.current.accent else Ink1, modifier = Modifier.size(19.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value },
        )
    }
}

// ----- progress -----

/** Drag or tap to seek. Only the drawing follows the song; nothing recomposes for it. */
@Composable
private fun Scrubber(ps: PlayerState, trackId: String) {
    val player = App.instance.player
    val style = LocalPrefs.current.scrub
    val tint = LocalTint.current
    val position = player.position.collectAsState()
    var dragging by remember { mutableFloatStateOf(-1f) }
    val dur by rememberUpdatedState(ps.duration.coerceAtLeast(1.0))
    // A song restored from last time may not have told its length yet: no seeking until it has.
    val known by rememberUpdatedState(ps.duration > 1.0)
    val frac = { if (!known) 0f else if (dragging >= 0f) dragging else (position.value / dur).toFloat().coerceIn(0f, 1f) }
    val moving = ps.status == Status.Playing && LocalMotion.current && style == ScrubStyle.WAVE
    val amp = animateFloatAsState(if (moving && dragging < 0f) 1f else 0f, tween(400), label = "amp")
    val phase = rememberPhase(moving, 1_600)
    val line = style == ScrubStyle.LINE
    val thumb = animateDpAsState(if (dragging >= 0f) 18.dp else 14.dp, label = "thumb")
    val thick = animateDpAsState(if (line) (if (dragging >= 0f) 13.dp else 7.dp) else if (dragging >= 0f) 7.dp else 4.dp, spring(0.7f, Spring.StiffnessMediumLow), label = "thick")
    val feel = rememberFeel()
    // A pattern of its own for each song; it isn't measured from the sound.
    val bars = remember(trackId) { val r = java.util.Random(trackId.hashCode().toLong()); FloatArray(56) { 0.25f + 0.75f * r.nextFloat() * (0.6f + 0.4f * sin(it / 5.0).toFloat()) } }
    val path = remember { Path() }
    val steps by remember { derivedStateOf { (frac() * 100).toInt() } }
    Column {
        Canvas(
            Modifier.fillMaxWidth().height(if (line) 34.dp else 44.dp)
                .semantics {
                    contentDescription = "Position in the song"
                    stateDescription = formatTime(steps / 100.0 * dur) + " of " + formatTime(dur)
                    progressBarRangeInfo = ProgressBarRangeInfo(steps / 100f, 0f..1f)
                    setProgress { if (known) player.seek(it.coerceIn(0f, 1f) * dur); known }
                }
                .pointerInput(Unit) { detectTapGestures { o -> if (!known) return@detectTapGestures; feel.tick(); player.seek((o.x / size.width).coerceIn(0f, 1f) * dur) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragging = (o.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { if (known && dragging >= 0f) player.seek(dragging * dur); dragging = -1f },
                        onDragCancel = { dragging = -1f },
                    ) { change, _ -> change.consume(); dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
                },
        ) {
            val x = size.width * frac()
            when (style) {
                ScrubStyle.BARS -> drawBars(bars, x, tint.accent)
                ScrubStyle.LINE -> drawPlainLine(x, thick.value.toPx())
                else -> drawLineScrubber(path, x, if (amp.value > 0.01f) amp.value else 0f, { phase.value }, tint.accent, thumb.value.toPx(), thick.value.toPx())
            }
        }
        Row(Modifier.fillMaxWidth()) {
            val done by remember { derivedStateOf { formatTime(if (known) frac() * dur else position.value) } }
            val left by remember { derivedStateOf { if (known) "-" + formatTime(dur - frac() * dur) else "" } }
            Text(done, style = sans(12, FontWeight.Medium, Ink3))
            Spacer(Modifier.weight(1f))
            Text(left, style = sans(12, FontWeight.Medium, Ink3))
        }
    }
}

private fun DrawScope.drawLineScrubber(path: Path, x: Float, amp: Float, phase: () -> Float, accent: Color, thumb: Float, stroke: Float) {
    val mid = size.height / 2
    val cap = stroke / 2
    drawLine(Color.White.copy(alpha = 0.18f), Offset(if (amp == 0f) cap else x, mid), Offset(size.width - cap, mid), stroke, StrokeCap.Round)
    if (amp == 0f) {
        drawLine(accent, Offset(cap, mid), Offset(x.coerceIn(cap, size.width - cap), mid), stroke, StrokeCap.Round)
    } else {
        val a = 3.4.dp.toPx() * amp
        val wl = 28.dp.toPx()
        val p = phase()
        val step = 3.dp.toPx()
        path.rewind()
        path.moveTo(0f, mid + a * sin(2 * PI * -p).toFloat())
        var px = step
        while (px < x) {
            // Settle onto the line near the thumb, so the two always meet.
            val ease = ((x - px) / wl).coerceAtMost(1f)
            path.lineTo(px, mid + a * ease * sin(2 * PI * (px / wl - p)).toFloat())
            px += step
        }
        path.lineTo(x, mid)
        drawPath(path, accent, style = Stroke(stroke, cap = StrokeCap.Round))
    }
    if (thumb > 1f) drawCircle(Color.White, thumb / 2, Offset(x.coerceIn(thumb / 2, size.width - thumb / 2), mid))
}

private fun DrawScope.drawBars(bars: FloatArray, x: Float, accent: Color) {
    val gap = size.width / bars.size
    val w = gap * 0.58f
    bars.forEachIndexed { i, v ->
        val h = size.height * 0.82f * v
        val left = i * gap
        drawRoundRect(
            if (left + w / 2 <= x) accent else Color.White.copy(alpha = 0.24f),
            Offset(left, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2),
        )
    }
}

// ----- transport -----

@Composable
private fun Transport(ps: PlayerState, small: Boolean) {
    val player = App.instance.player
    val active = ps.status.isActive
    val play = if (small) 62.dp else 76.dp
    val skip = if (small) 54.dp else 64.dp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SmallToggle(Icons.Rounded.Shuffle, "Shuffle", if (ps.queue.shuffle) "On" else "Off", ps.queue.shuffle) { player.toggleShuffle() }
        Box(Modifier.size(skip).pressable(CircleShape, 0.82f, haptic = true) { player.previous() }, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.FastRewind, "Previous", tint = Ink1, modifier = Modifier.size(skip * 0.72f))
        }
        Box(Modifier.size(play).pressable(CircleShape, 0.82f, haptic = true) { player.togglePlayPause() }, contentAlignment = Alignment.Center) {
            if (ps.status == Status.Loading || ps.status == Status.Buffering) Bars(true, Ink1, 28.dp)
            else AnimatedContent(active, transitionSpec = { (fadeIn(tween(130)) + scaleIn(spring(0.6f, 500f), 0.6f)) togetherWith (fadeOut(tween(90)) + scaleOut(tween(90), 0.7f)) }, label = "play") { on ->
                Icon(if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (on) "Pause" else "Play", tint = Ink1, modifier = Modifier.size(play * 0.86f))
            }
        }
        Box(Modifier.size(skip).pressable(CircleShape, 0.82f, haptic = true) { player.next() }, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.FastForward, "Next", tint = Ink1, modifier = Modifier.size(skip * 0.72f))
        }
        val repeat = ps.queue.repeat
        SmallToggle(
            if (repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat",
            when (repeat) { RepeatMode.OFF -> "Off"; RepeatMode.ALL -> "Whole queue"; RepeatMode.ONE -> "This song" }, repeat != RepeatMode.OFF,
        ) { player.cycleRepeat() }
    }
}

/** The phone's own volume, the same one the side keys move. */
@Composable
private fun VolumeLine() {
    val link = App.instance.link
    val now by link.loudness.collectAsState()
    var held by remember { mutableStateOf<Float?>(null) }
    val v = held ?: now.toFloat()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.VolumeMute, null, tint = Ink3, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        LineSlider("Volume", v, "${(v * 100).toInt()} percent", Modifier.weight(1f), { held = it; link.setVolume(it.toDouble()) }) { held = null }
        Spacer(Modifier.width(12.dp))
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = Ink3, modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun SmallToggle(icon: ImageVector, label: String, state: String, on: Boolean, onClick: () -> Unit) {
    val c by animateColorAsState(if (on) LocalTint.current.accent else Ink2, label = label)
    Box(
        Modifier.size(46.dp).pressable(CircleShape, haptic = true, onClick = onClick).semantics { stateDescription = state },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = c, modifier = Modifier.size(24.dp))
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(4.dp).clip(CircleShape).background(c))
    }
}

/** Lyrics, sleep timer, sound and queue, on the same strip of glass as the tabs. */
@Composable
private fun BottomActions(lyrics: Boolean, show: (Open?) -> Unit) {
    val sleep by App.instance.player.sleep.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sleep) { while (sleep != null) { now = System.currentTimeMillis(); delay(15_000) } }
    val timer = sleep?.let { s -> if (s == PlayerController.END_OF_SONG) "Song end" else "${((s - now + 59_999) / 60_000).coerceAtLeast(1)} min" } ?: "Sleep"
    val mac by App.instance.link.mac.collectAsState()
    GlassBar(
        listOfNotNull(
            BarItem(Icons.Outlined.Lyrics, Icons.Rounded.Lyrics, "Lyrics"),
            BarItem(if (sleep != null) Icons.Rounded.Bedtime else Icons.Outlined.Bedtime, Icons.Rounded.Bedtime, timer),
            BarItem(Icons.Rounded.Tune, Icons.Rounded.Tune, "Sound"),
            BarItem(Icons.AutoMirrored.Rounded.QueueMusic, Icons.AutoMirrored.Rounded.QueueMusic, "Queue"),
            if (mac != null) BarItem(Icons.Rounded.LaptopMac, Icons.Rounded.LaptopMac, "Mac") else null,
        ),
        if (lyrics) 0 else -1, tabs = false,
    ) { show(listOf(null, Open.SLEEP, Open.SOUND, Open.QUEUE, Open.DEVICES)[it]) }
}

@Composable
private fun SleepSheet(close: () -> Unit) {
    val player = App.instance.player
    val sleep by player.sleep.collectAsState()
    Sheet(close) { hide ->
        SheetTitle("Sleep timer", "The music fades out, then stops.")
        Column(Modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(listOf(5 to "5 min", 15 to "15 min", 30 to "30 min"), listOf(45 to "45 min", 60 to "1 hour", 90 to "1½ hours")).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (m, label) -> SleepOption(label, Modifier.weight(1f)) { player.setSleepTimer(m); hide() } }
                }
            }
            SleepOption("When this song ends", Modifier.fillMaxWidth()) { player.setSleepTimer(0); hide() }
            if (sleep != null) SleepOption("Turn off the timer", Modifier.fillMaxWidth()) { player.setSleepTimer(null); hide() }
        }
    }
}

@Composable
private fun SleepOption(label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(corner(14.dp))
    Box(modifier.pressable(shape, haptic = true, onClick = onClick).glass(shape).height(54.dp), contentAlignment = Alignment.Center) {
        Text(label, style = sans(15, FontWeight.SemiBold), maxLines = 1)
    }
}

// ----- mini player -----

/**
 * The bar above the tabs, or between the two buttons they fold into. Tap or swipe up to open; swipe
 * sideways to change song. Without [glass] it lies on glass that is already there, which can follow [dx].
 */
@Composable
fun MiniPlayer(
    folded: Boolean, modifier: Modifier = Modifier, glass: Boolean = true, dx: Animatable<Float, AnimationVector1D> = remember { Animatable(0f) }, open: () -> Unit,
) {
    val player = App.instance.player
    val ps by LocalPlayer.current
    val e = ps.current ?: return
    val tint = LocalTint.current
    val palette = LocalPalette.current
    val feel = rememberFeel()
    val scope = rememberCoroutineScope()
    val jelly = if (glass) rememberJelly() else null
    val expand = LocalExpand.current
    val roundPx = with(LocalDensity.current) { 29.dp.toPx() }
    val far = with(LocalDensity.current) { 80.dp.toPx() }
    val position = player.position.collectAsState()
    val duration by rememberUpdatedState(ps.duration)
    val active = ps.status.isActive
    val round = 29.dp
    val line = animateFloatAsState(if (folded) 0f else 1f, label = "line")
    // Until something is played here, it offers what you left off with, and says if that was on the Mac.
    val touched by player.touched.collectAsState()
    val from = remember(e.uid, touched) { if (touched) null else App.instance.client.core.handoff()?.device?.takeIf { it != App.instance.device } }
    val art by animateDpAsState(if (folded) 34.dp else 40.dp, label = "art")
    Box(
        modifier.gives(jelly)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val at = dx.value
                        if (at < -far) { feel.tick(); player.next() } else if (at > far) { feel.tick(); player.previous() }
                        scope.launch { dx.animateTo(0f, spring(0.5f, 320f)) }
                    },
                    onDragCancel = { scope.launch { dx.animateTo(0f) } },
                ) { _, a -> scope.launch { dx.snapTo(dx.value + a) } }
            }
            .pointerInput(Unit) {
                // Pull up and the player grows out of the bar under your finger.
                val speed = VelocityTracker()
                detectVerticalDragGestures(
                    onDragStart = { speed.resetTracking() },
                    onDragEnd = { if (expand.release(speed.calculateVelocity().y)) open() },
                    onDragCancel = { expand.settle(false) },
                ) { c, a -> speed.addPosition(c.uptimeMillis, c.position); expand.drag(a) }
            }
            .onGloballyPositioned { expand.barAt(it, roundPx) }
            .graphicsLayer { alpha = 1f - (expand.e / 0.16f).coerceIn(0f, 1f) }
            .then(if (glass) Modifier.liquidGlass(round, jelly = jelly) else Modifier).clip(RoundedCornerShape(round))
            .clickable(onClickLabel = "Open player", onClick = open)
            .drawWithContent {
                drawContent()
                val k = if (duration > 0) (position.value / duration).toFloat().coerceIn(0f, 1f) else 0f
                val h = 2.dp.toPx()
                val from = 28.dp.toPx()
                val y = size.height - 3.5.dp.toPx()
                drawLine(palette.ink.copy(alpha = 0.14f * line.value), Offset(from, y), Offset(size.width - from, y), h, StrokeCap.Round)
                if (k > 0f) drawLine(palette.ink, Offset(from, y), Offset(from + (size.width - 2 * from) * k, y), h, StrokeCap.Round, alpha = 0.75f * line.value)
            },
    ) {
        Row(
            Modifier.fillMaxSize().padding(start = 14.dp, end = 6.dp).graphicsLayer {
                translationX = dx.value * 0.5f
                alpha = 1f - (dx.value.absoluteValue / (far * 3)).coerceIn(0f, 0.6f)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(
                e.track.thumbnail, art, 9.dp, decode = 180.dp,
                modifier = Modifier.onGloballyPositioned { expand.artAt(it) },
            )
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(e.track.title, style = sans(14, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val failed = ps.status as? Status.Failed
                Text(failed?.reason ?: if (from != null && !active) "From $from" else e.track.artistLine, style = sans(13, FontWeight.Normal, if (failed != null) Warn else Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(48.dp).pressable(CircleShape, 0.88f, haptic = true) { if (ps.status is Status.Failed) player.retry() else player.togglePlayPause() }, contentAlignment = Alignment.Center) {
                when {
                    ps.status == Status.Loading || ps.status == Status.Buffering -> Bars(true, Ink1, 16.dp)
                    active -> Icon(Icons.Rounded.Pause, "Pause", tint = Ink1, modifier = Modifier.size(30.dp))
                    else -> Icon(Icons.Rounded.PlayArrow, "Play", tint = Ink1, modifier = Modifier.size(32.dp))
                }
            }
            AnimatedVisibility(!folded, enter = fadeIn() + expandHorizontally(), exit = fadeOut(tween(90)) + shrinkHorizontally()) {
                Box(Modifier.size(48.dp).pressable(CircleShape, 0.88f, haptic = true) { player.next() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.FastForward, "Next", tint = Ink1, modifier = Modifier.size(27.dp))
                }
            }
        }
    }
}
