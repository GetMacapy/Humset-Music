package local.humset.ui

import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import local.humset.StartTab
import uniffi.humset_core.Page
import uniffi.humset_core.PageId

enum class SettingsPage { ROOT, APPEARANCE, PLAYER, BROWSING, PLAYBACK, SOUND, MAC, ACCOUNT, DOWNLOADS, DATA, UPDATES }

sealed class Screen {
    data class Root(val tab: StartTab) : Screen()
    data class Settings(val page: SettingsPage) : Screen()
    data class Detail(val id: PageId) : Screen()
    /** A playlist kept on this phone. */
    data class Local(val id: String) : Screen()
    /** Everything downloaded. */
    data object Downloads : Screen()
    /** Songs liked here that YouTube hasn't heard about yet, for when there is no sign-in. */
    data object Liked : Screen()
    /** A downloaded album or playlist, by its key among the downloads. */
    data class Kept(val key: String) : Screen()
}

/** A page's title and button for the top of the screen, drawn by the shell so its glass can see the page. */
class Bar(val title: String?, val shown: Boolean, val trailing: @Composable () -> Unit)

/** One visit to a screen. The id keeps its scroll position apart from other visits'. */
class Entry(val id: Int, val screen: Screen)

/** How the last move went, for the way pages come in: deeper, back out, or across to another tab. */
enum class Move { DEEPER, BACK, ACROSS }

/**
 * Three layers, each with its own place: the tabs with the pages opened in them, the player over
 * those, and Settings over everything. A tab always opens on its main page, and Settings never
 * belongs to a tab, so closing it shows exactly what was there before.
 */
class Nav(private val start: StartTab) {
    private var ids = 0
    private val trails: Map<StartTab, SnapshotStateList<Entry>> =
        StartTab.entries.associateWith { mutableStateListOf(Entry(ids++, Screen.Root(it))) }

    var tab by mutableStateOf(start)
        private set
    var nowPlaying by mutableStateOf(false)
    /** The settings pages open now, the one in view last. Empty when Settings is closed. */
    val settings = mutableStateListOf<Entry>()
    /** Goes up when the tab you're on is tapped again at its main page: scroll to the top. */
    var toTop by mutableIntStateOf(0)
        private set
    var move = Move.ACROSS
        private set
    /** Told about screens left for good, so their saved scroll positions can go. */
    var onGone: (Int) -> Unit = {}

    val bars = mutableStateMapOf<Int, Bar>()

    /** Mood tile colors by params, so a mood's page can wear its color. */
    val moodColors = HashMap<String, Color>()
    /** Pages seen lately, shown at once when you come back to them. */
    val pages = LruCache<PageId, Page>(40)

    private val trail: SnapshotStateList<Entry> get() = trails.getValue(tab)
    val top: Entry get() = trail.last()
    val deep: Boolean get() = trail.size > 1
    /** The page the top one lies on. */
    val below: Entry? get() = trail.getOrNull(trail.size - 2)
    val canGoBack: Boolean get() = settings.isNotEmpty() || nowPlaying || deep || tab != start

    fun open(id: PageId) = push(Screen.Detail(id))

    /** Open a page in the tab you're on. */
    fun push(s: Screen) {
        nowPlaying = false
        while (settings.isNotEmpty()) leave(settings)
        if (top.screen == s) return
        move = Move.DEEPER
        trail.add(Entry(ids++, s))
    }

    /** Open Settings over whatever is showing, or go to another page of it. */
    fun openSettings(page: SettingsPage = SettingsPage.ROOT) {
        val s = Screen.Settings(page)
        if (settings.lastOrNull()?.screen == s) return
        move = Move.DEEPER
        settings.add(Entry(ids++, s))
    }

    private fun leave(from: SnapshotStateList<Entry>) {
        val id = from.removeAt(from.lastIndex).id
        bars.remove(id)
        onGone(id)
    }

    fun select(to: StartTab) {
        nowPlaying = false
        when {
            to != tab -> goTo(to)
            deep -> { move = Move.BACK; while (deep) leave(trail) }
            else -> toTop++
        }
    }

    private fun goTo(to: StartTab) {
        move = Move.ACROSS
        tab = to
        while (deep) leave(trail)
    }

    /** One step back: a settings page, the player, a page, then the first tab. */
    fun back() {
        when {
            settings.isNotEmpty() -> { move = Move.BACK; leave(settings) }
            nowPlaying -> nowPlaying = false
            deep -> { move = Move.BACK; leave(trail) }
            tab != start -> goTo(start)
        }
    }
}

/** The visit this content belongs to. */
val LocalEntry = staticCompositionLocalOf { -1 }
val LocalNav = staticCompositionLocalOf<Nav> { error("no navigation") }
