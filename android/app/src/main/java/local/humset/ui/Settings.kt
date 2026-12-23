package local.humset.ui

import androidx.compose.material.icons.outlined.Key
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.History
import local.humset.Update
import local.humset.Focus
import local.humset.Refresh
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.aspectRatio
import local.humset.Skin
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.outlined.PlayCircle
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.humset.AccentSource
import local.humset.App
import local.humset.BackdropStyle
import local.humset.CornerStyle
import local.humset.CoverStyle
import local.humset.EQ_FREQS
import local.humset.EQ_PRESETS
import local.humset.GlassStyle
import local.humset.LyricSize
import local.humset.Prefs
import local.humset.Quality
import local.humset.RowDensity
import local.humset.ScrubStyle
import local.humset.StartTab
import local.humset.SwipeAction
import local.humset.ThemeMode
import local.humset.TypeStyle

private fun set(change: (Prefs) -> Prefs) = App.instance.settings.update(change)

@Composable
fun SettingsScreen(page: SettingsPage) {
    val nav = LocalNav.current
    val app = App.instance
    val title = when (page) {
        SettingsPage.ROOT -> "Settings"
        SettingsPage.APPEARANCE -> "Appearance"
        SettingsPage.PLAYER -> "Player screen"
        SettingsPage.BROWSING -> "Home and gestures"
        SettingsPage.PLAYBACK -> "Playback and storage"
        SettingsPage.SOUND -> "Sound"
        SettingsPage.MAC -> "Your Mac"
        SettingsPage.ACCOUNT -> "Account"
        SettingsPage.DOWNLOADS -> "Downloads"
        SettingsPage.DATA -> "History and backup"
        SettingsPage.UPDATES -> "Updates"
    }
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 60 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = dockSpace()) {
            item { TitleHeader(title) }
            item {
                when (page) {
                    SettingsPage.ROOT -> {
                        val status by app.sync.status.collectAsState()
                        Column {
                            val who by app.account.who.collectAsState()
                            val ready = app.updates.now.collectAsState().value as? Update.Found
                            if (ready != null) {
                                Panel(Modifier.padding(top = 8.dp, bottom = 10.dp)) {
                                    Door(Icons.Outlined.SystemUpdate, "Humset Music ${ready.release.version} is ready", 0xFF2E8BF0, "Update") { nav.openSettings(SettingsPage.UPDATES) }
                                }
                            }
                            Panel(Modifier.padding(top = 8.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().clickable(role = Role.Button) { nav.openSettings(SettingsPage.ACCOUNT) }.padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Avatar(who, 54.dp)
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(if (who == null) "Sign in" else who?.name ?: "Signed in", style = sans(19, FontWeight.SemiBold), maxLines = 1)
                                        Text(
                                            when { who == null -> "Your YouTube Music library and likes"; who?.expired == true -> "Sign in again"; who?.own == true -> "YouTube Music account"; else -> "Shared by your Mac" },
                                            style = sans(14, color = if (who?.expired == true) Warn else Ink2), maxLines = 1,
                                        )
                                    }
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Ink3, modifier = Modifier.size(20.dp))
                                }
                            }
                            Panel(Modifier.padding(top = 18.dp)) {
                                Door(Icons.Outlined.Palette, "Appearance", 0xFF3F7BF2, SKINS.first { it.first == LocalPrefs.current.skin }.second) { nav.openSettings(SettingsPage.APPEARANCE) }
                                Hair(60)
                                Door(Icons.Outlined.SmartDisplay, "Player screen", 0xFF8B5CF0) { nav.openSettings(SettingsPage.PLAYER) }
                                Hair(60)
                                Door(Icons.Outlined.TouchApp, "Home and gestures", 0xFFF08A24) { nav.openSettings(SettingsPage.BROWSING) }
                            }
                            Panel(Modifier.padding(top = 18.dp)) {
                                Door(Icons.Rounded.GraphicEq, "Sound", 0xFFEC4A78) { nav.openSettings(SettingsPage.SOUND) }
                                Hair(60)
                                Door(Icons.Outlined.PlayCircle, "Playback and storage", 0xFF1C9BC9) { nav.openSettings(SettingsPage.PLAYBACK) }
                                Hair(60)
                                val saved by app.downloads.saved.collectAsState()
                                Door(Icons.Outlined.DownloadForOffline, "Downloads", 0xFF2FA862, if (saved.isEmpty()) null else songs(saved.size)) { nav.openSettings(SettingsPage.DOWNLOADS) }
                            }
                            Panel(Modifier.padding(top = 18.dp)) {
                                Door(Icons.Outlined.Laptop, "Your Mac", 0xFF6E7480, if (status.paired) "Paired" else "Not paired") { nav.openSettings(SettingsPage.MAC) }
                                Hair(60)
                                Door(Icons.Outlined.History, "History and backup", 0xFF8E6CE0) { nav.openSettings(SettingsPage.DATA) }
                                Hair(60)
                                val update by app.updates.now.collectAsState()
                                Door(Icons.Outlined.SystemUpdate, "Updates", 0xFF2E8BF0, if (update is Update.Found) "New" else app.updates.version) { nav.openSettings(SettingsPage.UPDATES) }
                            }
                            Text(
                                "Humset Music plays from YouTube Music's catalog. Your history, playlists and searches stay on your devices.",
                                style = sans(13, FontWeight.Normal, Ink3), modifier = Modifier.padding(INSET.dp),
                            )
                        }
                    }
                    SettingsPage.APPEARANCE -> Appearance()
                    SettingsPage.PLAYER -> PlayerLook()
                    SettingsPage.BROWSING -> Browsing()
                    SettingsPage.PLAYBACK -> Playback()
                    SettingsPage.SOUND -> SoundControls()
                    SettingsPage.MAC -> MacSettings()
                    SettingsPage.ACCOUNT -> AccountSettings()
                    SettingsPage.DOWNLOADS -> DownloadSettings()
                    SettingsPage.DATA -> DataSettings()
                    SettingsPage.UPDATES -> UpdateSettings()
                }
            }
        }
        TopBar(title, scrolled)
    }
}

