package local.humset.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import local.humset.App
import local.humset.Hold
import local.humset.LOCAL_PACK
import local.humset.Mark
import local.humset.Pack
import local.humset.formatTime
import uniffi.humset_core.Track

fun size(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
    else -> "${bytes / 1000} KB"
}

/** Download songs, and say what will happen: right away, or once there is Wi-Fi. */
fun download(tracks: List<Track>, pack: Pack? = null, share: String? = null) {
    val app = App.instance
    if (tracks.isEmpty()) return
    app.downloads.add(tracks, pack, share)
    val what = pack?.title ?: tracks.singleOrNull()?.title ?: songs(tracks.size)
    val local = tracks.all { app.downloads.marks[it.id] == Mark.DONE }
    when {
        local -> if (share != null) app.say("Copying “$what” to this phone's music.")
        app.offline.value -> app.say("“$what” will download when you're back online.")
        app.settings.now.downloadOnWifi && app.metered -> app.say("“$what” will download on Wi-Fi.", "Use mobile data") { app.downloads.useAnyNetwork() }
        else -> app.say(if (share != null) "Saving “$what” to this phone's music." else "Downloading “$what”.", "View") { app.nav.push(Screen.Downloads) }
    }
}

// ----- marks -----

/** A ring that fills as a song arrives. */
@Composable
private fun Ring(size: Dp, stroke: Dp, color: Color, track: Color, value: () -> Float) {
    val v = animateFloatAsState(value(), spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow), label = "ring")
    Canvas(Modifier.size(size)) {
        val w = stroke.toPx()
        val box = Size(this.size.width - w, this.size.height - w)
        drawCircle(track, box.width / 2, style = Stroke(w))
        drawArc(color, -90f, 360f * v.value.coerceIn(0.02f, 1f), false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** Beside a song: nothing, a ring while it's on its way, a small arrow once it's here. */
@Composable
fun DownloadMark(id: String) {
    val d = App.instance.downloads
    val mark by remember(id) { derivedStateOf { d.marks[id] } }
    val now = mark ?: return
    val accent = LocalTint.current.accent
    AnimatedContent(
        now, transitionSpec = { (fadeIn(tween(140)) + scaleIn(spring(0.5f, 500f), 0.4f)) togetherWith (fadeOut(tween(90)) + scaleOut(tween(90), 0.6f)) },
        contentAlignment = Alignment.Center, label = "mark",
    ) { m ->
        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
            when (m) {
                Mark.DONE -> Box(Modifier.size(15.dp).background(Ink3, CircleShape).semantics { contentDescription = "Downloaded" }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.ArrowDownward, null, tint = LocalPalette.current.ground, modifier = Modifier.size(11.dp))
                }
                Mark.LOADING -> Ring(15.dp, 2.dp, accent, veil(0.16f)) { d.progress }
                Mark.WAITING -> Ring(15.dp, 1.5.dp, Color.Transparent, veil(0.3f)) { 0f }
                Mark.FAILED -> Icon(Icons.Rounded.ErrorOutline, "Couldn't download", tint = Warn, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** How far a whole list has come. */
private class Progress(val done: Int, val going: Int, val failed: Int, val all: Int) {
    val complete get() = all > 0 && done == all
}

@Composable
private fun rememberProgress(tracks: List<Track>): androidx.compose.runtime.State<Progress> {
    val d = App.instance.downloads
    return remember(tracks) {
        derivedStateOf {
            var done = 0; var going = 0; var failed = 0
            val ids = tracks.filterNot { it.unavailable }.mapTo(HashSet()) { it.id }
            ids.forEach { when (d.marks[it]) { Mark.DONE -> done++; Mark.WAITING, Mark.LOADING -> going++; Mark.FAILED -> failed++; null -> {} } }
            Progress(done, going, failed, ids.size)
        }
    }
}

/** The round button beside Play and Shuffle: downloads the list, shows how far it is, then manages it. */
@Composable
fun DownloadButton(tracks: List<Track>, pack: Pack) {
    val d = App.instance.downloads
    val p by rememberProgress(tracks)
    var menu by remember { mutableStateOf(false) }
    val accent = LocalTint.current.accent
    val label = when { p.complete -> "Downloaded"; p.going > 0 -> "Downloading, ${p.done} of ${p.all}"; else -> "Download" }
    Box(
        Modifier.size(48.dp).pressable(CircleShape, 0.88f, haptic = true) { if (p.going > 0 || p.complete) menu = true else download(tracks, pack) }
            .glass(CircleShape, alpha = 0.11f).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            if (p.complete) 2 else if (p.going > 0) 1 else 0,
            transitionSpec = { (fadeIn(tween(160)) + scaleIn(spring(0.5f, 420f), 0.4f)) togetherWith (fadeOut(tween(100)) + scaleOut(tween(100), 0.5f)) },
            contentAlignment = Alignment.Center, label = "download",
        ) { s ->
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                when (s) {
                    2 -> Icon(Icons.Rounded.DownloadDone, null, tint = accent, modifier = Modifier.size(24.dp))
                    1 -> {
                        val mine = d.current?.id?.let { c -> tracks.any { it.id == c } } == true
                        Ring(30.dp, 3.dp, accent, veil(0.16f)) { (p.done + if (mine) d.progress else 0f) / p.all.coerceAtLeast(1) }
                        Box(Modifier.size(9.dp).background(Ink1, RoundedCornerShape(2.5.dp)))
                    }
                    else -> Icon(Icons.Rounded.ArrowDownward, null, tint = Ink1, modifier = Modifier.size(23.dp))
                }
            }
        }
    }
    if (menu) {
        Sheet({ menu = false }) { hide ->
            SheetTitle(pack.title, if (p.complete) "All ${songs(p.all)} are on this phone." else "${p.done} of ${songs(p.all)} downloaded.")
            DownloadRows(tracks, pack, hide)
        }
    }
}

/** What can be done about downloading these songs, as rows of a sheet. */
@Composable
fun ColumnScope.DownloadRows(tracks: List<Track>, pack: Pack? = null, hide: () -> Unit) {
    val d = App.instance.downloads
    val p by rememberProgress(tracks)
    if (p.all == 0) return
    val ids = tracks.map { it.id }
    when {
        p.going > 0 -> SheetRow(Icons.Rounded.Close, if (p.all == 1) "Stop downloading" else "Stop downloading the rest") { d.cancel(ids.filter { d.marks[it] != Mark.DONE }); hide() }
        !p.complete -> SheetRow(Icons.Rounded.Download, if (p.failed > 0) "Try the download again" else "Download", if (p.done > 0) "${p.all - p.done} left" else "Plays offline") { download(tracks, pack); hide() }
    }
    if (p.done > 0) {
        SheetRow(Icons.Rounded.Delete, if (p.all == 1) "Remove download" else "Remove downloads") {
            if (pack != null && d.packs.value.any { it.key == pack.key }) d.removePack(pack.key) else d.remove(ids)
            hide()
        }
    }
    SheetRow(Icons.Rounded.FolderOpen, "Save to phone's music", "For other apps") {
        download(tracks, pack, if (pack != null) pack.title else "")
        hide()
    }
}

// ----- the Downloads page -----

/** What's on its way, then everything that is here. */
@Composable
fun DownloadsScreen() {
    val app = App.instance
    val d = app.downloads
    val nav = LocalNav.current
    val saved by d.saved.collectAsState()
    val packs by d.packs.collectAsState()
    val queue by d.queue.collectAsState()
    val failed by d.failed.collectAsState()
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 160 } }
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val tracks = remember(saved) { saved.values.map { it.track }.reversed() }
    val (cell, columns) = gridCells()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
            item(key = "title") {
                TitleHeader("Downloads", if (saved.isEmpty()) null else "${songs(saved.size)}  ·  ${size(saved.values.sumOf { it.bytes })}")
            }
            if (tracks.isNotEmpty()) item(key = "play") { Box(Modifier.animateItem().padding(horizontal = INSET.dp).padding(top = 2.dp, bottom = 8.dp)) { PlayRow(tracks) } }
            if (queue.isNotEmpty()) item(key = "now") { Box(Modifier.animateItem()) { NowDownloading() } }
            if (failed.isNotEmpty()) {
                item(key = "failed") {
                    ShelfHeading("Couldn't download", Modifier.animateItem().padding(top = 22.dp, bottom = 4.dp)) {
                        GhostPill("Try again", icon = Icons.Rounded.Refresh) { d.retry() }
                    }
                }
                items(failed.values.toList(), key = { "f:" + it.first.track.id }) { (w, why) ->
                    Row(Modifier.animateItem().fillMaxWidth().padding(start = INSET.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(w.track.thumbnail, 46.dp, 6.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(w.track.title, style = sans(15, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(why, style = sans(13, color = Warn), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.size(44.dp).pressable(CircleShape) { d.cancel(listOf(w.track.id)) }, contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Close, "Dismiss", tint = Ink3, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
            if (packs.isNotEmpty()) {
                item(key = "packs") { ShelfHeading("Albums and playlists", Modifier.animateItem().padding(top = 22.dp, bottom = 12.dp)) }
                items(packs.chunked(columns), key = { "p:" + it.first().key }) { row ->
                    Row(Modifier.animateItem().padding(horizontal = INSET.dp).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { row.forEach { PackCard(it, cell) } }
                }
            }
            if (tracks.isNotEmpty()) {
                item(key = "songs") { ShelfHeading("Songs", Modifier.animateItem().padding(top = 14.dp, bottom = 4.dp)) }
                items(tracks, key = { it.id }) { t ->
                    Box(Modifier.animateItem()) { TrackRow(t) { app.player.play(tracks, tracks.indexOfFirst { it.id == t.id }.coerceAtLeast(0)) } }
                }
            }
            if (saved.isEmpty() && queue.isEmpty() && failed.isEmpty()) {
                item(key = "empty") {
                    EmptyState("Nothing downloaded yet", "Tap the arrow on any album or playlist, or hold a song and choose Download. It will play with no connection.", Icons.Rounded.Download) {
                        GhostPill("Find music") { nav.select(local.humset.StartTab.SEARCH) }
                    }
                }
            }
        }
        TopBar("Downloads", scrolled) { RoundButton(Icons.Rounded.MoreHoriz, "Download options") { menu = true } }
    }
    if (menu) {
        Sheet({ menu = false }) { hide ->
            SheetTitle("Downloads")
            SheetRow(Icons.Rounded.Tune, "Download settings") { nav.openSettings(SettingsPage.DOWNLOADS); hide() }
            if (tracks.isNotEmpty()) {
                SheetRow(Icons.Rounded.FolderOpen, "Save all to phone's music", "For other apps") { download(tracks, share = ""); hide() }
                SheetRow(Icons.Rounded.Delete, "Remove all downloads", tint = Warn) { clearing = true; hide() }
            }
        }
    }
    if (clearing) ClearDownloads { clearing = false }
}

@Composable
fun ClearDownloads(close: () -> Unit) {
    val d = App.instance.downloads
    val saved by d.saved.collectAsState()
    Sheet(close) { hide ->
        SheetTitle("Remove all downloads?", "${songs(saved.size)}, ${size(saved.values.sumOf { it.bytes })}. They stay in your playlists and can be downloaded again. Copies in this phone's Music folder are kept.")
        SheetRow(Icons.Rounded.Delete, "Remove ${songs(saved.size)}", tint = Warn) { d.remove(saved.keys.toList()); hide() }
        SheetRow(Icons.Rounded.Close, "Keep them") { hide() }
    }
}

/** The song on its way, how many are left, and pause. */
@Composable
private fun NowDownloading() {
    val d = App.instance.downloads
    val queue by d.queue.collectAsState()
    val done by d.finished.collectAsState()
    val hold by d.hold.collectAsState()
    val t = d.current ?: queue.firstOrNull()?.track ?: return
    val accent = LocalTint.current.accent
    Panel(Modifier.padding(top = 8.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(t.thumbnail, 48.dp, 8.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, style = sans(15, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(hold?.text ?: "Downloading ${(done + 1).coerceAtMost(done + queue.size)} of ${done + queue.size}", style = sans(13, color = if (hold == Hold.SPACE) Warn else Ink2), maxLines = 3)
            }
            val stopped = hold == Hold.PAUSED || hold == Hold.SPACE
            Box(Modifier.size(44.dp).pressable(CircleShape, 0.86f, haptic = true) { if (stopped) d.resume() else d.pause() }, contentAlignment = Alignment.Center) {
                Icon(if (stopped) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (stopped) "Resume downloads" else "Pause downloads", tint = Ink1, modifier = Modifier.size(26.dp))
            }
            Box(Modifier.size(44.dp).pressable(CircleShape, 0.86f, haptic = true) { d.cancel(queue.map { it.track.id }) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, "Cancel all", tint = Ink2, modifier = Modifier.size(22.dp))
            }
        }
        val v = animateFloatAsState(d.progress, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow), label = "song")
        val back = veil(0.14f)
        Canvas(Modifier.padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 14.dp).fillMaxWidth().height(4.dp)) {
            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
            drawRoundRect(back, cornerRadius = r)
            if (v.value > 0.005f) drawRoundRect(accent, size = Size(size.width * v.value, size.height), cornerRadius = r)
        }
        if (hold == Hold.WIFI) Box(Modifier.padding(start = 14.dp, bottom = 14.dp)) { GhostPill("Use mobile data") { d.useAnyNetwork() } }
    }
}

/** Two across on a phone, and as many as fit comfortably on a wider screen. */
@Composable
fun gridCells(): Pair<Dp, Int> {
    val room = LocalWindow.current.width - LocalSides.current.let { it.start + it.end } - (INSET * 2).dp
    val n = if (room < 500.dp) 2 else (room / 168.dp).toInt().coerceIn(3, 7)
    return (room - 14.dp * (n - 1)) / n to n
}

@Composable
private fun PackCard(p: Pack, cell: Dp) {
    val app = App.instance
    val nav = LocalNav.current
    var menu by remember { mutableStateOf(false) }
    val own by app.playlists.all.collectAsState()
    val covers = if (p.key.startsWith(LOCAL_PACK)) own.firstOrNull { LOCAL_PACK + it.id == p.key }?.covers.orEmpty() else listOfNotNull(p.thumb)
    val here by remember(p) { derivedStateOf { p.ids.count { app.downloads.marks[it] == Mark.DONE } } }
    Column(Modifier.width(cell).pressable(scaleTo = 0.97f, label = "Open", onLongClick = { menu = true }) { nav.push(screenOf(p)) }) {
        Mosaic(covers, cell, 12.dp, if (p.key == "liked") Icons.Rounded.Favorite else Icons.AutoMirrored.Rounded.QueueMusic)
        Text(p.title, style = sans(15, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(if (here < p.ids.size) "$here of ${songs(p.ids.size)}" else songs(here), style = sans(13, color = Ink2), maxLines = 1)
    }
    if (menu) {
        Sheet({ menu = false }) { hide ->
            SheetTitle(p.title, p.subtitle.ifEmpty { null })
            val tracks = remember(p) { app.downloads.tracks(p) }
            SheetRow(Icons.Rounded.PlayArrow, "Play") { app.player.play(tracks); hide() }
            DownloadRows(tracks, p, hide)
        }
    }
}

private fun screenOf(p: Pack): Screen = if (p.key.startsWith(LOCAL_PACK)) Screen.Local(p.key.removePrefix(LOCAL_PACK)) else Screen.Kept(p.key)

/** A downloaded album or playlist, drawn from what is on the phone, so it opens with no connection. */
@Composable
fun KeptScreen(key: String) {
    val app = App.instance
    val packs by app.downloads.packs.collectAsState()
    val saved by app.downloads.saved.collectAsState()
    val queue by app.downloads.queue.collectAsState()
    val p = packs.firstOrNull { it.key == key }
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    if (p == null) {
        Column(Modifier.sides()) { Spacer(Modifier.statusBarsPadding().height(56.dp)); EmptyState("Not downloaded any more", "The songs were removed from this phone.") }
        TopBar(null, false)
        return
    }
    val tracks = remember(p, saved, queue) { app.downloads.tracks(p) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
            item(key = "top") { ListHeader(listOfNotNull(p.thumb), p.title, p.subtitle, tracks, p, Icons.AutoMirrored.Rounded.QueueMusic) }
            items(tracks, key = { it.id }) { t ->
                Box(Modifier.animateItem()) { TrackRow(t) { app.player.play(tracks, tracks.indexOfFirst { it.id == t.id }.coerceAtLeast(0)) } }
            }
        }
        TopBar(p.title, scrolled)
    }
}

/** The top of a list kept on this phone: its cover, its name, how long it is, and Play. */
@Composable
fun ListHeader(covers: List<String>, title: String, about: String, tracks: List<Track>, pack: Pack, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val low = short
    val side = if (low) (LocalWindow.current.height * 0.42f).coerceIn(120.dp, 180.dp) else (LocalWindow.current.width * 0.5f).coerceIn(150.dp, 230.dp)
    Box(Modifier.toEdges()) {
        CoverWash(covers.firstOrNull(), Modifier.fillMaxWidth().height(side + if (low) 130.dp else 190.dp))
        CoverHeader(low, { Mosaic(covers, side, 14.dp, icon) }) { align ->
            Text(title, style = display(22), maxLines = if (low) 2 else 3, overflow = TextOverflow.Ellipsis, textAlign = align)
            val secs = tracks.sumOf { (it.durationSecs ?: 0u).toLong() }
            val line = listOf(about, songs(tracks.size), if (secs > 0) formatTime(secs.toDouble()) else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
            Text(line, style = sans(14, FontWeight.Normal, Ink2), textAlign = align, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (tracks.isNotEmpty()) {
                Spacer(Modifier.height(if (low) 6.dp else 12.dp))
                PlayRow(tracks, pack)
            }
            if (!low) Spacer(Modifier.height(10.dp))
        }
    }
}
