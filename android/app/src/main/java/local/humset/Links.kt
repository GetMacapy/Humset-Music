package local.humset

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.launch
import uniffi.humset_core.PageId

fun App.openInYouTubeMusic(trackId: String) {
    val url = Uri.Builder().scheme("https").authority("music.youtube.com").appendPath("watch")
        .appendQueryParameter("v", trackId).build()
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { say("Couldn't open YouTube Music.") }
}

/** What a YouTube or YouTube Music link points at. */
sealed class Link {
    data class To(val page: PageId) : Link()
    data class Song(val id: String) : Link()

    companion object {
        private val URL = Regex("https?://\\S+")
        private val HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
        private val ID = Regex("[\\w-]{2,64}")

        /** Reads a link, or the text an app shares around one. Null when there's nothing to open here. */
        fun read(text: String): Link? {
            val u = Uri.parse((URL.find(text)?.value ?: text.trim().let { if (it.contains("youtu")) "https://$it" else return null }).trimEnd('.', ',', ')'))
            val host = u.host?.lowercase() ?: return null
            if (host !in HOSTS) return null
            fun ok(s: String?) = s?.takeIf { ID.matches(it) }
            val parts = u.pathSegments
            val list = ok(u.getQueryParameter("list"))
            val video = ok(if (host == "youtu.be") parts.firstOrNull() else u.getQueryParameter("v") ?: parts.getOrNull(1)?.takeIf { parts[0] in setOf("shorts", "live") })
            return when {
                list == "LM" -> To(PageId.LikedSongs)
                // Lists that begin RD are made up on the spot from a song; its radio is the same thing.
                list != null && !(list.startsWith("RD") && !list.startsWith("RDCLAK")) -> To(PageId.Playlist(list))
                video != null -> Song(video)
                parts.firstOrNull() == "browse" -> ok(parts.getOrNull(1))?.let { b ->
                    when {
                        b.startsWith("MPRE") -> To(PageId.Album(b))
                        b.startsWith("VL") -> To(PageId.Playlist(b.drop(2)))
                        b.startsWith("UC") -> To(PageId.Artist(b))
                        else -> null
                    }
                }
                parts.firstOrNull() == "channel" -> ok(parts.getOrNull(1))?.let { To(PageId.Artist(it)) }
                else -> null
            }
        }
    }
}

/** Open a link shared to Humset Music: a page for albums, artists and playlists, or the song itself. */
fun App.openLink(text: String) {
    when (val l = Link.read(text)) {
        null -> say("That isn't a YouTube Music link.")
        is Link.To -> nav.open(l.page)
        is Link.Song -> scope.launch {
            try {
                val songs = client.call { client.core.radio(it, l.id) }
                player.play(songs)
                nav.nowPlaying = true
            } catch (e: Throwable) {
                if (!e.isCancel) say("Couldn't open the song: ${e.friendly()}")
            }
        }
    }
}