// ----- rows -----

@Composable
fun Door(icon: ImageVector, label: String, color: Long, detail: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(30.dp).background(Brush.verticalGradient(listOf(lerp(Color(color), Color.White, 0.14f), Color(color))), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(19.dp)) }
        Spacer(Modifier.width(14.dp))
        Text(label, style = sans(17), modifier = Modifier.weight(1f))
        if (detail != null) Text(detail, style = sans(16, color = Ink3))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Ink3, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun Group(title: String, detail: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = INSET.dp).padding(top = 26.dp)) {
        Text(title, style = sans(16, FontWeight.SemiBold), modifier = Modifier.semantics { heading() })
        if (detail != null) Text(detail, style = sans(14, FontWeight.Normal, Ink2), modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.height(12.dp))
        content()
    }
}

/** Lets a sideways-scrolling row run to the screen's edges from inside padded content. */
private fun Modifier.bleed() = layout { m, c ->
    val extra = INSET.dp.roundToPx() * 2
    val p = m.measure(c.copy(maxWidth = c.maxWidth + extra, minWidth = c.maxWidth + extra))
    layout(c.maxWidth, p.height) { p.place(-extra / 2, 0) }
}

@Composable
private fun SwitchRow(label: String, detail: String?, on: Boolean, change: (Boolean) -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    Row(
        Modifier.fillMaxWidth().toggleable(on, touch, LocalIndication.current, role = Role.Switch, onValueChange = change).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = sans(16, FontWeight.Medium))
            if (detail != null) Text(detail, style = sans(13, color = Ink2))
        }
        Spacer(Modifier.width(16.dp))
        Toggle(on, pressed)
    }
}

/**
 * A slider for one setting. While your finger is on it only the slider and the sound follow;
 * the setting is saved, and the rest of the app updated, once you let go.
 */
@Composable
private fun SliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, step: Float = 0f, reset: Float, apply: (Prefs, Float) -> Prefs,
) {
    var live by remember { mutableStateOf<Float?>(null) }
    val v = live ?: value
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = sans(16, FontWeight.Medium), modifier = Modifier.weight(1f))
            Text(
                show(v), style = sans(14, FontWeight.Medium, if (abs(v - reset) > 0.001f) LocalTint.current.accent else Ink2),
                modifier = Modifier.clip(CircleShape).clickable(onClickLabel = "Reset $label") { set { apply(it, reset) } }.padding(8.dp),
            )
        }
        ThinSlider(label, v, range, show(v), step = step, done = { live?.let { x -> set { apply(it, x) } }; live = null }) { x ->
            live = x
            App.instance.settings.preview { apply(it, x) }
        }
    }
}

/** A choice you can see before you make it. */
@Composable
private fun Picture(label: String, on: Boolean, onClick: () -> Unit, draw: @Composable () -> Unit) {
    val shape = RoundedCornerShape(corner(14.dp))
    Column(
        Modifier.width(100.dp).semantics { selected = on }.pressable(haptic = true, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(100.dp, 112.dp).clip(shape).border(if (on) 3.dp else 1.dp, if (on) LocalTint.current.accent else veil(0.16f), shape)) { draw() }
        Text(label, style = sans(14, if (on) FontWeight.SemiBold else FontWeight.Medium, if (on) LocalTint.current.accent else Ink1), maxLines = 1)
    }
}

// ----- appearance -----

private val SKINS = listOf(
    Skin.HUMSET to "Humset", Skin.ROSE to "Rose", Skin.MIDNIGHT to "Midnight", Skin.STARLIGHT to "Starlight",
    Skin.GRAPHITE to "Graphite", Skin.ALPINE to "Alpine", Skin.LAVENDER to "Lavender", Skin.DESERT to "Desert",
)

