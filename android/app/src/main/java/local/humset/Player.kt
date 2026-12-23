package local.humset

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import android.media.AudioManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.humset_core.CoreException
import uniffi.humset_core.QueueAction
import uniffi.humset_core.QueueEntry
import uniffi.humset_core.QueueSnapshot
import uniffi.humset_core.RepeatMode
import uniffi.humset_core.Track

sealed class Status {
    data object Idle : Status()
    data object Loading : Status()
    data object Playing : Status()
    data object Paused : Status()
    data object Buffering : Status()
    data class Failed(val reason: String, val verification: Boolean = false) : Status()

    val isActive: Boolean get() = this == Playing || this == Buffering || this == Loading
}

/**
 * What's playing. The position is kept apart, in [PlayerController.position]: it changes
 * several times a second, and only the progress line should redraw for it.
 */
data class PlayerState(
    val status: Status = Status.Idle,
    val queue: QueueSnapshot,
    val current: QueueEntry? = null,
    val duration: Double = 0.0,
    val unavailable: Set<String> = emptySet(),
)

/**
 * Plays the queue that Rust owns, with ExoPlayer. As on the Mac, every start gets a load
 * token so a slow lookup for an earlier song can never take over, the next song is
 * loaded ahead for gapless play, and a refused link is looked up again once.
 */
@OptIn(UnstableApi::class)
class PlayerController(private val app: App, private val client: CoreClient) {
    private val core get() = client.core
    val state: MutableStateFlow<PlayerState>
    /** Seconds into the current song. */
    val position: MutableStateFlow<Double>
    private val prefs get() = app.settings.now

    val effects: SoundEffects
    val exo: ExoPlayer
    /** What the lock screen and notification drive: next and previous go through the queue. */
    val sessionPlayer: Player

    private var token = 0L
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var watchdog: Job? = null
    private var retried = false
    private var failStreak = 0
    private enum class WaitReason { NETWORK, YOUTUBE }
    private var waiting: WaitReason? = null
    private var waitJob: Job? = null
    private var waitStep = 0
    private var resumeAt = 0.0
    private var radioJob: Job? = null
    private var nextJob: Job? = null
    private var tickJob: Job? = null
    /** Falls from 1 to 0 as the sleep timer fades the music out. */
    private var sleepGain = 1f
    /** Goes up when the position jumps, so the Mac can be told where it is now. */
    val jumps = MutableStateFlow(0)
    /** [position] is refreshed four times a second; this is to the moment. */
    val positionNow: Double get() = if (exo.mediaItemCount > 0 && state.value.status != Status.Loading) exo.currentPosition / 1000.0 else position.value

    /** Something has played since the app started, so "pick up where you left off" is over. */
    val touched = MutableStateFlow(false)
    /** When the song being loaded was asked for, for the log. */
    private var startedAt = 0L

    /** Sleep timer: when to stop (epoch ms), or END_OF_SONG, or null when off. */
    val sleep = MutableStateFlow<Long?>(null)
    private var sleepJob: Job? = null

    init {
        val session = app.getSystemService(AudioManager::class.java).generateAudioSessionId()
        effects = SoundEffects(session)
        exo = ExoPlayer.Builder(app)
            .setMediaSourceFactory(DefaultMediaSourceFactory(app.audio.sources).setLoadErrorHandlingPolicy(LoadErrors()))
            // Audio is small: start after half a second of it, then load well ahead.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(60_000, 240_000, 500, 1_200).build())
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(prefs.pauseOnUnplug)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exo.audioSessionId = session
        sessionPlayer = object : ForwardingPlayer(exo) {
            override fun play() = resume()
            override fun pause() = this@PlayerController.pause()
            override fun seekToNext() = next()
            override fun seekToNextMediaItem() = next()
            override fun seekToPrevious() = previous()
            override fun seekToPreviousMediaItem() = previous()
            override fun hasNextMediaItem() = true
            override fun hasPreviousMediaItem() = true
            override fun isCommandAvailable(command: Int) = command in extra || super.isCommandAvailable(command)
            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon().addAll(*extra.toIntArray()).build()
        }

        val snap = core.queue()
        val cur = snap.current?.toInt()?.let { snap.entries.getOrNull(it) }
        val at = if (cur != null) core.handoff()?.positionSecs ?: 0.0 else 0.0
        resumeAt = at
        state = MutableStateFlow(
            PlayerState(
                queue = snap,
                current = cur,
                duration = cur?.track?.durationSecs?.toDouble() ?: 0.0,
                status = if (cur != null) Status.Paused else Status.Idle,
            ),
        )
        position = MutableStateFlow(at)
    }

