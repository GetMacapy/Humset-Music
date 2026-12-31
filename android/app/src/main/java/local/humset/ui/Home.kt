package local.humset.ui

import local.humset.SignInActivity
import local.humset.Pack
import local.humset.LocalPlaylist
import local.humset.LOCAL_PACK
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Download
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.humset.App
import local.humset.Status
import local.humset.artistLine
import local.humset.formatTime
import local.humset.friendly
import local.humset.isCancel
import uniffi.humset_core.CachePolicy
import uniffi.humset_core.Item
import uniffi.humset_core.MoodGroup
import uniffi.humset_core.PageId
import uniffi.humset_core.ShelfStyle
import uniffi.humset_core.Track

/** A tab's big title, with Settings always in the same corner. */
@Composable
fun TabHeader(title: String, actions: @Composable () -> Unit = {}) {
    val nav = LocalNav.current
    Row(
        Modifier.statusBarsPadding().padding(start = INSET.dp, end = INSET.dp, top = if (short) 8.dp else 18.dp, bottom = if (short) 2.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = display(if (short) 26 else 31), modifier = Modifier.weight(1f).semantics { heading() })
        actions()
        RoundButton(Icons.Outlined.Settings, "Settings", 40.dp) { nav.openSettings() }
    }
}

/** Tapping the tab you're already on scrolls its list to the top. */
@Composable
fun ScrollToTop(list: LazyListState) {
    val nav = LocalNav.current
    val seen = remember { nav.toTop }
    LaunchedEffect(nav.toTop) { if (nav.toTop != seen) list.animateScrollToItem(0) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val prefs = LocalPrefs.current
    var page by remember { mutableStateOf(nav.pages[PageId.Home]) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var pulling by remember { mutableStateOf(false) }
    var moods by remember { mutableStateOf<List<MoodGroup>>(emptyList()) }
    var recent by remember { mutableStateOf<List<Track>>(emptyList()) }
    val gen by app.sync.generation.collectAsState()
    val ps = LocalPlayer.current
    val currentUid by remember(ps) { derivedStateOf { ps.value.current?.uid } }
    val list = rememberLazyListState()
    ScrollToTop(list)

    // Signing in or out changes what Home shows.
    val who by app.account.who.collectAsState()
    LaunchedEffect(attempt, who?.own) {
        val core = app.client.core
        if (page == null) page = runCatching { app.client.call { core.page(it, PageId.Home, CachePolicy.CACHE_ONLY) } }.getOrNull()
        try {
            // A fresh saved copy is enough; only a pull or a stale copy goes to the network.
            page = app.client.call { core.page(it, PageId.Home, if (attempt > 0) CachePolicy.NETWORK else CachePolicy.PREFER_CACHE) }
            page?.let { nav.pages.put(PageId.Home, it) }
            error = null
        } catch (e: Throwable) {
            if (!e.isCancel) { if (page == null) error = e.friendly() else if (attempt > 0) app.say(e.friendly()) }
        }
        pulling = false
    }
    LaunchedEffect(prefs.showMoods) {
        if (prefs.showMoods && moods.isEmpty()) moods = runCatching { app.client.call { app.client.core.moods(it) } }.getOrDefault(emptyList())
    }
    LaunchedEffect(prefs.showRecent, gen, currentUid) {
        if (prefs.showRecent) {
            recent = runCatching { app.client.call { app.client.core.page(it, PageId.History, CachePolicy.NETWORK) } }.getOrNull()
                ?.tracks.orEmpty().distinctBy { it.id }.take(12)
        }
    }

    PullToRefreshBox(pulling, onRefresh = { pulling = true; attempt++ }, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
            item(key = "top") { TabHeader("Home") }
            if (prefs.showMoods) {
                moods.firstOrNull()?.let { g ->
                    item(key = "moods") {
                        LazyRow(Modifier.toEdges(), contentPadding = shelfSpace(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(g.moods, key = { it.params }) { m ->
                                Chip(m.title, false) {
                                    nav.moodColors[m.params] = Color(m.color.toInt()).copy(alpha = 1f)
                                    nav.open(PageId.Category(m.params, m.title))
                                }
                            }
                        }
                    }
                }
            }
            if (prefs.showRecent && recent.size >= 2) item(key = "recent") { JumpBackIn(recent) }
            val p = page
            when {
                p != null -> p.shelves.forEachIndexed { i, s ->
                    if (s.items.isEmpty()) return@forEachIndexed
                    val songs = s.items.mapNotNull { it.songOrNull }
                    val asRows = songs.size == s.items.size && songs.size >= 4 && (s.style == ShelfStyle.LIST || songs.size > 6)
                    item(key = "shelf$i", contentType = if (asRows) "songs" else "cards") {
                        Box(Modifier.padding(top = 30.dp)) {
                            if (asRows) SongColumns(s.title.ifEmpty { "Quick picks" }, songs) else Carousel(s)
                        }
                    }
                }
                error != null -> item { ErrorState(error!!) { error = null; attempt++ } }
                else -> item { GhostShelves() }
            }
        }
    }
}

/** The last songs you played, newest first. The heading opens the whole list. */
@Composable
private fun JumpBackIn(recent: List<Track>) {
    val nav = LocalNav.current
    Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ShelfHeading("Recently played", open = { nav.open(PageId.History) })
        LazyRow(Modifier.toEdges(), contentPadding = shelfSpace(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(recent, key = { it.id }) { ItemCard(Item.Song(it), 128.dp) }
        }
    }
}

// ----- library -----

@Composable
fun LibraryScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val status by app.sync.status.collectAsState()
    val gen by app.sync.generation.collectAsState()
    val signedIn = remember(gen, status) { app.client.core.signedIn() }
    val playlists by app.playlists.all.collectAsState()
    var naming by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    ScrollToTop(list)
    val (cell, columns) = gridCells()
    val context = LocalContext.current
    val who by app.account.who.collectAsState()
    val saved by app.downloads.saved.collectAsState()
    val queue by app.downloads.queue.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
        item {
            TabHeader("Library") { RoundButton(Icons.Rounded.Add, "Add a playlist", 40.dp) { naming = true } }
        }
        item {
            val waiting by app.likes.unsent.collectAsState()
            Column(Modifier.padding(top = 4.dp)) {
                LibraryRow("Liked songs", if (!signedIn && waiting.isNotEmpty()) "${waiting.size}" else null, Icons.Outlined.FavoriteBorder) {
                    if (signedIn) nav.open(PageId.LikedSongs) else nav.push(Screen.Liked)
                }
                LibraryRow("Downloads", if (queue.isNotEmpty()) "${queue.size} to go" else if (saved.isEmpty()) null else "${saved.size}", Icons.Rounded.Download) { nav.push(Screen.Downloads) }
                LibraryRow("Recently played", null, Icons.Rounded.History, line = signedIn) { nav.open(PageId.History) }
                if (signedIn) {
                    LibraryRow("Playlists on YouTube", null, Icons.AutoMirrored.Rounded.QueueMusic) { nav.open(PageId.LibraryPlaylists) }
                    LibraryRow("Albums on YouTube", null, Icons.Outlined.Album, line = false) { nav.open(PageId.LibraryAlbums) }
                }
            }
        }
        if (who?.expired == true) {
            item {
                Row(
                    Modifier.padding(horizontal = INSET.dp).padding(top = 18.dp).fillMaxWidth().pressable(RoundedCornerShape(corner(18.dp))) { nav.openSettings(SettingsPage.ACCOUNT) }
                        .background(veil(0.085f)).padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Your YouTube sign-in has run out.", style = sans(15, FontWeight.Medium), modifier = Modifier.weight(1f))
                    Text("Fix", style = sans(15, FontWeight.SemiBold, LocalTint.current.accent))
                }
            }
        }
        item { ShelfHeading("Your playlists", Modifier.padding(top = 28.dp, bottom = 12.dp)) }
        val own = playlists
        if (own.isEmpty()) {
            item {
                Column(Modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Make one here, bring one in from a YouTube link, or save any album or playlist by holding its cover.", style = sans(15, FontWeight.Normal, Ink2))
                    GhostPill("Add a playlist", icon = Icons.Rounded.Add) { naming = true }
                }
            }
        }
        items(own.chunked(columns), key = { it.first().id }) { row ->
            Row(Modifier.animateItem().padding(horizontal = INSET.dp).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                row.forEach { PlaylistCard(it, cell) }
            }
        }
        if (!signedIn) {
            item { ShelfHeading("From YouTube Music", Modifier.padding(top = 28.dp, bottom = 10.dp)) }
            item {
                Column(Modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Sign in to bring your liked songs, playlists and albums here.", style = sans(15, FontWeight.Normal, Ink2))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryPill("Sign in") { context.startActivity(Intent(context, SignInActivity::class.java)) }
                        GhostPill("Use my Mac's", icon = Icons.Rounded.Laptop) { nav.openSettings(SettingsPage.ACCOUNT) }
                    }
                }
            }
        }
    }
    if (naming) AddPlaylistSheet { naming = false }
}

