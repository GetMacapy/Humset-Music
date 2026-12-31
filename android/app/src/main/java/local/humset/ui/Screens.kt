package local.humset.ui

import androidx.compose.foundation.layout.ColumnScope
import local.humset.Pack
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import local.humset.App
import local.humset.formatTime
import local.humset.friendly
import local.humset.isCancel
import local.humset.sized
import uniffi.humset_core.CachePolicy
import uniffi.humset_core.Page
import uniffi.humset_core.PageId
import uniffi.humset_core.ShelfStyle
import uniffi.humset_core.Track

// ----- pages -----

/** What's in memory, then the saved copy, then the network, as on the Mac. */
@Composable
fun PageScreen(
    id: PageId,
    header: @Composable (Page, LazyListState) -> Unit,
    barTitle: (Page) -> String = { it.title },
) {
    val app = App.instance
    val nav = LocalNav.current
    var page by remember(id) { mutableStateOf(nav.pages[id]) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val gen by app.sync.generation.collectAsState()
    val ps = LocalPlayer.current
    val historyKey by remember(ps) { derivedStateOf { if (id == PageId.History) ps.value.current?.uid else null } }
    LaunchedEffect(id, attempt, gen, historyKey) {
        val core = app.client.core
        if (page == null) page = runCatching { app.client.call { core.page(it, id, CachePolicy.CACHE_ONLY) } }.getOrNull()
        try {
            val p = app.client.call { core.page(it, id, if (attempt > 0 || gen > 0) CachePolicy.NETWORK else CachePolicy.PREFER_CACHE) }
            page = p
            nav.pages.put(id, p)
            error = null
        } catch (e: Throwable) {
            if (e.isCancel) return@LaunchedEffect
            if (page == null) error = e.friendly() else app.say(e.friendly())
        }
    }
    val p = page
    when {
        p != null -> PageContent(id, p, header, barTitle(p))
        error != null -> Box(Modifier.fillMaxSize().sides().padding(bottom = LocalDock.current), contentAlignment = Alignment.Center) {
            TopBar(null, false)
            ErrorState(error!!) { error = null; attempt++ }
        }
        else -> Column(Modifier.sides().statusBarsPadding().padding(top = 56.dp)) {
            TopBar(null, false)
            if (id is PageId.Category || id is PageId.LibraryAlbums || id is PageId.LibraryPlaylists) GhostShelves() else GhostRows(modifier = Modifier.padding(top = 24.dp))
        }
    }
}

@Composable
private fun PageContent(id: PageId, p: Page, header: @Composable (Page, LazyListState) -> Unit, title: String) {
    val app = App.instance
    val list = rememberLazyListState()
    val tint = rememberTint(p.thumbnail, page = true)
    val pageTint = if (p.thumbnail != null && id !is PageId.Category) tint else LocalTint.current
    val far = with(LocalDensity.current) { 300.dp.roundToPx() }
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > far } }
    var menu by remember { mutableStateOf(false) }
    CompositionLocalProvider(LocalTint provides pageTint) {
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
                item(key = "header") { header(p, list) }
                val numbered = id is PageId.Album
                if (p.tracks.isNotEmpty()) {
                    if (id is PageId.Artist) item { ShelfHeading("Top songs", Modifier.padding(top = 12.dp, bottom = 6.dp)) }
                    itemsIndexed(p.tracks, key = { i, t -> "$i:${t.id}" }, contentType = { _, _ -> "track" }) { i, t ->
                        TrackRow(t, number = if (numbered) i + 1 else null, artwork = !numbered) { app.player.play(p.tracks, i) }
                    }
                    if (id !is PageId.Artist && id !is PageId.History) {
                        item {
                            val total = p.tracks.sumOf { (it.durationSecs ?: 0u).toLong() }
                            Text(
                                songs(p.tracks.size) + if (total > 0) "  ·  " + formatTime(total.toDouble()) else "",
                                style = sans(13, FontWeight.Normal, Ink3), modifier = Modifier.padding(INSET.dp),
                            )
                        }
                    }
                }
                if (p.tracks.isEmpty() && p.shelves.isEmpty()) {
                    item {
                        EmptyState(
                            if (id == PageId.History) "Nothing played yet" else "Nothing here yet",
                            if (id == PageId.History) "Songs you play here or on your Mac show up here." else "This page has no songs or albums.",
                        )
                    }
                }
                shelves(p, id)
            }
            val collection = p.tracks.isNotEmpty() && (id is PageId.Album || id is PageId.Playlist || id == PageId.LikedSongs)
            TopBar(title, scrolled) {
                if (collection) RoundButton(Icons.Rounded.MoreHoriz, "More") { menu = true }
            }
        }
        if (menu) {
            Sheet({ menu = false }) { hide ->
                SheetTitle(p.title)
                SheetRow(Icons.Rounded.SkipNext, "Play next") { app.player.playNext(p.tracks); hide() }
                SheetRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to queue") { app.player.addToQueue(p.tracks); hide() }
                SheetRow(Icons.Rounded.Add, "Save to your playlists") {
                    app.playlists.create(p.title, p.tracks)
                    app.say("Saved “${p.title}” to your playlists.")
                    hide()
                }
                DownloadRows(p.tracks, packOf(id, p.title, p.subtitle, p.thumbnail, p.tracks), hide)
                SheetRow(Icons.Rounded.Radio, "Start radio") { app.player.startRadio(p.tracks.first()); hide() }
            }
        }
    }
}

