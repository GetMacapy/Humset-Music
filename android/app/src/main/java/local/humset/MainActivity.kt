package local.humset

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.union
import local.humset.ui.LocalSides
import local.humset.ui.Sides
import local.humset.ui.GlassBar
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import local.humset.Refresh
import local.humset.ui.SettingsLight
import local.humset.sized
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.math.roundToInt
import coil3.request.ImageRequest
import coil3.compose.AsyncImage
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Rect
import local.humset.ui.PaletteTheme
import local.humset.ui.Palette
import local.humset.ui.CardShape
import local.humset.ui.LocalExpand
import local.humset.ui.Expand
import local.humset.ui.LikedHereScreen
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.ui.unit.IntOffset
import local.humset.ui.pressable
import local.humset.ui.KeptScreen
import local.humset.ui.DownloadsScreen
import local.humset.ui.PageStack
import android.content.Intent
import android.Manifest
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.input.pointer.pointerInput
import local.humset.ui.Entry
import local.humset.ui.AmbientBackdrop
import local.humset.ui.BarItem
import local.humset.ui.HumsetTheme
import local.humset.ui.DetailScreen
import local.humset.ui.DevicesSheet
import local.humset.ui.FOLD_DROP
import local.humset.ui.FoldingDock
import local.humset.ui.LocalPrefs
import local.humset.ui.LocalScene
import local.humset.ui.foldState
import local.humset.ui.rememberFold
import local.humset.ui.HomeScreen
import local.humset.ui.Ink2
import local.humset.ui.LibraryScreen
import local.humset.ui.LocalBackdrop
import local.humset.ui.LocalDock
import local.humset.ui.LocalEntry
import local.humset.ui.LocalMotion
import local.humset.ui.LocalNav
import local.humset.ui.LocalPalette
import local.humset.ui.LocalPlayer
import local.humset.ui.LocalPlaylistScreen
import local.humset.ui.LocalTint
import local.humset.ui.LocalWindow
import local.humset.ui.MacStrip
import local.humset.ui.MiniPlayer
import local.humset.ui.Nav
import local.humset.ui.NoticeBar
import local.humset.ui.NowPlayingScreen
import local.humset.ui.RoundButton
import local.humset.ui.Screen
import local.humset.ui.SearchScreen
import local.humset.ui.SettingsScreen
import local.humset.ui.capture
import local.humset.ui.liquidGlass
import local.humset.ui.rememberBackdrop
import local.humset.ui.rememberTint
import local.humset.ui.sans
import local.humset.ui.softEdge

/** Whether the status bar needs light icons. Read again each time the phone rotates. */
private var barsDark = true
private val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { barsDark }

class MainActivity : ComponentActivity() {
    private var controller: ListenableFuture<MediaController>? = null
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(bars, bars)
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        // Asked when the first song plays, which is when the notification has a use.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch {
                App.instance.player.touched.first { it }
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setContent { HumsetTheme { Root() } }
        // Ask the screen for its fastest refresh rate, unless the person chose to save battery.
        lifecycleScope.launch {
            App.instance.settings.flow.map { it.refresh }.distinctUntilChanged().collect { refresh(it == Refresh.HIGHEST) }
        }
        if (savedInstanceState == null) shared(intent)
    }

    /**
     * Many phones keep an app at 60 Hz unless it asks for more. This picks the fastest mode at the
     * current resolution, or the one nearest 60 Hz.
     */
    @Suppress("DEPRECATION")
    private fun refresh(fast: Boolean) {
        val d = (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay) ?: return
        val now = d.mode
        val same = d.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        val pick = (if (fast) same.maxByOrNull { it.refreshRate } else same.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }) ?: return
        android.util.Log.i("Humset", "display modes ${same.map { it.refreshRate }}, asking for ${pick.refreshRate} Hz")
        window.attributes = window.attributes.also { it.preferredDisplayModeId = pick.modeId }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
    }

    /** Someone chose Humset Music under "Share" in YouTube or YouTube Music. */
    private fun shared(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { App.instance.openLink(it) }
    }

    override fun onStart() {
        super.onStart()
        // Connecting to the session keeps the playback service (and its notification) alive.
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onResume() {
        super.onResume()
        App.instance.sync.foreground = true
        App.instance.link.poke()
        App.instance.player.getReady()
        App.instance.downloads.kick()
        ReadyService.update(this)
        App.instance.sync.syncSoon()
    }

    override fun onPause() {
        App.instance.sync.foreground = false
        App.instance.sync.syncSoon()
        super.onPause()
    }

    override fun onStop() {
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onStop()
    }
}