@Composable
private fun Appearance() {
    val p = LocalPrefs.current
    val dark = LocalPalette.current.dark
    Column {
        Panel(Modifier.padding(top = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                val day = Palette.of(p.skin, false, false)
                val night = Palette.of(p.skin, true, p.black)
                ModeChoice("Light", p.theme == ThemeMode.LIGHT, day, day) { set { it.copy(theme = ThemeMode.LIGHT) } }
                ModeChoice("Dark", p.theme == ThemeMode.DARK, night, night) { set { it.copy(theme = ThemeMode.DARK) } }
                ModeChoice("Auto", p.theme == ThemeMode.SYSTEM, day, night) { set { it.copy(theme = ThemeMode.SYSTEM) } }
            }
            Hair()
            SwitchRow("True black", "Dark pages in pure black, easy on OLED screens", p.black) { v -> set { it.copy(black = v) } }
        }
        Group("Theme", if (p.accent == AccentSource.HUMSET) "Each one comes in light and dark." else "Each one comes in light and dark. Choosing one brings back its own accent color.") {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SKINS.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { (skin, name) ->
                            SkinChoice(name, p.skin == skin, Palette.of(skin, dark, p.black), Modifier.weight(1f)) {
                                // A theme is a whole: its color and plain pages come with it.
                                set { it.copy(skin = skin, accent = AccentSource.HUMSET, backdrop = BackdropStyle.CLEAN) }
                            }
                        }
                    }
                }
            }
        }
        Group("Accent color", when (p.accent) {
            AccentSource.HUMSET -> "The theme's own color. The player and albums still take on their covers."
            AccentSource.COVER -> "Taken from the cover that's playing."
            AccentSource.WALLPAPER -> "Taken from your wallpaper."
            AccentSource.CUSTOM -> "Drag to choose."
        }) {
            Segments(
                listOfNotNull(AccentSource.HUMSET to "Theme", AccentSource.COVER to "Cover", if (Build.VERSION.SDK_INT >= 31) AccentSource.WALLPAPER to "Wallpaper" else null, AccentSource.CUSTOM to "Custom"),
                p.accent,
            ) { v -> set { it.copy(accent = v) } }
            if (p.accent == AccentSource.CUSTOM) {
                Spacer(Modifier.height(14.dp))
                HueBar(p.hue) { v -> set { it.copy(hue = v) } }
            }
        }
        Group("Background", when (p.backdrop) {
            BackdropStyle.CLEAN -> "Plain pages. Only the player and albums are lit by their covers."
            BackdropStyle.AURORA -> "Lit by the cover, and drifting slowly on the player screen."
            BackdropStyle.GLOW -> "Lit by the cover, holding still."
            BackdropStyle.PLAIN -> "One flat color. Easiest on the battery."
        }) {
            Segments(listOf(BackdropStyle.CLEAN to "Clean", BackdropStyle.GLOW to "Glow", BackdropStyle.AURORA to "Aurora", BackdropStyle.PLAIN to "Plain"), p.backdrop) { v -> set { it.copy(backdrop = v) } }
        }
        Group("Glass", when (p.glass) {
            GlassStyle.LIQUID -> "The tab bar and player bend and blur what's behind them."
            GlassStyle.FROSTED -> "A deeper blur, without the bent edges."
            GlassStyle.SOLID -> "No blur. The fastest choice on older phones."
        }) {
            Segments(listOf(GlassStyle.LIQUID to "Liquid", GlassStyle.FROSTED to "Frosted", GlassStyle.SOLID to "Solid"), p.glass) { v -> set { it.copy(glass = v) } }
        }
        Group("Titles") {
            Segments(listOf(TypeStyle.CLEAN to "Clean", TypeStyle.LOUD to "Wide", TypeStyle.SYSTEM to "Phone font"), p.type) { v -> set { it.copy(type = v) } }
        }
        Group("Corners") {
            Segments(listOf(CornerStyle.SHARP to "Sharp", CornerStyle.SOFT to "Soft", CornerStyle.ROUND to "Round"), p.corners) { v -> set { it.copy(corners = v) } }
        }
        Group("Song rows") {
            Segments(listOf(RowDensity.COMFORTABLE to "Roomy", RowDensity.COMPACT to "Compact"), p.density) { v -> set { it.copy(density = v) } }
        }
        Panel(Modifier.padding(top = 26.dp)) {
            SwitchRow("Fold the tabs while scrolling", "They shrink into one button beside the mini player", p.foldBar) { v -> set { it.copy(foldBar = v) } }
            Hair()
            SwitchRow("Highest refresh rate", "As smooth as your screen allows. Off keeps 60 Hz to save battery", p.refresh == Refresh.HIGHEST) { v -> set { it.copy(refresh = if (v) Refresh.HIGHEST else Refresh.STANDARD) } }
            Hair()
            SwitchRow("Motion", "Drifting light and scrolling titles", p.motion) { v -> set { it.copy(motion = v) } }
            Hair()
            SwitchRow("Vibration", "A light tick when you press things", p.haptics) { v -> set { it.copy(haptics = v) } }
        }
        ResetButton {
            val d = Prefs()
            it.copy(refresh = d.refresh, theme = d.theme, skin = d.skin, black = d.black, accent = d.accent, hue = d.hue, backdrop = d.backdrop, glass = d.glass, type = d.type, corners = d.corners, density = d.density, motion = d.motion, haptics = d.haptics, foldBar = d.foldBar)
        }
    }
}

/** Puts one page's settings back, with a way out. */
@Composable
private fun ResetButton(change: (Prefs) -> Prefs) {
    val before = LocalPrefs.current
    val app = App.instance
    if (change(before) == before) return
    Box(Modifier.padding(INSET.dp)) {
        GhostPill("Reset this page") { set(change); app.say("Back to the defaults.", "Undo") { set { before } } }
    }
}

/** Light, Dark or Auto, shown as the app itself in miniature. */
@Composable
private fun ModeChoice(label: String, on: Boolean, left: Palette, right: Palette, onClick: () -> Unit) {
    val accent = LocalTint.current.accent
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.semantics(mergeDescendants = true) { selected = on }.pressable(haptic = true, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Canvas(Modifier.size(74.dp, 148.dp).clip(shape).border(1.dp, veil(0.16f), shape)) {
            drawApp(left)
            if (right != left) clipRect(left = size.width / 2) { drawApp(right) }
        }
        Text(label, style = sans(15, FontWeight.Medium))
        Box(Modifier.size(22.dp).background(if (on) accent else Color.Transparent, CircleShape).border(if (on) 0.dp else 1.5.dp, if (on) Color.Transparent else Ink3, CircleShape), contentAlignment = Alignment.Center) {
            if (on) Icon(Icons.Rounded.Check, null, tint = LocalTint.current.onAccent, modifier = Modifier.size(16.dp))
        }
    }
}