private fun LazyListScope.shelves(p: Page, id: PageId) {
    p.shelves.forEachIndexed { i, s ->
        if (s.items.isEmpty() || (id is PageId.Artist && s.style == ShelfStyle.LIST && i == 0 && p.tracks.isNotEmpty())) return@forEachIndexed
        val songs = s.items.mapNotNull { it.songOrNull }
        item(key = "shelf$i") {
            Box(Modifier.padding(top = 30.dp)) {
                if (songs.size == s.items.size && songs.size > 4) SongColumns(s.title, songs) else Carousel(s)
            }
        }
    }
}

/** Hands the page's title and button to the shell, which draws them on glass over the page. */
@Composable
fun TopBar(title: String?, shown: Boolean, trailing: @Composable () -> Unit = {}) {
    val nav = LocalNav.current
    val id = LocalEntry.current
    val button by rememberUpdatedState(trailing)
    SideEffect {
        val was = nav.bars[id]
        if (was == null || was.title != title || was.shown != shown) nav.bars[id] = Bar(title, shown) { button() }
    }
}

/** Play and Shuffle, half the width each, and the download button for what can be downloaded whole. Radio lives under More. */
@Composable
fun PlayRow(tracks: List<Track>, pack: Pack? = null) {
    val player = App.instance.player
    Row(Modifier.widthIn(max = 420.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PrimaryPill("Play", Modifier.weight(1f), Icons.Rounded.PlayArrow, ink = true) { player.play(tracks) }
        GhostPill("Shuffle", Modifier.weight(1f), Icons.Rounded.Shuffle) { player.shufflePlay(tracks) }
        if (pack != null) DownloadButton(tracks, pack)
    }
}

/** Albums and playlists: the cover on its own light, the title, and Play, Shuffle, Radio. */
@Composable
fun CollectionHeader(p: Page, list: LazyListState) {
    // Read while drawing: scrolling must not recompose the header.
    val offset = { if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else 1000f }
    val low = short
    val side = if (low) (LocalWindow.current.height * 0.46f).coerceIn(130.dp, 200.dp) else (LocalWindow.current.width * 0.62f).coerceIn(160.dp, 280.dp)
    Box(Modifier.toEdges()) {
        CoverWash(p.thumbnail, Modifier.fillMaxWidth().height(side + if (low) 130.dp else 250.dp))
        val cover: @Composable () -> Unit = {
            Artwork(
                p.thumbnail, side, 14.dp,
                modifier = Modifier
                    .graphicsLayer {
                        val k = (offset() / 900f).coerceIn(0f, 1f)
                        scaleX = 1f - k * 0.25f; scaleY = 1f - k * 0.25f; alpha = 1f - k
                        translationY = offset() * 0.35f
                    }
                    .shadow(24.dp, RoundedCornerShape(corner(14.dp))),
            )
        }
        CoverHeader(low, cover) { align ->
            Text(p.title, style = display(if (p.title.length > 30) 19 else 22), maxLines = if (low) 2 else 3, overflow = TextOverflow.Ellipsis, textAlign = align)
            if (p.subtitle.isNotEmpty()) Text(p.subtitle, style = sans(15, FontWeight.Normal, Ink2).copy(lineBreak = LineBreak.Heading), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = align)
            p.description?.takeIf { it.isNotBlank() }?.let {
                var open by remember { mutableStateOf(false) }
                Text(
                    it, style = sans(13, FontWeight.Normal, Ink3), maxLines = if (open) 40 else if (low) 1 else 2, overflow = TextOverflow.Ellipsis, textAlign = align,
                    modifier = Modifier.clickable(onClickLabel = if (open) "Show less" else "Show more") { open = !open },
                )
            }
            if (p.offline) Text("Offline. This is your saved copy.", style = sans(13, FontWeight.Medium, Warn))
            Spacer(Modifier.height(8.dp))
            if (p.tracks.isNotEmpty()) PlayRow(p.tracks, remember(p) { packOf(p.id, p.title, p.subtitle, p.thumbnail, p.tracks) })
            if (!low) Spacer(Modifier.height(10.dp))
        }
    }
}

/** The top of an album or playlist: the cover over its words, or beside them when the screen is [low]. */
@Composable
fun CoverHeader(low: Boolean, cover: @Composable () -> Unit, words: @Composable ColumnScope.(TextAlign) -> Unit) {
    if (low) {
        Row(
            Modifier.sides().fillMaxWidth().statusBarsPadding().padding(top = 58.dp, start = INSET.dp, end = INSET.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            cover()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) { words(TextAlign.Start) }
        }
    } else {
        Column(Modifier.sides().fillMaxWidth().statusBarsPadding().padding(top = 62.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            cover()
            Spacer(Modifier.height(20.dp))
            Column(Modifier.fillMaxWidth().padding(horizontal = INSET.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) { words(TextAlign.Center) }
        }
    }
}

/** Artists: the photo edge to edge, sliding slower than the page, with the name across it. */
@Composable
fun ArtistHeader(p: Page, list: LazyListState) {
    val offset = { if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else 1200f }
    val ground = Room
    Box(Modifier.toEdges().fillMaxWidth().height(if (short) LocalWindow.current.height * 0.66f else (LocalWindow.current.height * 0.48f).coerceIn(300.dp, 440.dp))) {
        AsyncImage(
            model = sized(p.thumbnail, 1000), contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                translationY = offset() * 0.5f
                val k = 1f + offset() / 4000f
                scaleX = k; scaleY = k
            },
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to ground.copy(alpha = 0.3f), 0.3f to Color.Transparent, 0.68f to ground.copy(alpha = 0.72f), 1f to ground),
            ),
        )
        Column(Modifier.align(Alignment.BottomStart).sides().padding(INSET.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(p.title, style = display(if (p.title.length > 14) 27 else 34), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (p.subtitle.isNotEmpty()) Text(p.subtitle, style = sans(14, FontWeight.Medium, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.tracks.isNotEmpty()) PlayRow(p.tracks)
        }
    }
}

/** Moods and genres: the tile's color washed down from the top, the name big. */
@Composable
fun CategoryHeader(title: String, color: Color?) {
    val c = color ?: LocalTint.current.accent
    Box(Modifier.toEdges().fillMaxWidth().background(Brush.verticalGradient(listOf(c.copy(alpha = 0.34f), Color.Transparent)))) {
        Box(Modifier.sides()) { TitleHeader(title) }
    }
}

@Composable
fun TitleHeader(title: String, detail: String? = null) {
    Column(Modifier.statusBarsPadding().padding(top = if (short) 58.dp else 68.dp, start = INSET.dp, end = INSET.dp, bottom = if (short) 6.dp else 12.dp)) {
        Text(title, style = display(31))
        if (!detail.isNullOrEmpty()) Text(detail, style = sans(14, FontWeight.Normal, Ink2), modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun DetailScreen(id: PageId) {
    val nav = LocalNav.current
    when (id) {
        is PageId.Artist -> PageScreen(id, { p, l -> ArtistHeader(p, l) })
        is PageId.Album, is PageId.Playlist, PageId.LikedSongs -> PageScreen(id, { p, l -> CollectionHeader(p, l) })
        is PageId.Category -> PageScreen(id, { p, _ -> CategoryHeader(p.title.ifEmpty { id.title }, nav.moodColors[id.params]) }, { it.title.ifEmpty { id.title } })
        PageId.History -> PageScreen(id, { p, _ ->
            Column(Modifier.padding(bottom = 8.dp)) {
                TitleHeader("Recently played")
                if (p.tracks.isNotEmpty()) Box(Modifier.padding(horizontal = INSET.dp)) { PlayRow(p.tracks) }
            }
        }, { "Recently played" })
        PageId.LibraryPlaylists -> PageScreen(id, { _, _ -> TitleHeader("Playlists") }, { "Playlists" })
        PageId.LibraryAlbums -> PageScreen(id, { _, _ -> TitleHeader("Albums") }, { "Albums" })
        else -> PageScreen(id, { p, _ -> TitleHeader(p.title) })
    }
}