@Composable
private fun ComponentActivity.Root() {
    val app = App.instance
    val nav = app.nav
    val player = app.player.state.collectAsState()
    val thumb by remember { derivedStateOf { player.value.current?.track?.thumbnail } }
    val loaded by remember { derivedStateOf { player.value.current != null } }
    // The play bar is always at the bottom, on every tab, from the moment there is a song to show.
    val playing = loaded
    val tint = rememberTint(thumb)
    val palette = LocalPalette.current
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { DpSize(it.width.toDp(), it.height.toDp()) } }
    // Wide screens get their tabs down the side and keep the height for music.
    val wide = window.width >= 600.dp
    val barBelow = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().coerceAtLeast(10.dp)
    // On its side a phone has its camera, and with buttons its navigation bar, left or right of the page.
    val cut = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues().let {
        Sides(it.calculateLeftPadding(LayoutDirection.Ltr), it.calculateRightPadding(LayoutDirection.Ltr))
    }
    val sides = if (wide) Sides(cut.start.coerceAtLeast(12.dp) + 88.dp, cut.end) else cut
    val mac by app.link.mac.collectAsState()
    val onMac = mac?.active == true
    val dock = barBelow + (if (wide) 0.dp else 60.dp) + (if (playing) 66.dp else 0.dp) + if (onMac) 52.dp else 0.dp
    BackHandler(enabled = nav.canGoBack) { nav.back() }
    val kept = rememberSaveableStateHolder()
    DisposableEffect(nav) {
        nav.onGone = { kept.removeState(it) }
        onDispose { nav.onGone = {} }
    }
    val inSettings = nav.settings.isNotEmpty()
    val folding = rememberFold()
    LaunchedEffect(nav.top.id, nav.toTop) { folding.on = false }
    val folded = folding.on && playing && !wide && LocalPrefs.current.foldBar
    val fold = foldState(folded)

    // The player grows out of the play bar; see PlayerCard.
    val moveScope = rememberCoroutineScope()
    val expand = remember { Expand(moveScope) }
    val view = LocalView.current
    LaunchedEffect(view) {
        val radius = if (Build.VERSION.SDK_INT >= 31) view.rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius else null
        expand.corner = (radius ?: 0).toFloat().takeIf { it > 0f } ?: (32 * view.resources.displayMetrics.density)
    }
    val want = nav.nowPlaying && playing
    LaunchedEffect(want) { if (expand.open != want) expand.settle(want) }

    // Settings comes up from the bottom edge and goes back down to it.
    val motion = LocalMotion.current
    val rise = if (motion) slideInVertically(spring(0.94f, 330f, IntOffset.VisibilityThreshold)) { it } else fadeIn(tween(120))
    val fall = if (motion) slideOutVertically(spring(1f, 380f, IntOffset.VisibilityThreshold)) { it } else fadeOut(tween(120))

    val darkBars = palette.dark || (nav.nowPlaying && playing && !inSettings)
    LaunchedEffect(darkBars) {
        barsDark = darkBars
        enableEdgeToEdge(bars, bars)
    }

    CompositionLocalProvider(LocalNav provides nav, LocalTint provides tint, LocalPlayer provides player, LocalWindow provides window, LocalDock provides dock) {
        CompositionLocalProvider(LocalExpand provides expand) {
            Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { expand.screen = it.toSize() }) {
                val glass = rememberBackdrop()
                // The app under the player. As the player comes up it sinks back and dims, the way
                // a page does under a sheet; once the player fills the screen it isn't drawn at all.
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val e = expand.e
                        if (e > 0f) {
                            val s = 1f - 0.075f * e
                            scaleX = s; scaleY = s
                            clip = true
                            shape = RoundedCornerShape(expand.corner * e)
                        }
                        alpha = if (e >= 0.999f) 0f else 1f
                    },
                ) {
                    // Everything the glass can see. The glass itself is drawn after it, outside.
                    Box(Modifier.fillMaxSize().onGloballyPositioned { expand.ground = it }.capture(glass)) {
                        AmbientBackdrop(thumb, tint)
                        Box(Modifier.nestedScroll(folding)) { CompositionLocalProvider(LocalScene provides glass, LocalSides provides sides) { Pages(nav, nav.top, nav.below.takeIf { !inSettings && !(nav.nowPlaying && playing) }, kept) } }
                        // Takes the edge off whatever runs under the glass.
                        Box(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(dock + 24.dp).graphicsLayer { translationY = fold.value * 60.dp.toPx() }
                                .background(Brush.verticalGradient(listOf(Color.Transparent, palette.ground.copy(alpha = if (palette.dark) 0.6f else 0.45f)))),
                        )
                    }
                    CompositionLocalProvider(LocalBackdrop provides glass, LocalScene provides glass) {
                        TopChrome(nav, nav.top, nav.deep, false, sides)
                        Box(Modifier.fillMaxSize().padding(start = sides.start, end = sides.end)) {
                            Dock(nav, wide, playing, barBelow, folded, fold) { folding.on = false }
                        }
                        if (wide) GlassBar(TABS, nav.tab.ordinal, Modifier.align(Alignment.CenterStart).padding(start = sides.start - 88.dp), upright = true) { nav.select(StartTab.entries[it]) }
                    }
                    Box(Modifier.matchParentSize().drawBehind { expand.e.let { if (it > 0f) drawRect(Color.Black, alpha = 0.5f * it) } })
                }
                if (playing) PlayerCard(nav.nowPlaying)
                AnimatedVisibility(
                    inSettings,
                    enter = rise, exit = fall,
                ) {
                    // Rows of settings are hard to follow across a whole wide screen, so they keep to the middle.
                    val spare = ((window.width - 680.dp) / 2).coerceAtLeast(0.dp)
                    SettingsLayer(nav, kept, barBelow, Sides(maxOf(cut.start, spare), maxOf(cut.end, spare)), cut)
                }
                val up = inSettings || nav.nowPlaying && playing
                CompositionLocalProvider(LocalBackdrop provides if (up) null else glass) {
                    NoticeBar(Modifier.align(if (up) Alignment.TopCenter else Alignment.BottomCenter).then(if (up) Modifier.statusBarsPadding().padding(top = 56.dp) else Modifier.padding(start = sides.start, end = sides.end, bottom = dock).graphicsLayer { translationY = fold.value * FOLD_DROP.toPx() }))
                }
            }
        }
    }
}