    private val extra get() = EXTRA

    /** Stop after this many minutes, at the end of the current song (0), or never (null). */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        sleepGain = 1f
        applyGain()
        val wasEndOfSong = sleep.value == END_OF_SONG
        when (minutes) {
            null -> sleep.value = null
            0 -> {
                sleep.value = END_OF_SONG
                // Let the song end on its own instead of running into the preloaded next one.
                val i = exo.currentMediaItemIndex
                if (exo.mediaItemCount > i + 1) exo.removeMediaItems(i + 1, exo.mediaItemCount)
            }
            else -> {
                sleep.value = System.currentTimeMillis() + minutes * 60_000L
                sleepJob = app.scope.launch {
                    delay(minutes * 60_000L)
                    sleep.value = null
                    for (i in 40 downTo 0) {
                        sleepGain = i / 40f
                        applyGain()
                        delay(150)
                    }
                    pause()
                    sleepGain = 1f
                    applyGain()
                }
            }
        }
        if (wasEndOfSong && minutes != 0 && exo.mediaItemCount > 0) preloadNext()
    }

    /** Volume for this moment: the fade between songs, times the sleep timer's fade. */
    private fun applyGain() {
        val fade = prefs.fadeSecs
        var g = sleepGain
        if (fade > 0 && exo.mediaItemCount > 0) {
            val pos = exo.currentPosition / 1000f
            val len = exo.duration / 1000f
            if (len > fade * 3) {
                g *= minOf(1f, (len - pos) / fade, 0.05f + pos / minOf(fade, 2)).coerceIn(0f, 1f)
            }
        }
        if (kotlin.math.abs(exo.volume - g) > 0.004f) exo.volume = g
    }

    /** Put the sound settings to work, now and whenever one changes. */
    private var focus = Focus.PAUSE

    /** History is kept only while the setting allows it. */
    private fun remember(t: Track) {
        if (prefs.keepHistory) core.recordPlay(t)
    }

    private fun applyPrefs(p: Prefs) {
        val params = PlaybackParameters(p.speed, p.pitch)
        if (exo.playbackParameters != params) exo.playbackParameters = params
        if (exo.skipSilenceEnabled != p.skipSilence) exo.skipSilenceEnabled = p.skipSilence
        exo.setHandleAudioBecomingNoisy(p.pauseOnUnplug)
        if (p.focus != focus) {
            focus = p.focus
            // Without focus handling ExoPlayer neither pauses nor gets quieter for other sound.
            exo.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                p.focus != Focus.IGNORE,
            )
        }
        effects.apply(p)
        applyGain()
    }

    companion object {
        const val END_OF_SONG = -1L

        private val EXTRA = listOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_PLAY_PAUSE,
        )
    }

    // ----- ExoPlayer events -----

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val s = state.value.status
            if (isPlaying) {
                watchdog?.cancel()
                failStreak = 0
                waiting = null
                waitStep = 0
                touched.value = true
                if (startedAt > 0) Log.i("Humset", "tap to sound: ${SystemClock.elapsedRealtime() - startedAt} ms")
                startedAt = 0
                setStatus(Status.Playing)
                notePosition()
                startTicking()
                // Only now, so nothing competes with the song you're waiting for.
                extendQueue()
                preloadNext()
            } else {
                tickJob?.cancel()
                if (s == Status.Playing || s == Status.Buffering) {
                    if (exo.playbackState == Player.STATE_BUFFERING) setStatus(Status.Buffering)
                    else if (!exo.playWhenReady) setStatus(Status.Paused)
                }
            }
        }

        /** Another app took the sound, or headphones were pulled: say so instead of "playing". */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val s = state.value.status
            if (!playWhenReady && (s == Status.Playing || s == Status.Buffering)) {
                setStatus(Status.Paused)
                notePosition()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE && state.value.status == Status.Playing) setStatus(Status.Paused)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> if (state.value.status == Status.Playing) setStatus(Status.Buffering)
                Player.STATE_READY -> {
                    val d = exo.duration
                    if (d > 0) state.update { it.copy(duration = d / 1000.0) }
                }
                Player.STATE_ENDED -> ended()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || mediaItem == null) return
            // ExoPlayer moved on to the preloaded song by itself: tell the queue.
            val snap = core.queueApply(QueueAction.TrackEnded)
            val entry = snap.current?.toInt()?.let { snap.entries.getOrNull(it) }
            if (entry == null || entry.uid.toString() != mediaItem.mediaId) {
                state.update { it.copy(queue = snap) }
                entry?.let { play(it) } ?: finish()
                return
            }
            token++
            retried = false
            if (exo.currentMediaItemIndex > 0) exo.removeMediaItems(0, exo.currentMediaItemIndex)
            state.update {
                it.copy(queue = snap, current = entry, duration = entry.track.durationSecs?.toDouble() ?: 0.0)
            }
            position.value = 0.0
            remember(entry.track)
            notePosition()
            extendQueue()
            preloadNext()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (state.value.current == null) return
            Log.w("Humset", "Audio playback failed: ${error.errorCodeName}")
            // A link that was turned down needs replacing; after a network hiccup it is still good.
            val network = error.errorCode in 2000..2999 && !LoadErrors.isRefused(error)
            if (network && retried) return waitForNetwork(token)
            recover(if (network) "The stream stopped. Check your connection." else "This song couldn't be played.", refresh = !network)
        }
    }

    init {
        exo.addListener(listener)
        app.scope.launch { app.settings.sound.collect(::applyPrefs) }
    }

    private fun setStatus(s: Status) = state.update { it.copy(status = s) }

    /** Runs only while music plays: the position four times a second, and the fade between songs. */
    private fun startTicking() {
        tickJob?.cancel()
        tickJob = app.scope.launch {
            var noted = System.currentTimeMillis()
            while (true) {
                position.value = exo.currentPosition / 1000.0
                applyGain()
                val now = System.currentTimeMillis()
                if (now - noted > 5_000) {
                    noted = now
                    notePosition()
                }
                delay(if (prefs.fadeSecs > 0 && nearEdge()) 50 else 250)
            }
        }
    }

    private fun nearEdge(): Boolean {
        val f = prefs.fadeSecs + 1.0
        return position.value < f || state.value.duration - position.value < f
    }

    private fun notePosition() {
        core.notePlayback(position.value, state.value.status.isActive)
    }

    // ----- starting a song -----

    /** Where to read a song from: its download, else a complete saved copy, else a fresh link. */
    private suspend fun source(e: QueueEntry, refresh: Boolean): MediaItem {
        val t = e.track
        val want = app.quality
        val builder = MediaItem.Builder()
        val kept = if (refresh) null else app.downloads.file(t.id)
        if (kept != null) {
            builder.setUri(Uri.fromFile(kept))
        } else {
            val online = !app.offline.value
            val id = client.call { core.audioRecording(it, t, online) }
            val saved = if (refresh) null else withContext(Dispatchers.IO) {
                app.audio.complete(id, want) ?: if (!online && id != t.id) app.audio.complete(t.id, want) else null
            }
            if (saved != null) {
                builder.setUri("humset://saved/$id").setCustomCacheKey(saved)
            } else {
                app.requirePlaybackHelper()
                val otherQuality = app.resolver.qualityOf(id)?.let { it != want } ?: false
                val s = client.call { core.stream(it, id, refresh || otherQuality) }
                app.audio.noteHeaders(s.url, s.httpHeaders.associate { it.name to it.value })
                builder.setUri(s.url).setCustomCacheKey(app.audio.key(id, app.resolver.qualityOf(id) ?: want, s.url))
            }
        }
        return builder
            .setMediaId(e.uid.toString())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artistLine)
                    .setAlbumTitle(t.album?.name)
                    .setArtworkUri(sized(t.thumbnail, 544)?.let(Uri::parse))
                    .build(),
            )
            .build()
    }

    /**
     * With [since] (a moment of [SystemClock.elapsedRealtime]) the song is already playing on
     * the Mac and has moved on from [at] by the time since then; pick it up where it has got to.
     */
    fun play(entry: QueueEntry, at: Double = 0.0, refresh: Boolean = false, isRetry: Boolean = false, since: Long? = null) {
        val t = ++token
        waitJob?.cancel()
        if (!isRetry) {
            retried = false
            waiting = null
            waitStep = 0
            startedAt = SystemClock.elapsedRealtime()
        }
        loadJob?.cancel()
        preloadJob?.cancel()
        watchdog?.cancel()
        exo.stop()
        exo.clearMediaItems()
        state.update {
            it.copy(current = entry, duration = entry.track.durationSecs?.toDouble() ?: 0.0, status = Status.Loading)
        }
        position.value = at
        resumeAt = 0.0
        loadJob = app.scope.launch {
            try {
                val item = source(entry, refresh)
                if (t != token) return@launch
                if (startedAt > 0) Log.i("Humset", "tap to link: ${SystemClock.elapsedRealtime() - startedAt} ms")
                var from = at
                if (since != null) {
                    from += (SystemClock.elapsedRealtime() - since) / 1000.0
                    val len = state.value.duration
                    if (len > 2) from = minOf(from, len - 2)
                    position.value = from
                }
                exo.setMediaItem(item, (from * 1000).toLong())
                applyGain()
                exo.prepare()
                exo.play()
                armWatchdog(t)
                if (!isRetry) remember(entry.track)
                notePosition()
            } catch (e: Throwable) {
                if (t == token && !e.isCancel) failed(e, t)
            }
        }
    }

    private fun armWatchdog(t: Long) {
        watchdog?.cancel()
        watchdog = app.scope.launch {
            delay(12_000)
            // Slow but arriving is fine; give up only on a link that sends nothing.
            while (t == token && exo.totalBufferedDuration > 0 && !exo.isPlaying && state.value.status.isActive) delay(2_000)
            if (t == token && state.value.status != Status.Playing && state.value.status != Status.Paused) {
                recover("The stream didn't start.")
            }
        }
    }

    private fun preloadNext() {
        preloadJob?.cancel()
        if (sleep.value == END_OF_SONG) return
        val next = state.value.queue.next ?: return
        if (exo.mediaItemCount > exo.currentMediaItemIndex + 1) return
        val t = token
        preloadJob = app.scope.launch {
            // This song plays on for minutes: time enough to try again, so a refusal or a dropped
            // connection is over before anyone hears it.
            var item: MediaItem? = null
            while (item == null) {
                item = try {
                    source(next, false)
                } catch (e: Throwable) {
                    if (e.isCancel || e is CoreException.Unavailable) return@launch
                    delay(maxOf(core.refusedFor().toLong() + 1, 20) * 1000)
                    null
                }
                if (t != token || state.value.queue.next?.uid != next.uid) return@launch
            }
            if (t != token || state.value.queue.next?.uid != next.uid) return@launch
            if (exo.mediaItemCount == exo.currentMediaItemIndex + 1) exo.addMediaItem(item)
        }
    }

    private val canExtend: Boolean
        get() = state.value.let { prefs.autoplay && it.current != null && it.queue.next == null && it.queue.repeat == RepeatMode.OFF }

    /** The queue is about to run out: add songs like the last one, when autoplay is on. */
    private fun extendQueue(): Job? {
        if (!canExtend) return null
        radioJob?.let { if (it.isActive) return it }
        val seed = state.value.current?.track ?: return null
        return app.scope.launch {
            val more = runCatching { client.call { core.radio(it, seed.id) } }.getOrNull() ?: return@launch
            if (state.value.current?.track?.id != seed.id || !canExtend) return@launch
            val have = state.value.queue.entries.mapTo(HashSet()) { it.track.id }
            val fresh = more.filter { it.id !in have }
            if (fresh.isEmpty()) return@launch
            apply(QueueAction.Append(fresh))
            refreshPreload()
        }.also { radioJob = it }
    }

    /** The queue changed: drop a preloaded song that's no longer next. */
    private fun refreshPreload() {
        val i = exo.currentMediaItemIndex
        if (exo.mediaItemCount > i + 1) {
            val nextId = exo.getMediaItemAt(i + 1).mediaId
            if (nextId != state.value.queue.next?.uid?.toString()) exo.removeMediaItems(i + 1, exo.mediaItemCount)
        }
        if (exo.mediaItemCount > 0) preloadNext()
    }

    private fun ended() {
        val cur = state.value.current ?: return
        if (sleep.value == END_OF_SONG) {
            sleep.value = null
            exo.pause()
            exo.seekTo(0)
            setStatus(Status.Paused)
            notePosition()
            return
        }
        if (canExtend) {
            // Autoplay hasn't found the next song yet: wait for it rather than stopping.
            setStatus(Status.Buffering)
            val t = token
            app.scope.launch {
                extendQueue()?.join()
                if (t != token || state.value.status != Status.Buffering) return@launch
                if (state.value.queue.next != null) next() else finish()
            }
            return
        }
        val snap = core.queueApply(QueueAction.TrackEnded)
        state.update { it.copy(queue = snap) }
        val entry = snap.current?.toInt()?.let { snap.entries.getOrNull(it) } ?: return finish()
        if (entry.uid == cur.uid && snap.repeat == RepeatMode.OFF) return finish()
        play(entry)
    }

    private fun finish() {
        exo.stop()
        exo.clearMediaItems()
        resumeAt = 0.0
        position.value = 0.0
        setStatus(Status.Paused)
        notePosition()
    }

    // ----- failures -----

    private fun recover(reason: String, refresh: Boolean = true) {
        val e = state.value.current ?: return
        if (!retried) {
            retried = true
            play(e, at = position.value, refresh = refresh, isRetry = true)
        } else {
            fail(reason)
        }
    }

    private fun failed(e: Throwable, t: Long) {
        if (e is CoreException.Unavailable) {
            state.value.current?.let { c -> state.update { it.copy(unavailable = it.unavailable + c.track.id) } }
            if (++failStreak >= 3) return stopAfterFailures()
            setStatus(Status.Failed(e.reason))
            app.say("Skipped “${state.value.current?.track?.title}”: ${e.reason}")
            app.scope.launch {
                delay(1500)
                if (t == token && state.value.status is Status.Failed) next()
            }
            return
        }
        if (e is CoreException.Offline || e is CoreException.Timeout || e.isUnreachable) return waitForNetwork(t)
        if (e is CoreException.RateLimited) return refused(e.retryAfterSecs.toLong(), t, verification = false)
        if (e.needsVerification) return refused(core.refusedFor().toLong(), t, verification = true)
        if (retried) fail(e.friendly()) else recover(e.friendly())
    }

    // ----- waiting it out -----

    /** The network dropped (a VPN reconnecting does that too). Try again soon, sooner when it changes. */
    private fun waitForNetwork(t: Long) {
        watchdog?.cancel()
        exo.pause()
        waiting = WaitReason.NETWORK
        setStatus(Status.Failed("Waiting for the network…"))
        val steps = listOf(2, 4, 8, 15, 30)
        retryAfter(steps[minOf(waitStep, steps.size - 1)].toLong(), t)
        waitStep++
    }

    /**
     * YouTube wants fewer requests, or proof of a person. Ask again by itself once the wait is
     * over; meanwhile the next song saved on this phone plays, which needs no asking.
     */
    private fun refused(secs: Long, t: Long, verification: Boolean) {
        val wait = secs.coerceAtLeast(1) + 1
        val why = if (verification) "YouTube wants to check you're a person." else "YouTube is limiting requests."
        watchdog?.cancel()
        exo.pause()
        waiting = WaitReason.YOUTUBE
        setStatus(Status.Failed("$why Trying again in ${waitText(wait)}.", verification))
        retryAfter(wait, t)
        app.scope.launch {
            val saved = nextSaved() ?: return@launch
            if (t != token || waiting != WaitReason.YOUTUBE) return@launch
            app.say("$why Playing “${saved.track.title}”, which is saved on this phone.")
            jump(saved.uid)
        }
    }

    /** The next song in the queue that plays without asking YouTube. */
    private suspend fun nextSaved(): QueueEntry? {
        val s = state.value
        val after = s.queue.entries.dropWhile { it.uid != s.current?.uid }.drop(1)
        val want = app.quality
        return withContext(Dispatchers.IO) {
            after.firstOrNull {
                val id = it.track.id
                app.downloads.file(id) != null || app.audio.complete(core.cachedAudioRecording(id) ?: id, want) != null
            }
        }
    }

    private fun retryAfter(secs: Long, t: Long) {
        waitJob?.cancel()
        waitJob = app.scope.launch {
            delay(secs.coerceAtMost(Long.MAX_VALUE / 1000) * 1000)
            val c = state.value.current
            if (t == token && waiting != null && c != null && !app.offline.value) {
                play(c, at = position.value, refresh = true, isRetry = true)
            }
        }
    }

    /** Wake playback when a usable route returns. */
    fun networkChanged() {
        if (state.value.status !is Status.Failed) return
        val c = state.value.current ?: return
        if (waiting == null || waiting == WaitReason.YOUTUBE && core.refusedFor() > 0uL) return
        waitStep = 0
        play(c, at = position.value, refresh = true, isRetry = true)
    }

    private fun fail(reason: String) {
        watchdog?.cancel()
        exo.pause()
        waiting = null
        if (++failStreak >= 3) return stopAfterFailures()
        setStatus(Status.Failed(reason))
    }

    private fun stopAfterFailures() {
        watchdog?.cancel()
        exo.pause()
        waiting = null
        failStreak = 0
        setStatus(Status.Failed("Stopped: three songs in a row couldn't play."))
    }

    /** Back online after a song failed: carry on from the same spot. */
    fun networkBack() {
        val failed = state.value.status as? Status.Failed ?: return
        if (waiting == null && !failed.verification) retry()
    }

    fun retry() {
        val c = state.value.current ?: return
        failStreak = 0
        play(c, at = position.value, refresh = true)
    }

    /** The Mac's queue is now this phone's: play it from where the Mac is. */
    fun takeOver(at: Double, running: Boolean) {
        val snap = core.queue()
        state.update { it.copy(queue = snap) }
        failStreak = 0
        touched.value = true
        snap.current?.toInt()?.let { snap.entries.getOrNull(it) }?.let { play(it, at, since = if (running) SystemClock.elapsedRealtime() else null) }
    }

    // ----- transport -----

    fun togglePlayPause() = if (state.value.status.isActive) pause() else resume()

    fun pause() {
        waitJob?.cancel()
        waiting = null
        if (state.value.status == Status.Loading) {
            loadJob?.cancel()
            token++
        } else {
            exo.pause()
            if (exo.mediaItemCount > 0) position.value = exo.currentPosition / 1000.0
        }
        setStatus(Status.Paused)
        notePosition()
        app.sync.syncSoon()
    }

    fun resume() {
        val s = state.value
        touched.value = true
        if (exo.mediaItemCount > 0 && s.status == Status.Paused && exo.playbackState != Player.STATE_IDLE) {
            // Held back by a call or another app: ask for the sound again.
            if (exo.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) exo.pause()
            exo.play()
            if (!exo.isPlaying && exo.playWhenReady) setStatus(Status.Buffering)
            return
        }
        val c = s.current
        if (c != null) {
            play(c, at = if (resumeAt > 0) resumeAt else if (position.value > 1) position.value else 0.0)
        } else {
            s.queue.entries.firstOrNull()?.let { jump(it.uid) }
        }
    }

    fun next() {
        if (canExtend) {
            // The last song: find more first, so Next still goes somewhere.
            if (nextJob?.isActive == true) return
            nextJob = app.scope.launch {
                extendQueue()?.join()
                if (state.value.queue.next != null) advance() else app.say("That was the last song in the queue.")
            }
            return
        }
        advance()
    }

    /** The app is in view with a song waiting: have its link ready, unless it's saved here. */
    fun getReady() {
        val e = state.value.current ?: return
        if (state.value.status != Status.Paused || exo.mediaItemCount > 0 || app.offline.value || app.helper.value?.ytdlpVersion == null) return
        app.scope.launch(Dispatchers.IO) {
            val id = e.track.id
            if (app.downloads.file(id) == null && app.audio.complete(core.cachedAudioRecording(id) ?: id, app.quality) == null) {
                core.prepare(listOf(id))
            }
        }
    }

    /** The next song is already loaded behind this one: go straight to it. */
    private fun skipToLoaded(e: QueueEntry): Boolean {
        val i = exo.currentMediaItemIndex + 1
        if (i >= exo.mediaItemCount || exo.getMediaItemAt(i).mediaId != e.uid.toString()) return false
        if (exo.playbackState == Player.STATE_IDLE || state.value.status is Status.Failed) return false
        val t = ++token
        retried = false
        startedAt = SystemClock.elapsedRealtime()
        loadJob?.cancel()
        preloadJob?.cancel()
        state.update { it.copy(current = e, duration = e.track.durationSecs?.toDouble() ?: 0.0, status = Status.Buffering) }
        position.value = 0.0
        resumeAt = 0.0
        exo.seekTo(i, 0)
        exo.removeMediaItems(0, i)
        applyGain()
        exo.play()
        armWatchdog(t)
        remember(e.track)
        notePosition()
        if (exo.isPlaying) {
            setStatus(Status.Playing)
            startTicking()
            extendQueue()
            preloadNext()
        }
        return true
    }

    private fun advance() {
        val before = state.value.current?.uid
        val snap = core.queueApply(QueueAction.Next)
        state.update { it.copy(queue = snap) }
        val e = snap.current?.toInt()?.let { snap.entries.getOrNull(it) } ?: return
        if (e.uid == before && snap.repeat == RepeatMode.OFF) return finish()
        if (e.uid == before || !skipToLoaded(e)) play(e)
    }

    fun previous() {
        if (position.value > 3) return seek(0.0)
        val snap = core.queueApply(QueueAction.Previous)
        state.update { it.copy(queue = snap) }
        snap.current?.toInt()?.let { snap.entries.getOrNull(it) }?.let { play(it) }
    }

    /** Jump forward or back by some seconds. */
    fun nudge(seconds: Int) = seek((position.value + seconds).coerceIn(0.0, (state.value.duration - 0.5).coerceAtLeast(0.0)))

    fun seek(seconds: Double) {
        position.value = seconds
        if (exo.mediaItemCount == 0) {
            resumeAt = seconds
        } else {
            exo.seekTo((seconds * 1000).toLong())
        }
        jumps.value++
        notePosition()
    }

    // ----- queue -----

    private fun apply(action: QueueAction): QueueSnapshot {
        val snap = core.queueApply(action)
        state.update { it.copy(queue = snap) }
        return snap
    }

    private fun playCurrent(snap: QueueSnapshot) {
        snap.current?.toInt()?.let { snap.entries.getOrNull(it) }?.let { play(it) }
    }

    fun play(tracks: List<Track>, startAt: Int = 0) {
        if (tracks.isEmpty()) return
        playCurrent(apply(QueueAction.Replace(tracks, startAt.toUInt())))
    }

    fun shufflePlay(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        apply(QueueAction.SetShuffle(false))
        apply(QueueAction.Replace(tracks, tracks.indices.random().toUInt()))
        playCurrent(apply(QueueAction.SetShuffle(true)))
    }

    fun playNext(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val wasEmpty = state.value.current == null
        val snap = apply(QueueAction.PlayNext(tracks))
        if (wasEmpty) return playCurrent(snap)
        refreshPreload()
        app.say(if (tracks.size == 1) "“${tracks[0].title}” plays next." else "${tracks.size} songs play next.")
    }

    fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val wasEmpty = state.value.current == null
        val snap = apply(QueueAction.Append(tracks))
        if (wasEmpty) return playCurrent(snap)
        refreshPreload()
        app.say(if (tracks.size == 1) "Added “${tracks[0].title}” to the queue." else "Added ${tracks.size} songs to the queue.")
    }

    fun startRadio(track: Track) {
        radioJob?.cancel()
        play(listOf(track))
        radioJob = app.scope.launch {
            try {
                val more = client.call { core.radio(it, track.id) }.filter { it.id != track.id }
                if (state.value.current?.track?.id != track.id) return@launch
                apply(QueueAction.Append(more))
                refreshPreload()
            } catch (e: Throwable) {
                if (!e.isCancel) app.say("Couldn't find similar songs: ${e.friendly()}")
            }
        }
    }

    fun jump(uid: ULong) = playCurrent(apply(QueueAction.Jump(uid)))

    fun remove(uid: ULong) {
        val wasCurrent = uid == state.value.current?.uid
        val snap = apply(QueueAction.Remove(uid))
        if (!wasCurrent) return refreshPreload()
        val e = snap.current?.toInt()?.let { snap.entries.getOrNull(it) }
        if (e != null) play(e) else stop()
    }

    fun move(from: Int, to: Int) {
        apply(QueueAction.Move(from.toUInt(), to.toUInt()))
        refreshPreload()
    }

    /** Put a removed song back where it was. */
    fun putBack(track: Track, index: Int) {
        val snap = apply(QueueAction.Append(listOf(track)))
        val last = snap.entries.lastIndex
        if (index in 0 until last) apply(QueueAction.Move(last.toUInt(), index.toUInt()))
        refreshPreload()
    }

    /** Drop everything after the current song, which keeps playing. Returns what was dropped. */
    fun clearUpcoming(): List<Track> {
        val q = state.value.queue
        val i = q.current?.toInt() ?: return emptyList()
        val rest = q.entries.drop(i + 1)
        if (rest.isEmpty()) return emptyList()
        if (q.shuffle) core.queueApply(QueueAction.SetShuffle(false))
        val snap = core.queueApply(QueueAction.Replace(q.entries.take(i + 1).map { it.track }, i.toUInt()))
        state.update { it.copy(queue = snap, current = snap.entries.getOrNull(i) ?: it.current) }
        notePosition()
        refreshPreload()
        return rest.map { it.track }
    }

    fun append(tracks: List<Track>) {
        apply(QueueAction.Append(tracks))
        refreshPreload()
    }

    fun toggleShuffle() {
        apply(QueueAction.SetShuffle(!state.value.queue.shuffle))
        refreshPreload()
    }

    fun cycleRepeat() {
        val next = when (state.value.queue.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        apply(QueueAction.SetRepeat(next))
        refreshPreload()
    }

    private fun stop() {
        waitJob?.cancel()
        waiting = null
        token++
        loadJob?.cancel()
        preloadJob?.cancel()
        watchdog?.cancel()
        exo.stop()
        exo.clearMediaItems()
        position.value = 0.0
        state.update { it.copy(current = null, duration = 0.0, status = Status.Idle) }
    }

    /** The Mac left off somewhere newer: show its song and position, ready to play here. */
    fun adoptHandoff() {
        if (state.value.status.isActive) return
        token++
        loadJob?.cancel()
        preloadJob?.cancel()
        exo.stop()
        exo.clearMediaItems()
        val snap = core.queue()
        val e = snap.current?.toInt()?.let { snap.entries.getOrNull(it) }
        val at = core.handoff()?.positionSecs ?: 0.0
        resumeAt = at
        position.value = at
        touched.value = false
        state.update {
            it.copy(
                queue = snap,
                current = e,
                duration = e?.track?.durationSecs?.toDouble() ?: 0.0,
                status = if (e != null) Status.Paused else Status.Idle,
            )
        }
    }
}

/** Keeps playback going in the background and gives the lock screen and notification their controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, App.instance.player.sessionPlayer).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = App.instance.player.exo
        if (App.instance.settings.now.stopOnSwipe) {
            p.pause()
            stopSelf()
        } else if (!p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        // The player belongs to the app, not to this service; only the session goes.
        session?.release()
        session = null
        super.onDestroy()
    }
}