/** A playlist in the grid: tap to open, hold for the rest. */
@Composable
private fun PlaylistCard(p: LocalPlaylist, cell: Dp) {
    val nav = LocalNav.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.width(cell).pressable(scaleTo = 0.97f, label = "Open", onLongClick = { menu = true }) { nav.push(Screen.Local(p.id)) }) {
        Mosaic(p.covers, cell, 12.dp)
        Text(p.name, style = sans(15, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(songs(p.tracks.size), style = sans(13, FontWeight.Normal, Ink2))
    }
    if (menu) PlaylistSheet(p) { menu = false }
}

private enum class Ask { MENU, NAME, SONGS }

/** Everything you can do with a playlist of your own, from its page or its cover. */
@Composable
private fun PlaylistSheet(p: LocalPlaylist, gone: () -> Unit = {}, close: () -> Unit) {
    val app = App.instance
    var ask by remember { mutableStateOf(Ask.MENU) }
    when (ask) {
        Ask.NAME -> NameSheet("Rename playlist", p.name, "Save", close) { app.playlists.rename(p.id, it) }
        Ask.SONGS -> AddSongsSheet(p.id, close)
        Ask.MENU -> Sheet(close) { hide ->
            SheetTitle(p.name, songs(p.tracks.size))
            if (p.tracks.isNotEmpty()) {
                SheetRow(Icons.Rounded.PlayArrow, "Play") { app.player.play(p.tracks); hide() }
                SheetRow(Icons.Rounded.Shuffle, "Shuffle") { app.player.shufflePlay(p.tracks); hide() }
                SheetRow(Icons.Rounded.SkipNext, "Play next") { app.player.playNext(p.tracks); hide() }
            }
            SheetRow(Icons.Rounded.Add, "Add songs") { ask = Ask.SONGS }
            DownloadRows(p.tracks, packOf(p), hide)
            run {
                SheetRow(Icons.Rounded.Edit, "Rename") { ask = Ask.NAME }
                SheetRow(Icons.Rounded.Delete, "Delete playlist", tint = Warn) {
                    val at = app.playlists.all.value.indexOfFirst { it.id == p.id }
                    hide()
                    gone()
                    app.playlists.delete(p.id)
                    app.say("Deleted “${p.name}”.", "Undo") { app.playlists.restore(p, at) }
                }
            }
        }
    }
}

private fun packOf(p: LocalPlaylist) = Pack(LOCAL_PACK + p.id, p.name, "Playlist", p.covers.firstOrNull(), p.tracks.map { it.id })

@Composable
private fun LibraryRow(label: String, detail: String?, icon: ImageVector, line: Boolean = true, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)) {
        Row(Modifier.heightIn(min = 54.dp).padding(start = INSET.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = LocalTint.current.accent, modifier = Modifier.size(25.dp))
            Spacer(Modifier.width(16.dp))
            Text(label, style = sans(18), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = sans(16, color = Ink3), maxLines = 1)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Ink3, modifier = Modifier.size(22.dp))
        }
        if (line) Hair(INSET + 41)
    }
}