/**
 * The player, grown out of the play bar. The card's size and corners, the cover's flight and the
 * fade between bar and player all follow one number, so a finger and a spring move it alike.
 */
@Composable
private fun PlayerCard(want: Boolean) {
    val expand = LocalExpand.current
    val up by remember { derivedStateOf { expand.p.value > 0f } }
    if (!up && !want) return
    val thumb = LocalPlayer.current.value.current?.track?.thumbnail
    val dark = LocalPrefs.current.let { Palette.of(it.skin, true, it.black) }
    PaletteTheme(dark) {
        val base = rememberTint(thumb, page = true).base
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val c = expand.card()
                translationY = c.top
                clip = true
                shape = CardShape(Rect(c.left, 0f, c.right, c.bottom - c.top), expand.radius())
            }.drawBehind { drawRect(base, alpha = (expand.e / 0.12f).coerceIn(0f, 1f)) },
        ) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = ((expand.e - 0.06f) / 0.4f).coerceIn(0f, 1f) }) { NowPlayingScreen() }
        }
        if (thumb != null) FlyingCover(thumb)
    }
}

/** The cover on its way between the bar and the player, drawn over both. */
@Composable
private fun FlyingCover(url: String) {
    val expand = LocalExpand.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val big = with(density) { 360.dp.roundToPx() }
    val small = with(density) { 180.dp.roundToPx() }
    val model = remember(url) {
        ImageRequest.Builder(context).data(sized(url, big)).size(big).memoryCacheKey("$url@$big").placeholderMemoryCacheKey("$url@$small").build()
    }
    AsyncImage(
        model, null, contentScale = ContentScale.Crop,
        modifier = Modifier.layout { m, c ->
            val r = expand.flight()
            val p = m.measure(Constraints.fixed(r.width.roundToInt().coerceAtLeast(1), r.height.roundToInt().coerceAtLeast(1)))
            layout(c.maxWidth, c.maxHeight) {
                p.placeWithLayer(r.left.roundToInt(), r.top.roundToInt()) {
                    val e = expand.e
                    alpha = if (e > 0.001f && e < 0.999f) 1f else 0f
                    clip = true
                    shape = RoundedCornerShape(expand.flightRound())
                    shadowElevation = 20.dp.toPx() * e
                }
            }
        },
    )
}

