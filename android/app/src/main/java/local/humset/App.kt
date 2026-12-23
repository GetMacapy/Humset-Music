package local.humset

import coil3.request.ErrorResult
import coil3.intercept.Interceptor
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.provider.Settings as SystemSettings
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.request.crossfade
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.humset.ui.Nav
import uniffi.humset_core.Core
import uniffi.humset_core.CoreConfig
import uniffi.humset_core.CoreException
import uniffi.humset_core.HelperStatus

/** A short message shown over the app, with one thing to do about it, such as Undo. */
class Notice(val text: String, val action: String? = null, val onAction: () -> Unit = {})

/** One core, one player and one sync manager for the whole app, alive as long as the process. */
class App : Application(), SingletonImageLoader.Factory {
    lateinit var settings: Settings
        private set
    lateinit var client: CoreClient
        private set
    lateinit var resolver: PyResolver
        private set
    lateinit var audio: AudioCache
        private set
    lateinit var playlists: Playlists
        private set
    lateinit var downloads: Downloads
        private set
    lateinit var account: AccountManager
        private set
    lateinit var likes: Likes
        private set
    lateinit var updates: Updates
        private set
    lateinit var player: PlayerController
        private set
    lateinit var sync: SyncManager
        private set
    lateinit var link: LinkManager
        private set
    /** Where you are in the app; kept here so turning the phone or changing theme doesn't lose it. */
    lateinit var nav: Nav
        private set
    /** This phone's name, as the Mac sees it. */
    lateinit var device: String
        private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val helper = MutableStateFlow<HelperStatus?>(null)
    val helperBusy = MutableStateFlow(false)
    private var helperCheck: Deferred<HelperStatus>? = null
    val notice = MutableStateFlow<Notice?>(null)
    val offline = MutableStateFlow(false)

    private val network by lazy { getSystemService(ConnectivityManager::class.java) }

    /** On mobile data, or Wi-Fi that counts every byte. */
    val metered: Boolean get() = runCatching { network.isActiveNetworkMetered }.getOrDefault(false)

    /** The quality to look songs up at on the network in use now. */
    val quality: Quality
        get() = if (metered) settings.now.mobileQuality else settings.now.wifiQuality

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        nav = Nav(settings.now.startTab)
        val data = File(filesDir, "humset").apply { mkdirs() }
        device = deviceName()
        resolver = PyResolver(this, File(data, "helpers")) { quality }
        client = CoreClient(Core(CoreConfig(data.path, cacheDir.path, device), resolver))
        audio = AudioCache(this, settings)
        playlists = Playlists(File(data, "playlists.json"), scope)
        downloads = Downloads(this, scope)
        account = AccountManager(this, client)
        player = PlayerController(this, client)
        sync = SyncManager(this, client, player)
        link = LinkManager(this, client, player)
        account.restore()
        likes = Likes(this, scope)
        likes.start()
        updates = Updates(this, scope)
        updates.start()
        scope.launch { checkHelpers(force = false) }
        sync.start()
        link.start()
        watchNetwork()
    }

    fun say(text: String, action: String? = null, onAction: () -> Unit = {}) {
        notice.value = Notice(text, action, onAction)
    }

    private fun watchNetwork() {
        offline.value = network.activeNetwork == null
        runCatching {
            network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    scope.launch {
                        link.poke()
                        launch(Dispatchers.IO) { resolver.networkChanged() }
                        // Fresh connections, and the new network may be asked at once. The player
                        // looks at this below, so it has to be done first.
                        withContext(Dispatchers.IO) { client.core.networkChanged() }
                        val back = offline.value
                        offline.value = false
                        player.networkChanged()
                        downloads.networkChanged()
                        if (!back) return@launch
                        player.networkBack()
                        if (helper.value?.ytdlpVersion == null) checkHelpers(force = false)
                    }
                }
                override fun onLost(n: Network) {
                    scope.launch { offline.value = network.activeNetwork == null }
                }
            })
        }
    }

    /** Covers: memory first, then 300 MB on disk, fading in only when they had to be fetched. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.2).build() }
        .diskCache { DiskCache.Builder().directory(File(cacheDir, "covers")).maxSizeBytes(300L * 1024 * 1024).build() }
        .crossfade(160)
        .components { add(KeptCovers) }
        .build()

    /** Offline, a downloaded song still shows its cover: the one saved with it. */
    private val KeptCovers = Interceptor { chain ->
        val result = chain.proceed()
        val url = chain.request.data as? String
        val file = if (result is ErrorResult && url != null) withContext(Dispatchers.IO) { downloads.cover(url) } else null
        if (file == null) result else chain.withRequest(chain.request.newBuilder().data(file).build()).proceed()
    }

    private fun deviceName(): String =
        SystemSettings.Global.getString(contentResolver, SystemSettings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    /** Installs yt-dlp on first run, and checks for an update once a day. */
    suspend fun checkHelpers(force: Boolean): HelperStatus {
        // All callers are on the main dispatcher. The app owns the work so changing songs
        // can cancel the wait without interrupting an installation.
        helperCheck?.takeIf { it.isActive }?.let { return it.await() }
        val check = scope.async { refreshHelpers(force) }
        helperCheck = check
        return check.await()
    }

    suspend fun requirePlaybackHelper() {
        if (helper.value?.ytdlpVersion != null) return
        if (offline.value) throw CoreException.Offline()
        val status = checkHelpers(force = false)
        if (status.ytdlpVersion == null) throw CoreException.Helper(status.message)
    }

    private suspend fun refreshHelpers(force: Boolean): HelperStatus {
        helperBusy.value = true
        try {
            val status = client.core.helperStatus()
            helper.value = status
            val prefs = getSharedPreferences("humset", MODE_PRIVATE)
            val due = System.currentTimeMillis() - prefs.getLong("lastHelperCheck", 0) > 24 * 3600 * 1000L
            val missing = status.ytdlpVersion == null
            if (!(force || due || missing)) return status
            if (missing) say("Getting playback ready. This happens once.")
            try {
                val s = withContext(Dispatchers.IO) { client.core.updateHelpers() }
                helper.value = s
                prefs.edit().putLong("lastHelperCheck", System.currentTimeMillis()).apply()
                if (missing) { notice.value = null; downloads.kick() }
                if (force) say(if (s.updated) "Playback helper updated." else "The playback helper is up to date.")
                return s
            } catch (e: Throwable) {
                if (e.isCancel) throw e
                if (missing || force) say("Couldn't get the playback helper: ${e.friendly()}", "Retry") { scope.launch { checkHelpers(true) } }
                return status.copy(message = (e as? CoreException.Helper)?.detail ?: "The playback helper couldn't be installed.")
            }
        } finally {
            helperBusy.value = false
        }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
