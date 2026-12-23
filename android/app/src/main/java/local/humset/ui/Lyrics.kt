package local.humset.ui

import android.icu.text.Transliterator
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import local.humset.App
import local.humset.LyricSize
import local.humset.friendly
import local.humset.isCancel
import uniffi.humset_core.Lyrics
import uniffi.humset_core.LyricsVersion

private val latin: Transliterator by lazy { Transliterator.getInstance("Any-Latin; Latin-ASCII") }

/** The name of the writing system a text is in, for the picker ("Gurmukhi", "Latin"…). */
fun scriptOf(text: String): String {
    val counts = HashMap<Character.UnicodeScript, Int>()
    text.codePoints().limit(400).forEach { cp ->
        if (Character.isLetter(cp)) counts.merge(Character.UnicodeScript.of(cp), 1, Int::plus)
    }
    val top = counts.maxByOrNull { it.value }?.key ?: return "Latin"
    return top.name.lowercase().replaceFirstChar { it.uppercase() }
}

@Composable
fun LyricsPanel(trackId: String) {
    val app = App.instance
    val core = app.client.core
    val prefs = LocalPrefs.current
    val gen by app.sync.generation.collectAsState()
    var lyrics by remember(trackId) { mutableStateOf<Lyrics?>(null) }
    var loading by remember(trackId) { mutableStateOf(true) }
    var error by remember(trackId) { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(trackId, gen, attempt) {
        try {
            lyrics = app.client.call { core.lyrics(it, trackId) }
            error = null
        } catch (e: Throwable) {
            if (e.isCancel) return@LaunchedEffect
            error = e.friendly()
        }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        val l = lyrics
        val script = remember(l) { l?.let { ly -> scriptOf(ly.lines.take(30).joinToString(" ") { it.text }) } ?: "Latin" }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f, fill = false)) { SoftChip({ picker = true }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (l == null) "Find lyrics" else script, style = sans(14, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Rounded.KeyboardArrowDown, null, tint = Ink2, modifier = Modifier.size(18.dp))
                }
            } }
            if (l != null && script != "Latin") {
                Chip("Latin", prefs.lyricsInLatin) { app.settings.update { it.copy(lyricsInLatin = !it.lyricsInLatin) } }
            }
            Chip("Size", false) {
                app.settings.update { it.copy(lyricSize = LyricSize.entries[(it.lyricSize.ordinal + 1) % LyricSize.entries.size]) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                l != null -> LyricLines(l, prefs.lyricsInLatin && script != "Latin")
                loading -> Loading()
                error != null -> ErrorState(error!!) { error = null; loading = true; attempt++ }
                else -> EmptyState("No lyrics yet", "Pick a version from another source, or search by a different title.") {
                    GhostPill("Find lyrics", icon = Icons.Rounded.Search) { picker = true }
                }
            }
        }
    }
    if (picker) {
        LyricsPicker(trackId, lyrics, { picker = false }) { chosen ->
            core.setLyrics(trackId, chosen)
            if (chosen != null) lyrics = chosen else { lyrics = null; loading = true; attempt++ }
            app.sync.syncSoon()
        }
    }
}