/** A playlist kept on this phone. */
@Composable
fun LocalPlaylistScreen(id: String) {
    val app = App.instance
    val nav = LocalNav.current
    val all by app.playlists.all.collectAsState()
    val p = all.firstOrNull { it.id == id }
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    var menu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    if (p == null) {
        Column(Modifier.sides()) { Spacer(Modifier.statusBarsPadding().height(56.dp)); EmptyState("This playlist is gone", "It was deleted from your library.") }
        TopBar(null, false)
        return
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
            item(key = "top") {
                ListHeader(p.covers, p.name, "", p.tracks, packOf(p), Icons.AutoMirrored.Rounded.QueueMusic)
            }
            if (p.tracks.isNotEmpty()) item(key = "add") { AddSongsRow { adding = true } }
            if (p.tracks.isEmpty()) {
                item {
                    EmptyState(
                        "Nothing in here yet",
                        "Search for songs and add them with a tap.",
                    ) { GhostPill("Add songs", icon = Icons.Rounded.Add) { adding = true } }
                }
            }
            items(p.tracks, key = { it.id }) { t ->
                Box(Modifier.animateItem()) {
                    TrackRow(t, extra = { hide ->
                        SheetRow(Icons.Rounded.RemoveCircleOutline, "Remove from ${p.name}") { app.playlists.remove(id, t.id); hide() }
                    }) { app.player.play(p.tracks, p.tracks.indexOfFirst { it.id == t.id }.coerceAtLeast(0)) }
                }
            }
        }
        TopBar(p.name, scrolled) {
            RoundButton(Icons.Rounded.MoreHoriz, "Playlist options") { menu = true }
        }
    }
    if (menu) PlaylistSheet(p, gone = nav::back) { menu = false }
    if (adding) AddSongsSheet(id) { adding = false }
}

