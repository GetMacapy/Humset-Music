package local.humset.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Link as LinkIcon
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import local.humset.App
import local.humset.Link
import local.humset.artistLine
import local.humset.friendly
import local.humset.isCancel
import uniffi.humset_core.CachePolicy
import uniffi.humset_core.PageId
import uniffi.humset_core.SearchFilter
import uniffi.humset_core.Track

private enum class Step { CHOOSE, NAME, LINK }

/** The + in Library: start a playlist of your own, or bring one in from a link. */
@Composable
fun AddPlaylistSheet(close: () -> Unit) {
    val app = App.instance
    val nav = LocalNav.current
    var step by remember { mutableStateOf(Step.CHOOSE) }
    when (step) {
        Step.CHOOSE -> Sheet(close) { hide ->
            SheetTitle("Add a playlist")
            SheetRow(Icons.Rounded.Add, "New playlist") { step = Step.NAME }
            SheetRow(Icons.Rounded.LinkIcon, "From a YouTube link") { step = Step.LINK }
            if (app.client.core.signedIn()) SheetRow(Icons.AutoMirrored.Rounded.QueueMusic, "From your YouTube library") { nav.open(PageId.LibraryPlaylists); hide() }
        }
        Step.NAME -> NameSheet("New playlist", "", "Create", close) { nav.push(Screen.Local(app.playlists.create(it))) }
        Step.LINK -> LinkSheet(close)
    }
}

/** Paste a playlist's or album's link, and its songs become a playlist here. */
@Composable
private fun LinkSheet(close: () -> Unit) {
    val app = App.instance
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(250); runCatching { focus.requestFocus() } }
    Sheet(close) { hide ->
        fun go() {
            val page = (Link.read(text) as? Link.To)?.page
            if (page !is PageId.Playlist && page !is PageId.Album && page != PageId.LikedSongs) { error = "That isn't a link to a YouTube playlist or album."; return }
            busy = true
            error = null
            scope.launch {
                try {
                    val p = app.client.call { app.client.core.page(it, page, CachePolicy.PREFER_CACHE) }
                    if (p.tracks.isEmpty()) error = "There are no songs in it, or it's private."
                    else {
                        val id = app.playlists.create(p.title, p.tracks)
                        hide()
                        nav.push(Screen.Local(id))
                        app.say("Added “${p.title}” with ${songs(p.tracks.size)}.")
                    }
                } catch (e: Throwable) {
                    if (!e.isCancel) error = e.friendly()
                }
                busy = false
            }
        }
        SheetTitle("Add from a link", "In YouTube or YouTube Music, share a playlist or album and copy its link.")
        Column(Modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(corner(14.dp))).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(vertical = 16.dp)) {
                    if (text.isEmpty()) Text("music.youtube.com/playlist…", style = sans(16, FontWeight.Normal, Ink3), maxLines = 1)
                    BasicTextField(
                        text, { text = it.take(400); error = null }, singleLine = true, textStyle = sans(16, FontWeight.Medium), cursorBrush = SolidColor(Ink1),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { go() }), modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                Box(
                    Modifier.size(48.dp).pressable(CircleShape, haptic = true) {
                        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                        clip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { text = it.trim().take(400); error = null }
                    },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.ContentPaste, "Paste", tint = Ink2, modifier = Modifier.size(21.dp)) }
            }
            error?.let { Text(it, style = sans(14, FontWeight.Medium, Warn)) }
            PrimaryPill(if (busy) "Getting the songs…" else "Add", Modifier.align(Alignment.End), enabled = text.isNotBlank() && !busy) { go() }
        }
    }
}

/** Find songs and put them in a playlist one tap each, without leaving it. */
@Composable
fun AddSongsSheet(id: String, close: () -> Unit) {
    val app = App.instance
    val all by app.playlists.all.collectAsState()
    val list = all.firstOrNull { it.id == id } ?: return
    val have = remember(list) { list.tracks.mapTo(HashSet()) { it.id } }
    val keys = LocalFocusManager.current
    val feel = rememberFeel()
    var text by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Track>?>(null) }
    var recent by remember { mutableStateOf<List<Track>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        recent = runCatching { app.client.call { app.client.core.page(it, PageId.History, CachePolicy.CACHE_ONLY) } }.getOrNull()?.tracks.orEmpty()
    }
    LaunchedEffect(text) {
        error = null
        val q = text.trim()
        if (q.isEmpty()) { found = null; return@LaunchedEffect }
        delay(320)
        try {
            found = app.client.call { app.client.core.search(it, q, SearchFilter.SONGS) }.shelves.flatMap { s -> s.items.mapNotNull { it.songOrNull } }.distinctBy { it.id }
        } catch (e: Throwable) {
            if (!e.isCancel) error = e.friendly()
        }
    }
    val ideas = remember(recent, all) {
        (recent + App.instance.likes.unsent.value + all.flatMap { it.tracks }).distinctBy { it.id }.take(60)
    }
    Sheet(close, scroll = false) { hide ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f)) {
            Row(Modifier.padding(start = INSET.dp, end = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Add songs", style = display(21))
                    Text("to ${list.name}  ·  ${songs(list.tracks.size)}", style = sans(14, color = Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                PrimaryPill("Done") { hide() }
            }
            Row(
                Modifier.padding(horizontal = INSET.dp).fillMaxWidth().height(46.dp).glass(CircleShape, alpha = 0.1f).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = Ink2, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) Text("Search songs", style = sans(16, color = Ink3), maxLines = 1)
                    BasicTextField(
                        text, { text = it.take(120) }, singleLine = true, textStyle = sans(16, FontWeight.Medium), cursorBrush = SolidColor(Ink1),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keys.clearFocus() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (text.isNotEmpty()) Box(Modifier.size(40.dp).pressable(CircleShape) { text = "" }, contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Close, "Clear", tint = Ink2, modifier = Modifier.size(20.dp)) }
            }
            val rows = if (text.isBlank()) ideas else found
            when {
                error != null -> ErrorState(error!!)
                rows == null -> GhostRows(7, Modifier.padding(top = 20.dp))
                rows.isEmpty() -> EmptyState(if (text.isBlank()) "Search for a song" else "No songs found", if (text.isBlank()) "Songs you've played lately will show up here too." else "Try another spelling, or the artist's name.")
                else -> LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                ) {
                    if (text.isBlank()) item { Text("Played lately", style = sans(14, FontWeight.SemiBold, Ink2), modifier = Modifier.padding(start = INSET.dp, top = 18.dp, bottom = 4.dp)) }
                    items(rows, key = { it.id }) { t ->
                        PickRow(t, t.id in have) {
                            feel.tick()
                            if (t.id in have) app.playlists.remove(id, t.id) else app.playlists.add(id, listOf(t))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickRow(t: Track, on: Boolean, toggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Checkbox, onClickLabel = if (on) "Remove" else "Add", onClick = toggle).padding(start = INSET.dp, end = 16.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(t.thumbnail, 46.dp, 6.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = sans(15, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artistLine, style = sans(13, color = Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        AnimatedContent(on, transitionSpec = { (fadeIn(tween(120)) + scaleIn(spring(0.45f, 600f), 0.5f)) togetherWith fadeOut(tween(80)) }, label = "pick") { yes ->
            Box(Modifier.size(30.dp).background(if (yes) LocalTint.current.accent else veil(0.12f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(if (yes) Icons.Rounded.Check else Icons.Rounded.Add, if (yes) "Added" else "Add", tint = if (yes) LocalTint.current.onAccent else Ink1, modifier = Modifier.size(19.dp))
            }
        }
    }
}