private fun DrawScope.drawApp(p: Palette) {
    val u = size.width / 74
    fun bar(x: Float, y: Float, w: Float, h: Float, c: Color) = drawRoundRect(c, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(h * u / 2))
    fun tile(x: Float, y: Float, side: Float, c: Color, r: Float = 4f) = drawRoundRect(c, Offset(x * u, y * u), Size(side * u, side * u), CornerRadius(r * u))
    drawRect(p.ground)
    bar(8f, 13f, 27f, 6f, p.ink)
    tile(8f, 27f, 27f, p.accent)
    tile(39f, 27f, 27f, p.raised)
    for (i in 0..2) {
        val y = 64f + i * 16
        tile(8f, y, 11f, p.raised, 2.5f)
        bar(23f, y + 1.5f, if (i == 1) 24f else 32f, 3f, p.ink.copy(alpha = 0.8f))
        bar(23f, y + 7f, 18f, 2.5f, p.ink3.copy(alpha = 0.4f))
    }
    bar(7f, 112f, 60f, 12f, p.raised)
    bar(7f, 127f, 60f, 14f, p.raised)
    drawCircle(p.accent, 2.6f * u, Offset(17 * u, 134 * u))
    drawCircle(p.ink3, 2.2f * u, Offset(37 * u, 134 * u))
    drawCircle(p.ink3, 2.2f * u, Offset(57 * u, 134 * u))
}

/** One theme: its page, a panel on it, and its color. */
@Composable
private fun SkinChoice(name: String, on: Boolean, p: Palette, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val ring = LocalTint.current.accent
    Column(
        modifier.semantics(mergeDescendants = true) { selected = on }.pressable(haptic = true, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).border(2.5.dp, if (on) ring else Color.Transparent, RoundedCornerShape(22.dp)).padding(4.5.dp)) {
            Canvas(Modifier.fillMaxSize().clip(shape).border(1.dp, veil(0.14f), shape)) {
                drawRect(p.ground)
                val w = size.width
                drawRoundRect(p.raised, Offset(w * 0.16f, w * 0.6f), Size(w * 0.68f, w * 0.22f), CornerRadius(w * 0.11f))
                drawCircle(p.accent, w * 0.16f, Offset(w * 0.5f, w * 0.34f))
            }
        }
        Text(name, style = sans(13, if (on) FontWeight.SemiBold else FontWeight.Medium, if (on) Ink1 else Ink2), maxLines = 1)
    }
}

@Composable
private fun HueBar(saved: Float, change: (Float) -> Unit) {
    val set by rememberUpdatedState(change)
    var live by remember { mutableStateOf<Float?>(null) }
    val hue = live ?: saved
    val colors = remember { List(13) { Color.hsv(it * 30f % 360f, 0.5f, 1f) } }
    Canvas(
        Modifier.fillMaxWidth().height(48.dp)
            .semantics {
                contentDescription = "Accent color"
                progressBarRangeInfo = ProgressBarRangeInfo(hue, 0f..360f)
                setProgress { set(it.coerceIn(0f, 360f)); true }
            }
            .pointerInput(Unit) { detectTapGestures { set((it.x / size.width).coerceIn(0f, 1f) * 360f) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragEnd = { live?.let(set); live = null }, onDragCancel = { live?.let(set); live = null }) { c, _ ->
                    c.consume(); live = (c.position.x / size.width).coerceIn(0f, 1f) * 360f
                }
            },
    ) {
        val h = 22.dp.toPx()
        drawRoundRect(Brush.horizontalGradient(colors), Offset(0f, (size.height - h) / 2), Size(size.width, h), CornerRadius(h / 2))
        val r = 17.dp.toPx()
        val at = Offset((size.width * hue / 360f).coerceIn(r, size.width - r), size.height / 2)
        drawCircle(Color.White, r, at)
        drawCircle(Color.Black.copy(alpha = 0.25f), r, at, style = Stroke(1.dp.toPx()))
        drawCircle(Color.hsv(hue % 360f, 0.5f, 1f), r - 4.dp.toPx(), at)
    }
}

// ----- player screen -----

