package local.humset.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.FamilyRestroom
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Piano
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Umbrella
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import local.humset.App
import local.humset.artistLine
import local.humset.friendly
import local.humset.isCancel
import uniffi.humset_core.Item
import uniffi.humset_core.Mood
import uniffi.humset_core.MoodGroup
import uniffi.humset_core.PageId
import uniffi.humset_core.SearchFilter
import uniffi.humset_core.SearchPage
import uniffi.humset_core.Shelf
import uniffi.humset_core.ShelfStyle
import uniffi.humset_core.Suggestions

/** Search: a wall of moods to tap when you don't know what you want, and fast answers when you do. */
@Composable
fun SearchScreen() {
    val app = App.instance
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var text by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SearchFilter.ALL) }
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<SearchPage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<Suggestions?>(null) }
    var recent by remember { mutableStateOf(app.client.core.recentSearches()) }
    val gen by app.sync.generation.collectAsState()
    LaunchedEffect(gen) { recent = app.client.core.recentSearches() }

    fun submit(q: String) {
        val query = q.trim()
        if (query.isEmpty()) return
        text = query
        submitted = query
        suggestions = null
        app.client.core.rememberSearch(query)
        recent = app.client.core.recentSearches()
        focus.clearFocus()
        keyboard?.hide()
    }

    // Completions while typing, after a short pause.
    LaunchedEffect(text) {
        if (text.isBlank() || text.trim() == submitted) { suggestions = null; return@LaunchedEffect }
        delay(180)
        suggestions = runCatching { app.client.call { app.client.core.suggest(it, text.trim()) } }.getOrNull()
    }
    LaunchedEffect(submitted, filter, attempt) {
        if (submitted.isEmpty()) { results = null; error = null; return@LaunchedEffect }
        searching = true
        error = null
        if (results?.query?.equals(submitted, ignoreCase = true) == false) results = null
        try {
            results = app.client.call { app.client.core.search(it, submitted, filter) }
        } catch (e: Throwable) {
            if (!e.isCancel) error = e.friendly()
        }
        searching = false
    }

    Column(Modifier.fillMaxSize()) {
        // The title steps aside for the results, as the field moves up into its place.
        var typing by remember { mutableStateOf(false) }
        val bare = text.isEmpty() && !typing
        AnimatedVisibility(bare, Modifier.sides()) { TabHeader("Search") }
        AnimatedVisibility(!bare) { Spacer(Modifier.statusBarsPadding().height(10.dp)) }
        SearchField(text, onFocus = { typing = it }, onChange = {
            text = it
            if (it.isEmpty()) { submitted = ""; results = null }
        }, onSubmit = { submit(text) })

        val sug = suggestions
        when {
            sug != null && text.isNotBlank() && text.trim() != submitted -> SuggestionList(sug, ::submit)
            submitted.isEmpty() -> BrowseWall(recent, onRecent = ::submit, onForget = {
                app.client.core.forgetSearch(it); recent = app.client.core.recentSearches()
            })
            else -> Results(results, filter, { filter = it }, searching, error) { attempt++ }
        }
    }
}

@Composable
private fun SearchField(text: String, onFocus: (Boolean) -> Unit, onChange: (String) -> Unit, onSubmit: () -> Unit) {
    val focus = remember { FocusRequester() }
    Row(
        Modifier.sides().padding(horizontal = INSET.dp).padding(top = 2.dp, bottom = 10.dp).fillMaxWidth().height(46.dp)
            .glass(CircleShape, alpha = 0.1f).clip(CircleShape)
            .clickable { focus.requestFocus() }.padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = Ink2, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Text("Songs, artists, albums", style = sans(16, FontWeight.Normal, Ink3), maxLines = 1)
            BasicTextField(
                text, onChange, singleLine = true,
                textStyle = sans(16, FontWeight.Medium),
                cursorBrush = SolidColor(Ink1),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { onFocus(it.isFocused) },
            )
        }
        if (text.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, modifier = Modifier.offset(x = 12.dp)) { Icon(Icons.Rounded.Close, "Clear search", tint = Ink2) }
        }
    }
}

// ----- the mood wall -----