/** The first row of a playlist: more songs, one tap away. */
@Composable
private fun AddSongsRow(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = INSET.dp).heightIn(min = 62.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(veil(0.1f), RoundedCornerShape(corner(6.dp))), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = LocalTint.current.accent, modifier = Modifier.size(24.dp)) }
        Spacer(Modifier.width(14.dp))
        Text("Add songs", style = sans(16, FontWeight.Medium, LocalTint.current.accent))
    }
}

/** Songs liked on this phone that wait for a sign-in to reach YouTube. */
@Composable
fun LikedHereScreen() {
    val app = App.instance
    val context = LocalContext.current
    val tracks by app.likes.unsent.collectAsState()
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
            item(key = "top") {
                ListHeader(
                    tracks.mapNotNull { it.thumbnail }.distinct().take(4), "Liked songs",
                    "Sign in and these are liked on YouTube too.", tracks,
                    Pack("liked", "Liked songs", "Playlist", tracks.firstNotNullOfOrNull { it.thumbnail }, tracks.map { it.id }), Icons.Rounded.Favorite,
                )
            }
            item(key = "sign") {
                Row(Modifier.padding(horizontal = INSET.dp, vertical = 8.dp)) {
                    PrimaryPill("Sign in") { context.startActivity(Intent(context, SignInActivity::class.java)) }
                }
            }
            if (tracks.isEmpty()) item { EmptyState("No liked songs yet", "Tap the heart on any song.") }
            items(tracks, key = { it.id }) { t ->
                Box(Modifier.animateItem()) { TrackRow(t) { app.player.play(tracks, tracks.indexOfFirst { it.id == t.id }.coerceAtLeast(0)) } }
            }
        }
        TopBar("Liked songs", scrolled)
    }
}
