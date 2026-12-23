package local.humset.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import local.humset.App
import local.humset.SignInActivity
import local.humset.Who
import uniffi.humset_core.PageId

/** The person's photo, their initial, or a plain figure when nobody is signed in. */
@Composable
fun Avatar(who: Who?, size: Dp) {
    when {
        who?.photo != null -> Artwork(who.photo, size, circle = true, icon = Icons.Rounded.Person)
        else -> Box(Modifier.size(size).background(if (who == null) veil(0.14f) else LocalTint.current.accent, CircleShape), contentAlignment = Alignment.Center) {
            val initial = who?.name?.firstOrNull { it.isLetterOrDigit() }
            if (initial != null) Text(initial.uppercase(), style = sans((size.value * 0.42f).toInt(), FontWeight.SemiBold, LocalTint.current.onAccent))
            else Icon(Icons.Rounded.Person, null, tint = if (who == null) Ink2 else LocalTint.current.onAccent, modifier = Modifier.size(size * 0.58f))
        }
    }
}

/** Signing in on this phone, or through the Mac, and what it's used for. */
@Composable
fun AccountSettings() {
    val app = App.instance
    val nav = LocalNav.current
    val context = LocalContext.current
    val who by app.account.who.collectAsState()
    val status by app.sync.status.collectAsState()
    var leaving by remember { mutableStateOf(false) }
    val signIn = { context.startActivity(Intent(context, SignInActivity::class.java)) }
    val w = who
    Column(Modifier.fillMaxWidth().padding(horizontal = INSET.dp).padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(w, 88.dp)
        Spacer(Modifier.height(16.dp))
        Text(if (w == null) "YouTube Music account" else w.name ?: "Signed in", style = display(22), textAlign = TextAlign.Center)
        val line = when {
            w == null -> "Sign in to see your liked songs, playlists and albums here."
            w.expired -> "The sign-in has run out. Sign in again to see your library."
            w.own -> listOfNotNull(w.handle, "Signed in on this phone").joinToString("  ·  ")
            else -> listOfNotNull(w.handle, "Shared by your Mac").joinToString("  ·  ")
        }
        Text(line, style = sans(15, color = if (w?.expired == true) Warn else Ink2), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(20.dp))
        when {
            w == null || w.expired -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryPill("Sign in with Google") { signIn() }
                if (w?.own == true) GhostPill("Sign out") { leaving = true }
            }
            w.own -> GhostPill("Sign out") { leaving = true }
            else -> GhostPill("Use another account") { signIn() }
        }
    }
    if (w != null && !w.expired) {
        Panel(Modifier.padding(top = 26.dp)) {
            Door(Icons.Outlined.ThumbUp, "Liked songs", 0xFFEC4A78) { nav.open(PageId.LikedSongs) }
            Hair(60)
            Door(Icons.AutoMirrored.Rounded.QueueMusic, "Playlists", 0xFF3F7BF2) { nav.open(PageId.LibraryPlaylists) }
            Hair(60)
            Door(Icons.Outlined.Album, "Albums", 0xFF8B5CF0) { nav.open(PageId.LibraryAlbums) }
        }
    } else if (w == null) {
        Panel(Modifier.padding(top = 26.dp)) {
            Door(Icons.Rounded.Laptop, "Use your Mac's sign-in", 0xFF6E7480, if (status.paired) null else "Not paired") { nav.openSettings(SettingsPage.MAC) }
        }
        Text(
            if (status.paired) "On your Mac, open Humset Music › Settings › Phone and turn on “Share my YouTube sign-in”. It arrives at the next sync."
            else "If Google won't let you sign in here, pair with your Mac and share its sign-in instead.",
            style = sans(13, color = Ink3), modifier = Modifier.padding(horizontal = INSET.dp, vertical = 10.dp),
        )
    }
    Text(
        "You sign in on Google's own page, and the sign-in is kept encrypted on this phone. It's used for your library and for likes. Songs are always played without your account, so listening here doesn't change your YouTube history.",
        style = sans(13, color = Ink3), modifier = Modifier.padding(horizontal = INSET.dp, vertical = 14.dp),
    )
    if (leaving) {
        Sheet({ leaving = false }) { hide ->
            SheetTitle("Sign out?", "Your liked songs and YouTube playlists leave this phone. Downloads and playlists made here stay.")
            SheetRow(Icons.Rounded.Person, "Sign out", tint = Warn) { app.account.signOut(); app.say("Signed out."); hide() }
        }
    }
}