@Composable
private fun PlayerLook() {
    val p = LocalPrefs.current
    val accent = LocalTint.current.accent
    val ink = Ink1
    val ground = LocalPalette.current.raised
    Column {
        Group("Cover") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.bleed().horizontalScroll(rememberScrollState()).padding(horizontal = INSET.dp)) {
                listOf(CoverStyle.DECK to "Card", CoverStyle.FULL to "Full width", CoverStyle.VINYL to "Record").forEach { (v, label) ->
                    Picture(label, p.cover == v, { set { it.copy(cover = v) } }) {
                        Canvas(Modifier.fillMaxSize().background(ground)) {
                            val u = size.width / 20
                            when (v) {
                                CoverStyle.DECK -> {
                                    drawRoundRect(accent.copy(alpha = 0.35f), Offset(-u * 9, u * 5), Size(u * 11, u * 9), CornerRadius(u))
                                    drawRoundRect(accent.copy(alpha = 0.35f), Offset(u * 18, u * 5), Size(u * 11, u * 9), CornerRadius(u))
                                    drawRoundRect(accent, Offset(u * 4, u * 3), Size(u * 12, u * 12), CornerRadius(u * 1.4f))
                                }
                                CoverStyle.FULL -> drawRect(Brush.verticalGradient(listOf(accent, accent, Color.Transparent), endY = u * 16), size = Size(size.width, u * 16))
                                CoverStyle.VINYL -> {
                                    drawCircle(Color(0xFF0B0B0D), u * 6.4f, Offset(u * 10, u * 9))
                                    drawCircle(accent, u * 3.6f, Offset(u * 10, u * 9))
                                    drawCircle(Color(0xFF0B0B0D), u * 0.5f, Offset(u * 10, u * 9))
                                }
                            }
                            drawRoundRect(ink.copy(alpha = 0.8f), Offset(u * 4, u * 18), Size(u * 8, u), CornerRadius(u))
                        }
                    }
                }
            }
        }
        Group("Progress line") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.bleed().horizontalScroll(rememberScrollState()).padding(horizontal = INSET.dp)) {
                listOf(ScrubStyle.WAVE to "Wave", ScrubStyle.LINE to "Line", ScrubStyle.BARS to "Bars").forEach { (v, label) ->
                    Picture(label, p.scrub == v, { set { it.copy(scrub = v) } }) {
                        Canvas(Modifier.fillMaxSize().background(ground)) {
                            val mid = size.height / 2
                            val from = size.width * 0.12f
                            val to = size.width * 0.88f
                            val at = size.width * 0.55f
                            val w = 3.dp.toPx()
                            if (v == ScrubStyle.BARS) {
                                repeat(11) { i ->
                                    val x = from + (to - from) * i / 10f
                                    val h = size.height * (0.12f + 0.16f * abs(sin(i * 1.7)).toFloat())
                                    drawLine(if (x <= at) accent else ink.copy(alpha = 0.25f), Offset(x, mid - h), Offset(x, mid + h), w, StrokeCap.Round)
                                }
                            } else {
                                drawLine(ink.copy(alpha = 0.25f), Offset(at, mid), Offset(to, mid), w, StrokeCap.Round)
                                if (v == ScrubStyle.LINE) drawLine(accent, Offset(from, mid), Offset(at, mid), w, StrokeCap.Round)
                                else {
                                    val path = Path().apply {
                                        moveTo(from, mid)
                                        var x = from
                                        while (x < at) { lineTo(x, mid + 4.dp.toPx() * sin((x - from) / (at - from) * 4 * PI).toFloat()); x += 2f }
                                        lineTo(at, mid)
                                    }
                                    drawPath(path, accent, style = Stroke(w, cap = StrokeCap.Round))
                                }
                                drawCircle(ink, 5.dp.toPx(), Offset(at, mid))
                            }
                        }
                    }
                }
            }
        }
        Group("Double-tap to jump", "Double-tap the left or right of the cover. The middle likes the song.") {
            Segments(listOf(5 to "5 s", 10 to "10 s", 15 to "15 s", 30 to "30 s"), p.seekStep) { v -> set { it.copy(seekStep = v) } }
        }
        Group("Lyrics size") {
            Segments(listOf(LyricSize.SMALL to "Small", LyricSize.MEDIUM to "Medium", LyricSize.LARGE to "Large"), p.lyricSize) { v -> set { it.copy(lyricSize = v) } }
        }
        Panel(Modifier.padding(top = 26.dp)) {
            SwitchRow("Lyrics in Latin letters", "Spell out lyrics written in other scripts", p.lyricsInLatin) { v -> set { it.copy(lyricsInLatin = v) } }
            Hair()
            SwitchRow("Volume slider", "Under the play buttons, where there's room", p.volumeBar) { v -> set { it.copy(volumeBar = v) } }
            Hair()
            SwitchRow("Keep the screen on", "While music plays on the player screen", p.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
        }
        ResetButton {
            val d = Prefs()
            it.copy(cover = d.cover, scrub = d.scrub, seekStep = d.seekStep, lyricSize = d.lyricSize, lyricsInLatin = d.lyricsInLatin, keepScreenOn = d.keepScreenOn, volumeBar = d.volumeBar)
        }
    }
}

// ----- home and gestures -----

@Composable
private fun Browsing() {
    val p = LocalPrefs.current
    val swipes = listOf(SwipeAction.PLAY_NEXT to "Next", SwipeAction.ADD_TO_QUEUE to "Queue", SwipeAction.FAVORITE to "Like", SwipeAction.DOWNLOAD to "Save", SwipeAction.NONE to "Off")
    Column {
        Group("Open Humset Music on") {
            Segments(listOf(StartTab.HOME to "Home", StartTab.LIBRARY to "Library", StartTab.SEARCH to "Search"), p.startTab) { v -> set { it.copy(startTab = v) } }
        }
        Panel(Modifier.padding(top = 26.dp)) {
            SwitchRow("Moods on Home", "Chill, Focus, Workout and the rest", p.showMoods) { v -> set { it.copy(showMoods = v) } }
            Hair()
            SwitchRow("Recent songs on Home", "The last ones you played, ready to play again", p.showRecent) { v -> set { it.copy(showRecent = v) } }
        }
        Group("Swipe a song right") { Segments(swipes, p.swipeRight) { v -> set { it.copy(swipeRight = v) } } }
        Group("Swipe a song left") { Segments(swipes, p.swipeLeft) { v -> set { it.copy(swipeLeft = v) } } }
        Spacer(Modifier.height(8.dp))
        ResetButton {
            val d = Prefs()
            it.copy(startTab = d.startTab, showMoods = d.showMoods, showRecent = d.showRecent, swipeRight = d.swipeRight, swipeLeft = d.swipeLeft)
        }
    }
}

// ----- playback and storage -----