/** The sung line big and bright, the rest stepping back. Scroll by hand and it waits for you. */
@Composable
private fun LyricLines(l: Lyrics, toLatin: Boolean) {
    val player = App.instance.player
    val size = LocalPrefs.current.lyricSize
    var lines by remember(l) { mutableStateOf(l.lines.map { it.text }) }
    LaunchedEffect(l, toLatin) {
        lines = if (toLatin) withContext(Dispatchers.Default) { l.lines.map { latin.transliterate(it.text) } } else l.lines.map { it.text }
    }
    val position = player.position.collectAsState()
    val current by remember(l) {
        derivedStateOf {
            // The position arrives a few times a second; lean forward so lines aren't late.
            val ms = (position.value * 1000).toLong() + 200
            if (!l.synced) -1 else l.lines.indexOfLast { it.startMs.toLong() <= ms }
        }
    }
    val list = rememberLazyListState()
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(dragged) {
        if (dragged) follow = false
        else if (!follow) { delay(3_500); follow = true }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val lead = with(LocalDensity.current) { (maxHeight * 0.3f).roundToPx() }
        LaunchedEffect(current, follow, size) { if (current >= 0 && follow) list.animateScrollToItem(current, -lead + with(list.layoutInfo) { -viewportStartOffset }) }
        LazyColumn(
            // Lines fade in and out at the ends instead of being cut off.
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.12f to Color.Black, 0.82f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            },
            state = list,
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = if (l.synced) maxHeight * 0.3f else 16.dp, bottom = maxHeight * 0.5f),
            verticalArrangement = Arrangement.spacedBy(if (size == LyricSize.SMALL) 12.dp else 18.dp),
        ) {
            itemsIndexed(lines) { i, text ->
                val on = i == current || !l.synced
                val color by animateColorAsState(if (on) Ink1 else Ink1.copy(alpha = if (i < current) 0.32f else 0.42f), tween(250), label = "line")
                val scale = animateFloatAsState(if (on) 1f else 0.95f, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow), label = "scale")
                val px = when (size) { LyricSize.SMALL -> 20; LyricSize.MEDIUM -> 26; LyricSize.LARGE -> 33 } - if (l.synced) 0 else 3
                Text(
                    text.ifBlank { "♪" }, style = sans(px, FontWeight.Bold), color = color,
                    modifier = Modifier.fillMaxWidth()
                        .graphicsLayer { scaleX = scale.value; scaleY = scale.value; transformOrigin = TransformOrigin(0f, 0.5f) }
                        .clickable(enabled = l.synced, onClickLabel = "Play from here") { follow = true; player.seek(l.lines[i].startMs.toDouble() / 1000) },
                )
            }
            item { Text("Lyrics from ${l.source}" + if (!l.synced) ". Not timed to the music." else "", style = sans(13, FontWeight.Medium, Ink3)) }
        }
    }
}

@Composable
private fun LyricsPicker(trackId: String, current: Lyrics?, close: () -> Unit, choose: (Lyrics?) -> Unit) {
    val app = App.instance
    val tint = LocalTint.current
    var versions by remember { mutableStateOf<List<LyricsVersion>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        versions = null
        error = null
        try {
            versions = app.client.call { app.client.core.lyricsVersions(it, trackId, query) }
        } catch (e: Throwable) {
            if (!e.isCancel) error = e.friendly()
        }
    }
    Sheet(close, scroll = false) { hide ->
        SheetTitle("Lyrics versions", "Your choice stays with the song and syncs to your Mac.")
        Column(Modifier.navigationBarsPadding().padding(horizontal = INSET.dp).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth().glass(CircleShape).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = Ink3, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) Text("Search another title", style = sans(15, FontWeight.Normal, Ink3))
                    BasicTextField(
                        text, { text = it }, singleLine = true, textStyle = sans(15, FontWeight.Medium), cursorBrush = SolidColor(Ink1),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { query = text.trim().ifEmpty { null } }), modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            val v = versions
            Box(Modifier.heightIn(max = LocalWindow.current.height * 0.5f)) {
                when {
                    error != null -> Text(error!!, style = sans(14, FontWeight.Medium, Warn))
                    v == null -> Loading(Modifier.fillMaxWidth().height(160.dp))
                    v.isEmpty() -> Text("No versions found. Try searching a different title.", style = sans(14, FontWeight.Normal, Ink2))
                    else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(v) { ver ->
                            val chosen = current != null && current.lines.take(4).map { it.text } == ver.lyrics.lines.take(4).map { it.text }
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(corner(14.dp)))
                                    .background(if (chosen) tint.accent.copy(alpha = 0.18f) else veil(0.06f))
                                    .clickable { choose(ver.lyrics); hide() }.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(ver.script + (if (ver.synced) ", synced" else ", not timed") + ", from " + ver.source, style = sans(14, FontWeight.SemiBold))
                                    Text("${ver.title} by ${ver.artist}", style = sans(13, FontWeight.Normal, Ink3), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(ver.preview, style = sans(13, FontWeight.Normal, Ink2), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (chosen) Icon(Icons.Rounded.Check, "Chosen", tint = tint.accent)
                            }
                        }
                    }
                }
            }
            GhostPill("Choose automatically") { choose(null); hide() }
        }
    }
}
