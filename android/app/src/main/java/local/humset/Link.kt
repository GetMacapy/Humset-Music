package local.humset

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as SystemSettings
import androidx.core.app.ServiceCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uniffi.humset_core.LinkCommand
import uniffi.humset_core.LinkListener
import uniffi.humset_core.LinkPeer
import uniffi.humset_core.LinkState
import uniffi.humset_core.LinkStatus

/** The Mac, connected right now. */
data class Mac(val id: String, val name: String, val state: LinkState?, val serial: ULong, val heard: Long) {
    val active: Boolean get() = state?.status.let { it == LinkStatus.PLAYING || it == LinkStatus.LOADING || it == LinkStatus.BUFFERING }

    /** Where its song is now. The Mac only reports changes; the seconds are counted here. */
    val position: Double
        get() {
            val s = state ?: return 0.0
            if (s.status != LinkStatus.PLAYING) return s.positionSecs
            val p = s.positionSecs + (SystemClock.elapsedRealtime() - heard) / 1000.0
            return if (s.durationSecs > 0) minOf(p, s.durationSecs) else p
        }
}

enum class Move { HERE, TO_MAC }

/**
 * The live link with the Mac: each side sees what the other plays, can control it, and can
 * move the music over. The device that has the music keeps playing until the other one has
 * started, so a move that doesn't work interrupts nothing.
 */
class LinkManager(private val app: App, private val client: CoreClient, private val player: PlayerController) : LinkListener {
    private val core get() = client.core
    val mac = MutableStateFlow<Mac?>(null)
    val moving = MutableStateFlow<Move?>(null)
    private var limit: Job? = null
    private val audio = app.getSystemService(AudioManager::class.java)
    /** This phone's music volume, 0 to 1, also when the side keys change it. */
    val loudness = MutableStateFlow(volume())

    fun start() {
        core.setLinkListener(this)
        app.contentResolver.registerContentObserver(
            SystemSettings.System.CONTENT_URI, true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(self: Boolean) { loudness.value = volume() }
            },
        )
        app.scope.launch {
            val now = player.state.map { Triple(it.status, it.current?.track, it.duration) }.distinctUntilChanged()
            combine(now, player.jumps, loudness) { n, _, _ -> n }.collect { (status, track, duration) ->
                core.linkPublish(
                    LinkState(
                        track, status.link, (status as? Status.Failed)?.reason,
                        positionSecs = player.positionNow, durationSecs = duration, volume = loudness.value,
                    ),
                )
                arrived(status)
            }
        }
        // Costs nothing until a Mac is paired.
        core.linkKeep(true)
    }

    /** Came to the front, or the network changed: don't wait for the next try. */
    fun poke() = core.linkPoke()

    fun setVolume(level: Double) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level.coerceIn(0.0, 1.0) * max).roundToInt(), 0) }
        loudness.value = volume()
    }

    private fun volume(): Double =
        audio.getStreamVolume(AudioManager.STREAM_MUSIC).toDouble() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    // ----- control -----

    fun send(c: LinkCommand) {
        val m = mac.value
        if (m == null || !core.linkCommand(m.id, c)) lost()
    }

    fun toggle() = send(if (mac.value?.active == true) LinkCommand.Pause else LinkCommand.Play)

    private fun lost() = app.say("Your Mac isn't connected any more.")

    // ----- moving the music -----

    fun playHere() {
        val m = mac.value
        if (m == null || !core.linkAsk(m.id)) return lost()
        begin(Move.HERE)
    }

    fun playOnMac() {
        val m = mac.value
        if (m == null || !offer(m.id)) return lost()
        begin(Move.TO_MAC)
    }

    private fun offer(to: String): Boolean =
        runCatching { core.linkHandOver(to, player.positionNow, player.state.value.status == Status.Playing) }.isSuccess

    private fun begin(m: Move) {
        moving.value = m
        limit?.cancel()
        limit = app.scope.launch {
            delay(45_000)
            moving.value = null
            app.say("That took too long, so the music stayed where it was.")
        }
    }

    private fun end() {
        limit?.cancel()
        moving.value = null
    }

    private fun arrived(s: Status) {
        if (moving.value != Move.HERE) return
        if (s == Status.Playing) end()
        if (s is Status.Failed) {
            end()
            app.say("This phone couldn't play it. ${s.reason}")
            // The Mac is still playing; don't skip ahead here at the same time.
            player.pause()
        }
    }

    // ----- from the Mac, on the core's threads -----

    override fun peers(peers: List<LinkPeer>) {
        val heard = SystemClock.elapsedRealtime()
        app.scope.launch {
            val p = peers.firstOrNull()
            val old = mac.value
            if (p != null && old != null && old.id == p.id && old.serial == p.serial) return@launch
            mac.value = p?.let { Mac(it.id, it.name, it.state, it.serial, heard) }
            if (p == null && moving.value == Move.TO_MAC) { end(); lost() }
        }
    }

    override fun command(command: LinkCommand) {
        app.scope.launch {
            when (command) {
                LinkCommand.Play -> player.resume()
                LinkCommand.Pause -> player.pause()
                LinkCommand.Next -> player.next()
                LinkCommand.Previous -> player.previous()
                is LinkCommand.Seek -> player.seek(command.secs.coerceAtLeast(0.0))
                is LinkCommand.SetVolume -> {
                    setVolume(command.level)
                }
            }
        }
    }

    override fun give(to: String) { app.scope.launch { offer(to) } }

    override fun take(from: String, positionSecs: Double, running: Boolean) {
        app.scope.launch {
            begin(Move.HERE)
            player.takeOver(positionSecs, running)
        }
    }

    override fun taken(by: String) {
        app.scope.launch {
            end()
            if (player.state.value.status.isActive) player.pause()
        }
    }

    override fun refused(by: String, reason: String) {
        app.scope.launch {
            end()
            app.say("${mac.value?.name ?: "Your Mac"} couldn't play it. $reason")
        }
    }
}

private val Status.link: LinkStatus
    get() = when (this) {
        Status.Idle -> LinkStatus.IDLE
        Status.Loading -> LinkStatus.LOADING
        Status.Playing -> LinkStatus.PLAYING
        Status.Paused -> LinkStatus.PAUSED
        Status.Buffering -> LinkStatus.BUFFERING
        is Status.Failed -> LinkStatus.FAILED
    }

/**
 * Keeps the app running, quietly, so the Mac can start music on this phone while Humset Music
 * isn't open. Only with a paired Mac, and only while that setting is on.
 */
class ReadyService : Service() {
    private var controller: ListenableFuture<MediaController>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = App.instance.sync.status.value.peerName ?: "your Mac"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Ready for your Mac", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("Ready for $name")
            .setContentText("Music can be played and controlled from there.")
            .setContentIntent(open).setOngoing(true).build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        // The system can refuse this when it restarts the service by itself.
        if (runCatching { ServiceCompat.startForeground(this, 41, note, type) }.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        // The session's service must run for the lock screen controls to show while the Mac is in charge.
        if (controller == null) {
            controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "ready"

        /** Match the setting. Call it while the app is on screen: it can't start from the background. */
        fun update(context: Context) {
            val app = App.instance
            val i = Intent(context, ReadyService::class.java)
            if (app.settings.now.reachable && app.sync.status.value.paired) runCatching { context.startForegroundService(i) }
            else context.stopService(i)
        }
    }
}