@Composable
private fun Playback() {
    val app = App.instance
    val p = LocalPrefs.current
    val scope = rememberCoroutineScope()
    val helper by app.helper.collectAsState()
    val helperBusy by app.helperBusy.collectAsState()
    var used by remember { mutableLongStateOf(-1L) }
    var looked by remember { mutableIntStateOf(0) }
    LaunchedEffect(looked) { used = withContext(Dispatchers.IO) { app.audio.size() } }
    val qualities = listOf(Quality.HIGH to "High", Quality.SAVER to "Data saver")
    Column {
        Group("Quality on Wi-Fi", "Applies from the next song.") { Segments(qualities, p.wifiQuality) { v -> set { it.copy(wifiQuality = v) } } }
        Group("Quality on mobile data", "Data saver uses well under half the data.") { Segments(qualities, p.mobileQuality) { v -> set { it.copy(mobileQuality = v) } } }
        Panel(Modifier.padding(top = 26.dp)) {
            SwitchRow("Autoplay", "Keep going with similar songs when the queue ends", p.autoplay) { v -> set { it.copy(autoplay = v) } }
            Hair()
            SwitchRow("Pause when headphones disconnect", null, p.pauseOnUnplug) { v -> set { it.copy(pauseOnUnplug = v) } }
            Hair()
            SwitchRow("Make way for other sound", "Calls and other apps pause the music; directions only lower it", p.focus == Focus.PAUSE) { v -> set { it.copy(focus = if (v) Focus.PAUSE else Focus.IGNORE) } }
            Hair()
            SwitchRow("Stop when swiped away", "Closing Humset Music from recent apps stops the music", p.stopOnSwipe) { v -> set { it.copy(stopOnSwipe = v) } }
        }
        Group(
            "Songs kept on this phone",
            "Songs you finish stay here, so playing them again uses no data. The oldest go first." +
                if (used >= 0) " Using ${used / 1_000_000} MB now." else "",
        ) {
            Segments(listOf(256 to "256 MB", 512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB", 4096 to "4 GB"), p.cacheMb) { v ->
                set { it.copy(cacheMb = v) }
                app.say("The new limit starts the next time Humset Music opens.")
            }
            Spacer(Modifier.height(12.dp))
            GhostPill("Clear saved songs") {
                scope.launch {
                    withContext(Dispatchers.IO) { app.audio.clear(app.player.state.value.current?.track?.id) }
                    looked++
                    app.say("Saved songs cleared.")
                }
            }
        }
        Group("Playback helper", "yt-dlp " + (helper?.ytdlpVersion ?: "is being installed") + ". It finds the audio for each song and updates itself daily.") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GhostPill("Check for update", icon = Icons.Rounded.SystemUpdateAlt) { app.scope.launch { app.checkHelpers(force = true) } }
                if (helperBusy) Bars(true, LocalTint.current.accent)
            }
        }
    }
}

// ----- downloads -----

@Composable
private fun DownloadSettings() {
    val app = App.instance
    val nav = LocalNav.current
    val p = LocalPrefs.current
    val saved by app.downloads.saved.collectAsState()
    var clearing by remember { mutableStateOf(false) }
    Column {
        Panel(Modifier.padding(top = 8.dp)) {
            SwitchRow("Download on Wi-Fi only", "Songs wait until there is Wi-Fi", p.downloadOnWifi) { v -> set { it.copy(downloadOnWifi = v) } }
            Hair()
            SwitchRow("Download liked songs", "Every song you like, ready to play offline", p.downloadLiked) { v ->
                set { it.copy(downloadLiked = v) }
                if (v) app.likes.downloadAll()
            }
        }
        Group("Download quality", "High is about 1 MB a minute, Data saver well under half. Applies to the next downloads.") {
            Segments(listOf(Quality.HIGH to "High", Quality.SAVER to "Data saver"), p.downloadQuality) { v -> set { it.copy(downloadQuality = v) } }
        }
        Group("On this phone", if (saved.isEmpty()) "No downloads yet." else "${songs(saved.size)}, ${size(saved.values.sumOf { it.bytes })}. Downloads stay until you remove them.") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostPill("Show them") { nav.push(Screen.Downloads) }
                if (saved.isNotEmpty()) GhostPill("Remove all") { clearing = true }
            }
        }
        Group("For other apps", "“Save to phone's music” on a song, album or playlist puts ordinary files with covers in Music › Humset Music, where any music player or file app finds them.") {}
    }
    if (clearing) ClearDownloads { clearing = false }
}

// ----- history and backup -----

private class Backup(val made: Long, val settings: JSONObject, val playlists: JSONArray)

@Composable
private fun DataSettings() {
    val app = App.instance
    val p = LocalPrefs.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<Backup?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = runCatching {
                val o = JSONObject().put("app", "Humset Music").put("format", 1).put("made", System.currentTimeMillis())
                    .put("settings", app.settings.export()).put("playlists", app.playlists.export())
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)!!.use { it.write(o.toString(2).toByteArray()) } }
            }.isSuccess
            app.say(if (ok) "Backup saved." else "The backup couldn't be saved there.")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            found = runCatching {
                val o = JSONObject(withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } })
                require(o.optString("app") == "Humset Music")
                Backup(o.optLong("made"), o.getJSONObject("settings"), o.getJSONArray("playlists"))
            }.getOrNull()
            if (found == null) app.say("That file isn't a Humset Music backup.")
        }
    }
    Column {
        Panel(Modifier.padding(top = 8.dp)) {
            SwitchRow("Keep listening history", "Songs you play show up in Recently played", p.keepHistory) { v -> set { it.copy(keepHistory = v) } }
        }
        Group("Searches", "The searches you made recently, shown when you start typing.") {
            GhostPill("Clear search history") { app.client.core.clearSearches(); app.say("Search history cleared.") }
        }
        Group("Backup", "Your settings and the playlists made on this phone, in one file you can keep anywhere and bring back on this or another phone.") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryPill("Back up") { save.launch("Humset Music backup ${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.json") }
                GhostPill("Restore") { open.launch(arrayOf("application/json", "application/octet-stream", "*/*")) }
            }
        }
    }
    found?.let { b ->
        Sheet({ found = null }) { hide ->
            SheetTitle(
                "Restore this backup?",
                "From ${java.text.DateFormat.getDateInstance().format(java.util.Date(b.made))}: settings and ${b.playlists.length()} playlist${if (b.playlists.length() == 1) "" else "s"}. They replace what is here now.",
            )
            SheetRow(Icons.Outlined.History, "Restore") {
                app.settings.import(b.settings)
                app.playlists.replace(b.playlists)
                app.say("Backup restored.")
                hide()
            }
        }
    }
}