@Composable
private fun BrowseWall(recent: List<String>, onRecent: (String) -> Unit, onForget: (String) -> Unit) {
    val app = App.instance
    var groups by remember { mutableStateOf<List<MoodGroup>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    ScrollToTop(list)
    LaunchedEffect(attempt) {
        try {
            groups = app.client.call { app.client.core.moods(it) }
        } catch (e: Throwable) {
            if (!e.isCancel) error = e.friendly()
        }
    }
    val across = if (LocalWindow.current.width >= 600.dp) 4 else 2
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
        if (recent.isNotEmpty()) {
            item {
                LazyRow(Modifier.toEdges(), contentPadding = shelfSpace(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(recent.take(10), key = { it }) { q ->
                        Row(
                            Modifier.pressable(CircleShape, label = "Search") { onRecent(q) }.background(veil(0.085f)).height(38.dp).padding(start = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(q, style = sans(14, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 190.dp))
                            Icon(Icons.Rounded.Close, "Forget $q", tint = Ink3, modifier = Modifier.clip(CircleShape).clickable { onForget(q) }.padding(horizontal = 12.dp, vertical = 11.dp).size(16.dp))
                        }
                    }
                }
            }
        }
        val g = groups
        when {
            g != null -> {
                g.forEach { group ->
                    item(key = "t:" + group.title) {
                        ShelfHeading(group.title, Modifier.padding(top = 20.dp, bottom = 8.dp))
                    }
                    group.moods.chunked(across).forEach { pair ->
                        item(key = "m:" + group.title + pair.first().params) {
                            Row(Modifier.padding(horizontal = INSET.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                pair.forEach { m -> MoodTile(m, Modifier.weight(1f)) }
                                repeat(across - pair.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
            error != null -> item { ErrorState(error!!) { error = null; attempt++ } }
            else -> item { GhostRows(6, Modifier.padding(top = 20.dp)) }
        }
    }
}

/** YouTube's color for a mood, brought to one depth and richness so the wall reads as a set. */
private fun tone(mood: Mood): Pair<Color, Color> {
    val h = FloatArray(3)
    android.graphics.Color.colorToHSV(mood.color.toInt(), h)
    // Greys get a hue from their name, the same one every time; yellows turn to amber, which carries white text.
    val hue = when {
        h[1] < 0.15f -> floatArrayOf(215f, 262f, 335f, 190f)[(mood.title.hashCode() and 0xFFFF) % 4]
        h[0] in 36f..78f -> 24f + (h[0] - 36f) * 0.35f
        else -> h[0]
    }
    val green = hue in 79f..170f
    return Color.hsv(hue, if (hue < 40f) 0.72f else 0.6f, if (green) 0.68f else 0.82f) to Color.hsv((hue + 344f) % 360f, 0.74f, if (green) 0.4f else 0.5f)
}

@Composable
private fun MoodTile(mood: Mood, modifier: Modifier) {
    val nav = LocalNav.current
    val (top, bottom) = remember(mood) { tone(mood) }
    val shape = RoundedCornerShape(corner(18.dp))
    Box(
        modifier.height(96.dp)
            .pressable(shape, label = "Open") {
                nav.moodColors[mood.params] = top
                nav.open(PageId.Category(mood.params, mood.title))
            }
            .background(Brush.linearGradient(listOf(top, bottom)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.04f))), shape)
            .padding(14.dp),
    ) {
        val letters = LETTERS[mood.title]
        if (letters != null) Text(letters, style = sans(23, FontWeight.Bold, Color.White), maxLines = 1)
        else Icon(SYMBOLS[mood.title] ?: Icons.Rounded.MusicNote, null, tint = Color.White, modifier = Modifier.size(25.dp))
        Text(
            mood.title, style = sans(16, FontWeight.SemiBold, Color.White), maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

/** Language genres get a word in their own script, as on the Mac. */
private val LETTERS = mapOf(
    "Punjabi" to "ਪੰ", "Hindi" to "हि", "Haryanvi" to "ह", "Bhojpuri" to "भो", "Marathi" to "म", "Bengali" to "বা",
    "Gujarati" to "ગુ", "Tamil" to "த", "Telugu" to "తె", "Kannada" to "ಕ", "Malayalam" to "മ", "Arabic" to "ع",
    "J-Pop" to "あ", "K-Pop" to "한",
)

private val SYMBOLS: Map<String, ImageVector> = mapOf(
    "Chill" to Icons.Rounded.Cloud, "Commute" to Icons.Rounded.DirectionsCar, "Energize" to Icons.Rounded.Bolt,
    "Feel good" to Icons.Rounded.WbSunny, "Focus" to Icons.Rounded.CenterFocusStrong, "Gaming" to Icons.Rounded.SportsEsports,
    "Party" to Icons.Rounded.Celebration, "Romance" to Icons.Rounded.Favorite, "Sad" to Icons.Rounded.Umbrella,
    "Sleep" to Icons.Rounded.Bedtime, "Workout" to Icons.Rounded.DirectionsRun,
    "Hip-hop" to Icons.Rounded.Mic, "Desi hip-hop" to Icons.Rounded.Mic, "Rock" to Icons.Rounded.Bolt,
    "Classical" to Icons.Rounded.Piano, "Hindustani classical" to Icons.Rounded.Piano, "Carnatic classical" to Icons.Rounded.Piano,
    "Dance & electronic" to Icons.Rounded.GraphicEq, "Pop" to Icons.Rounded.AutoAwesome, "Indian pop" to Icons.Rounded.AutoAwesome,
    "Latin" to Icons.Rounded.LocalFireDepartment, "African" to Icons.Rounded.Public, "Decades" to Icons.Rounded.History,
    "Family" to Icons.Rounded.FamilyRestroom, "Indie & alternative" to Icons.Rounded.Headphones, "Indian indie" to Icons.Rounded.Headphones,
)

// ----- while typing -----

@Composable
private fun SuggestionList(s: Suggestions, submit: (String) -> Unit) {
    val app = App.instance
    val nav = LocalNav.current
    LazyColumn(contentPadding = dockSpace()) {
        item {
            Column {
                s.completions.take(5).forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { submit(c) }.padding(horizontal = INSET.dp + 2.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Search, null, tint = Ink3, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(c, style = sans(16, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        itemsIndexed(s.items, key = { i, it -> "$i:${it.key}" }) { _, item ->
            when (item) {
                is Item.Song -> TrackRow(item.track) { app.player.startRadio(item.track) }
                else -> SummaryRow(item) { item.pageId?.let { nav.open(it) } }
            }
        }
    }
}

@Composable
private fun SummaryRow(item: Item, onClick: () -> Unit) {
    val s = item.summary ?: return
    var menu by remember { mutableStateOf(false) }
    if (menu) CollectionSheet(item) { menu = false }
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClickLabel = "Open", onLongClickLabel = "More", onLongClick = { menu = true }, onClick = onClick).padding(horizontal = INSET.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(s.thumbnail, 48.dp, 6.dp, circle = item.isArtist)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, style = sans(15, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.subtitle, style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ----- results -----

@Composable
private fun Results(
    page: SearchPage?, filter: SearchFilter, setFilter: (SearchFilter) -> Unit,
    searching: Boolean, error: String?, retry: () -> Unit,
) {
    val app = App.instance
    val nav = LocalNav.current
    Column {
        LazyRow(contentPadding = shelfSpace(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SearchFilter.entries) { f ->
                Chip(f.name.lowercase().replaceFirstChar { it.uppercase() }, f == filter) { setFilter(f) }
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            error != null -> Box(Modifier.sides()) { ErrorState(error, retry) }
            page == null || (searching && page.filter != filter) -> GhostRows(modifier = Modifier.sides().padding(top = 12.dp))
            page.shelves.isEmpty() -> Box(Modifier.sides()) { EmptyState("No matches", "Try fewer words, or check the spelling.") }
            else -> LazyColumn(contentPadding = dockSpace(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                page.shelves.forEachIndexed { i, shelf ->
                    if (shelf.style == ShelfStyle.TOP && shelf.items.isNotEmpty()) {
                        item(key = "top$i") { TopResult(shelf) }
                        return@forEachIndexed
                    }
                    item(key = "h$i") { ShelfHeading(shelf.title, Modifier.padding(top = 14.dp, bottom = 4.dp)) }
                    itemsIndexed(shelf.items, key = { j, it -> "$i:$j:${it.key}" }) { _, item ->
                        when (item) {
                            is Item.Song -> TrackRow(item.track) { app.player.startRadio(item.track) }
                            else -> SummaryRow(item) { item.pageId?.let { nav.open(it) } }
                        }
                    }
                }
            }
        }
    }
}

/** The best match, large, washed in its own cover's colors. */
@Composable
private fun TopResult(shelf: Shelf) {
    val app = App.instance
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val main = shelf.items.first()
    val songs = shelf.items.drop(1).mapNotNull { it.songOrNull }
    val url = main.songOrNull?.thumbnail ?: main.summary?.thumbnail
    val tint = rememberTint(url, page = true)
    val title = main.songOrNull?.title ?: main.summary?.title ?: ""
    val sub = main.songOrNull?.artistLine ?: main.summary?.subtitle ?: ""
    Column(
        Modifier.padding(horizontal = INSET.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(corner(22.dp)))
            .background(tint.accent.copy(alpha = 0.16f))
            .clickable { main.songOrNull?.let { app.player.startRadio(it) } ?: main.pageId?.let { nav.open(it) } }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(url, 84.dp, 10.dp, circle = main.isArtist)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = display(18), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(sub, style = sans(13, FontWeight.Medium, Ink2), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Ink1).clickable(role = Role.Button) {
                    main.songOrNull?.let { app.player.startRadio(it) }
                        ?: main.pageId?.let { id -> scope.launch { withTracks(id) { app.player.play(it) } } }
                },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PlayArrow, "Play", tint = if (LocalPalette.current.dark) Color.Black else Color.White) }
        }
        if (songs.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            songs.take(4).forEach { t ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { app.player.startRadio(t) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(t.thumbnail, 40.dp, 6.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = sans(14, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artistLine, style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