/** Settings, a place of its own over the whole app: no tabs, and closing it changes nothing below. */
@Composable
private fun SettingsLayer(nav: Nav, kept: SaveableStateHolder, below: Dp, sides: Sides, cut: Sides) {
    // The page in view last stays while the layer slides away.
    val held = remember { arrayOf(nav.settings.last()) }
    nav.settings.lastOrNull()?.let { held[0] = it }
    val entry = held[0]
    val glass = rememberBackdrop()
    Box(Modifier.fillMaxSize().background(LocalPalette.current.ground).pointerInput(Unit) { detectTapGestures { } }) {
        Box(Modifier.fillMaxSize().capture(glass)) {
            SettingsLight()
            CompositionLocalProvider(LocalScene provides glass, LocalDock provides below, LocalSides provides sides) {
                Pages(nav, entry, nav.settings.getOrNull(nav.settings.size - 2), kept)
            }
        }
        CompositionLocalProvider(LocalBackdrop provides glass, LocalScene provides glass) {
            TopChrome(nav, entry, true, nav.settings.size < 2, cut)
        }
    }
}

/** The screens of one layer. Each visit keeps its own scroll position until you leave it for good. */
@Composable
private fun Pages(nav: Nav, top: Entry, under: Entry?, kept: SaveableStateHolder) {
    PageStack(top, under, { nav.move }, nav::back) { entry ->
        kept.SaveableStateProvider(entry.id) { CompositionLocalProvider(LocalEntry provides entry.id) {
            when (val s = entry.screen) {
                is Screen.Root -> when (s.tab) {
                    StartTab.HOME -> HomeScreen()
                    StartTab.SEARCH -> SearchScreen()
                    StartTab.LIBRARY -> LibraryScreen()
                }
                is Screen.Settings -> SettingsScreen(s.page)
                is Screen.Detail -> DetailScreen(s.id)
                is Screen.Local -> LocalPlaylistScreen(s.id)
                Screen.Downloads -> DownloadsScreen()
                Screen.Liked -> LikedHereScreen()
                is Screen.Kept -> KeptScreen(s.key)
            }
        } }
    }
}

private val TABS = listOf(
    BarItem(Icons.Outlined.Home, Icons.Rounded.Home, "Home"),
    BarItem(Icons.Outlined.LibraryMusic, Icons.Rounded.LibraryMusic, "Library"),
    BarItem(Icons.Rounded.Search, Icons.Rounded.Search, "Search"),
)