// ----- updates -----

@Composable
private fun UpdateSettings() {
    val app = App.instance
    val p = LocalPrefs.current
    val update by app.updates.now.collectAsState()
    val token by app.updates.token.collectAsState()
    val needsToken by app.updates.needsToken.collectAsState()
    val repository = app.updates.repository
    if (repository == null) {
        Group("Humset Music ${app.updates.version}", "This build has no release repository configured.") {}
        return
    }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(token) { if (update is Update.Idle) app.updates.check() }
    Column {
        Panel(Modifier.padding(top = 8.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Humset Music ${app.updates.version}", style = sans(17, FontWeight.SemiBold))
                val line = when (val u = update) {
                    Update.Idle, Update.Checking -> "Looking for a new version…"
                    Update.Current -> "This is the newest version."
                    is Update.Found -> "Version ${u.release.version} is ready to install."
                    is Update.Fetching -> "Downloading ${u.release.version}… ${(u.done * 100).roundToInt()}%"
                    is Update.Installing -> "Waiting for Android to install ${u.release.version}."
                    is Update.Failed -> u.reason
                }
                Text(line, style = sans(14, color = if (update is Update.Failed) Warn else Ink2))
                (update as? Update.Fetching)?.let { u ->
                    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(veil(0.14f))) {
                        Box(Modifier.fillMaxWidth(u.done.coerceIn(0f, 1f)).height(4.dp).background(LocalTint.current.accent, CircleShape))
                    }
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val release = when (val u = update) { is Update.Found -> u.release; is Update.Failed -> u.release; else -> null }
                    if (release != null) PrimaryPill("Update to ${release.version}") { app.updates.get(release) }
                    if (update !is Update.Fetching && update !is Update.Installing) GhostPill("Check again") { app.scope.launch { app.updates.check() } }
                    if (update is Update.Checking) Bars(true, LocalTint.current.accent)
                }
            }
        }
        (update as? Update.Found)?.release?.notes?.takeIf { it.isNotBlank() }?.let { notes ->
            Group("What's new") { Text(notes.trim(), style = sans(14, color = Ink2)) }
        }
        Panel(Modifier.padding(top = 26.dp)) {
            SwitchRow("Check automatically", "Once a day; you choose when to install", p.checkUpdates) { v -> set { it.copy(checkUpdates = v) } }
            if (token != null || needsToken) {
                Hair()
                Door(Icons.Outlined.Key, "Access token", 0xFF6E7480, if (token == null) "Not added" else "Added") { asking = true }
            }
        }
        if (token != null) {
            Row(Modifier.padding(start = INSET.dp, top = 12.dp)) { GhostPill("Remove token") { app.updates.setToken(null); app.say("Token removed from this phone.") } }
        }
        Text(
            "New versions come from Humset Music's releases on GitHub ($repository). Before installing, Humset Music checks that the download is signed like this copy, and Android asks you to confirm.",
            style = sans(13, color = Ink3), modifier = Modifier.padding(INSET.dp),
        )
    }
    if (asking) {
        NameSheet(
            "Access token", "", if (token == null) "Add" else "Replace", { asking = false },
            hint = "github_pat_…", secret = true,
            about = "Only for a private repository: a GitHub fine-grained token with read-only access to the contents of $repository. It stays on this phone and is never part of a backup.",
        ) { app.updates.setToken(it) }
    }
}

/** What Settings lies on: the theme's color, lit softly from two corners, for the glass to show. */
@Composable
fun SettingsLight() {
    val p = LocalPalette.current
    val accent = LocalTint.current.accent
    val other = remember(accent) {
        val h = FloatArray(3).also { android.graphics.Color.colorToHSV(accent.toArgb(), it) }
        Color.hsv((h[0] + 38f) % 360f, h[1].coerceAtMost(0.7f), h[2])
    }
    Canvas(Modifier.fillMaxSize()) {
        drawRect(p.ground)
        val a = if (p.dark) 0.2f else 0.16f
        val r1 = size.width * 1.05f
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = a), Color.Transparent), Offset(size.width * 0.05f, size.height * 0.04f), r1), r1, Offset(size.width * 0.05f, size.height * 0.04f))
        val r2 = size.width * 0.95f
        drawCircle(Brush.radialGradient(listOf(other.copy(alpha = a * 0.75f), Color.Transparent), Offset(size.width, size.height * 0.5f), r2), r2, Offset(size.width, size.height * 0.5f))
        val r3 = size.width * 0.8f
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = a * 0.5f), Color.Transparent), Offset(0f, size.height * 0.95f), r3), r3, Offset(0f, size.height * 0.95f))
    }
}

// ----- sound -----

/** Equalizer, speed and fades. Used by Settings and by the player's Sound sheet. */
@Composable
fun SoundControls() {
    val p = LocalPrefs.current
    val app = App.instance
    Column {
        Panel { SwitchRow("Equalizer", if (app.player.effects.available) null else "This phone doesn't offer one", p.eqOn) { v -> set { it.copy(eqOn = v) } } }
        Column(Modifier.padding(top = 14.dp).graphicsLayer { alpha = if (p.eqOn) 1f else 0.75f }) {
            EqCurve(p.eq) { v -> set { it.copy(eq = v, eqOn = true) } }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = INSET.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EQ_PRESETS.forEach { (name, gains) -> Chip(name, p.eqOn && p.eq == gains) { set { it.copy(eq = gains, eqOn = true) } } }
            }
            Panel {
                SliderRow("Extra bass", p.bass, 0f..1f, { if (it < 0.01f) "Off" else "${(it * 100).roundToInt()}%" }, reset = 0f) { p, v -> p.copy(bass = v, eqOn = true) }
                Hair()
                SliderRow("Louder", p.boost, 0f..10f, { if (it < 0.1f) "Off" else "+${it.roundToInt()} dB" }, reset = 0f) { p, v -> p.copy(boost = v, eqOn = true) }
            }
        }
        Panel(Modifier.padding(top = 18.dp)) {
            SliderRow("Speed", p.speed, 0.5f..2f, { "%.2f×".format(it) }, step = 0.05f, reset = 1f) { p, v -> p.copy(speed = v) }
            Hair()
            SliderRow("Pitch", p.pitch, 0.5f..2f, { "%.2f×".format(it) }, step = 0.05f, reset = 1f) { p, v -> p.copy(pitch = v) }
            Hair()
            SliderRow("Fade between songs", p.fadeSecs.toFloat(), 0f..12f, { if (it < 1f) "Off" else "${it.roundToInt()} s" }, step = 1f, reset = 0f) { p, v -> p.copy(fadeSecs = v.roundToInt()) }
            Hair()
            SwitchRow("Skip silence", "Jump over quiet gaps inside songs", p.skipSilence) { v -> set { it.copy(skipSilence = v) } }
        }
        ResetButton {
            val d = Prefs()
            it.copy(eqOn = d.eqOn, eq = d.eq, bass = d.bass, boost = d.boost, speed = d.speed, pitch = d.pitch, fadeSecs = d.fadeSecs, skipSilence = d.skipSilence)
        }
    }
}

/** Five handles on one curve. Drag a handle up or down. */
@Composable
private fun EqCurve(gains: List<Float>, change: (List<Float>) -> Unit) {
    val accent = LocalTint.current.accent
    val ink = Ink1
    val set by rememberUpdatedState(change)
    // While a finger is on a handle, the curve and the sound follow; the setting is saved on letting go.
    var live by remember { mutableStateOf<List<Float>?>(null) }
    val shown = live ?: gains
    val now by rememberUpdatedState(shown)
    Box(Modifier.padding(horizontal = INSET.dp).fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(150.dp)) {
            val col = size.width / shown.size
            fun at(i: Int) = Offset(col * (i + 0.5f), size.height / 2 - shown[i] / 12f * (size.height / 2 - 14.dp.toPx()))
            drawLine(ink.copy(alpha = 0.14f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            shown.indices.forEach { drawLine(ink.copy(alpha = 0.08f), Offset(at(it).x, 0f), Offset(at(it).x, size.height), 1.dp.toPx()) }
            val curve = Path().apply {
                moveTo(0f, at(0).y)
                lineTo(at(0).x, at(0).y)
                for (i in 1..shown.lastIndex) {
                    val a = at(i - 1)
                    val b = at(i)
                    cubicTo(a.x + col / 2, a.y, b.x - col / 2, b.y, b.x, b.y)
                }
                lineTo(size.width, at(shown.lastIndex).y)
            }
            val fill = Path().apply { addPath(curve); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
            drawPath(fill, Brush.verticalGradient(listOf(accent.copy(alpha = 0.28f), Color.Transparent)))
            drawPath(curve, accent, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            shown.indices.forEach { drawCircle(Color.White, 8.dp.toPx(), at(it)) }
        }
        Row(Modifier.fillMaxWidth().height(150.dp)) {
            EQ_FREQS.forEachIndexed { i, hz ->
                var from by remember { mutableFloatStateOf(0f) }
                fun next(v: Float) = now.toMutableList().also { it[i] = (v.coerceIn(-12f, 12f) * 2).roundToInt() / 2f }
                fun put(v: Float) = set(next(v))
                fun slide(v: Float) {
                    val n = next(v)
                    live = n
                    App.instance.settings.preview { it.copy(eq = n, eqOn = true) }
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .semantics {
                            contentDescription = label(hz)
                            stateDescription = "%+.1f dB".format(shown[i])
                            progressBarRangeInfo = ProgressBarRangeInfo(shown[i], -12f..12f)
                            setProgress { put(it); true }
                        }
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragStart = { from = now[i] },
                                onDragEnd = { live?.let(set); live = null },
                                onDragCancel = { live?.let(set); live = null },
                            ) { c, dy ->
                                c.consume()
                                from = (from - dy / size.height * 26f).coerceIn(-12f, 12f)
                                slide(from)
                            }
                        },
                )
            }
        }
    }
    Row(Modifier.padding(horizontal = INSET.dp)) {
        EQ_FREQS.forEachIndexed { i, hz ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label(hz), style = sans(13, FontWeight.Medium, Ink2), textAlign = TextAlign.Center, maxLines = 1)
                Text("%+.0f".format(shown[i]).let { if (it == "+0" || it == "-0") "0" else it }, style = sans(13, FontWeight.SemiBold, if (shown[i] != 0f) accent else Ink3))
            }
        }
    }
}

private fun label(hz: Int) = if (hz >= 1000) "%.1f kHz".format(hz / 1000f).replace(".0", "") else "$hz Hz"