/** Back (or Close, on the first page of Settings), the title once you've scrolled past it, and the page's own button, floating over the page. */
@Composable
private fun TopChrome(nav: Nav, entry: Entry, deep: Boolean, closes: Boolean, sides: Sides) {
    val bar = nav.bars[entry.id]
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val shown = deep && bar?.shown == true
    AnimatedVisibility(shown || !deep, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
        Box(Modifier.fillMaxWidth().height(status + if (shown) 76.dp else 14.dp).softEdge())
    }
    AnimatedVisibility(deep, enter = fadeIn(tween(220)), exit = fadeOut(tween(160))) {
    Row(Modifier.padding(top = status, start = sides.start, end = sides.end).fillMaxWidth().height(60.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (closes) RoundButton(Icons.Rounded.Close, "Close Settings") { nav.back() }
        else RoundButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Back") { nav.back() }
        val a by animateFloatAsState(if (shown) 1f else 0f, label = "title")
        Text(
            bar?.title ?: "", style = sans(16, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).graphicsLayer { alpha = a },
        )
        Box(Modifier.size(44.dp)) { bar?.trailing?.invoke() }
    }
    }
}

/** The mini player above the tabs, two pieces of glass floating over the page. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.Dock(nav: Nav, wide: Boolean, playing: Boolean, below: Dp, folded: Boolean, fold: State<Float>, unfold: () -> Unit) {
    Column(
        Modifier.align(Alignment.BottomCenter).widthIn(max = 620.dp).fillMaxWidth().padding(bottom = below),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val down = Modifier.graphicsLayer { translationY = fold.value * FOLD_DROP.toPx() }
        Offline(down)
        val mac by App.instance.link.mac.collectAsState()
        var devices by remember { mutableStateOf(false) }
        // After a pause the strip stays a while, so the same button plays again and a second
        // tap doesn't land on what is underneath.
        val macPlays = mac?.active == true
        val herePlays = LocalPlayer.current.value.status.isActive
        var strip by remember { mutableStateOf(macPlays) }
        LaunchedEffect(macPlays, herePlays) {
            if (!macPlays && strip) delay(if (herePlays) 4_000 else 60_000)
            strip = macPlays
        }
        AnimatedVisibility(!nav.nowPlaying && strip, enter = fadeIn(), exit = fadeOut()) {
            mac?.let { Box(down.padding(bottom = 8.dp)) { MacStrip(it) { devices = true } } }
        }
        if (devices) DevicesSheet { devices = false }
        Box(Modifier.padding(horizontal = 12.dp)) {
            if (wide) {
                androidx.compose.animation.AnimatedVisibility(playing, enter = fadeIn(), exit = fadeOut()) {
                    MiniPlayer(false, Modifier.fillMaxWidth().height(58.dp)) { nav.nowPlaying = true }
                }
            } else {
                FoldingDock(
                    TABS, nav.tab.ordinal, StartTab.SEARCH.ordinal, playing, true, folded, fold, unfold, { nav.nowPlaying = true },
                ) { nav.select(StartTab.entries[it]) }
            }
        }
    }
}

@Composable
private fun ColumnScope.Offline(modifier: Modifier) {
    val offline by App.instance.offline.collectAsState()
    val saved by App.instance.downloads.saved.collectAsState()
    val nav = LocalNav.current
    AnimatedVisibility(offline, modifier) {
        Row(
            Modifier.padding(bottom = 8.dp).pressable(haptic = true, label = "Open downloads") { nav.push(Screen.Downloads) }
                .liquidGlass(17.dp, tintAlpha = 0.6f, lift = 6.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.CloudOff, null, tint = Ink2, modifier = Modifier.size(16.dp))
            Text(if (saved.isEmpty()) "Offline. Songs you've heard lately still play." else "Offline. Your downloads still play.", style = sans(13, FontWeight.Medium))
        }
    }
}
