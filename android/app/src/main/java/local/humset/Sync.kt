package local.humset

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.util.concurrent.Executors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.humset_core.SyncStatus

/** A Mac running Humset Music, found on the Wi-Fi. */
data class FoundMac(val name: String, val host: String, val port: Int)

/**
 * Finds the Mac over Bonjour and syncs with it: when the app comes to the front, when you
 * pause, and every 20 seconds while the app is open or playing. Changes from the Mac
 * (where it left off, history, searches, lyrics choices) show up here right after.
 */
class SyncManager(private val app: App, private val client: CoreClient, private val player: PlayerController) {
    private val core get() = client.core
    val status = MutableStateFlow(core.syncStatus())
    val found = MutableStateFlow<List<FoundMac>>(emptyList())
    /** Goes up when the Mac changed something here, so screens reload. */
    val generation = MutableStateFlow(0L)
    val syncing = MutableStateFlow(false)

    /** The app is on screen. Looking for the Mac costs battery, so it only happens then. */
    var foreground = false
        set(on) {
            if (field == on) return
            field = on
            if (on) discover() else stopDiscovery()
        }
    private val lock = Mutex()
    private var soon: Job? = null
    private var handoffGeneration = status.value.handoffGeneration
    private val nsd = app.getSystemService(NsdManager::class.java)

    fun start() {
        app.scope.launch {
            while (true) {
                if (foreground || player.state.value.status.isActive) syncOnce()
                delay(20_000)
            }
        }
    }

    /** Sync in a moment (after pausing, or coming back to the app). */
    fun syncSoon() {
        soon?.cancel()
        soon = app.scope.launch {
            delay(300)
            syncOnce()
        }
    }

    suspend fun syncOnce() {
        if (!core.syncStatus().paired) return
        lock.withLock {
            syncing.value = true
            try {
                client.call { core.syncNow(it) }
            } catch (_: Throwable) {
                // The error is kept in the core's status, shown in Settings.
            } finally {
                syncing.value = false
                afterSync()
            }
        }
    }

    private fun afterSync() {
        val s = core.syncStatus()
        if (s.handoffGeneration != handoffGeneration) {
            handoffGeneration = s.handoffGeneration
            player.adoptHandoff()
        }
        val news = s.generation != status.value.generation
        status.value = s
        if (news) {
            generation.update { it + 1 }
            app.account.refresh()
        }
    }

    /** Pair with a Mac using the code it shows in Settings. Returns an error message, or null. */
    suspend fun pair(host: String, port: Int, code: String): String? = try {
        client.call { core.pair(it, host, port.toUShort(), code.filter(Char::isDigit)) }
        status.value = core.syncStatus()
        app.link.poke()
        ReadyService.update(app)
        syncOnce()
        null
    } catch (e: Throwable) {
        e.friendly()
    }

    fun forget() {
        core.forgetPairing()
        status.value = core.syncStatus()
        app.account.refresh()
        ReadyService.update(app)
    }

    // ----- Bonjour -----

    private var discovery: NsdManager.DiscoveryListener? = null

    private fun stopDiscovery() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
    }

    private fun discover() {
        stopDiscovery()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolve(info)
            override fun onServiceLost(info: NsdServiceInfo) {
                found.update { list -> list.filterNot { it.name == info.serviceName } }
            }
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        runCatching { nsd.discoverServices("_humset._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }.onSuccess { discovery = listener }
    }

    private val executor = Executors.newSingleThreadExecutor()

    private fun resolve(info: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= 34) {
            nsd.registerServiceInfoCallback(info, executor, object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(s: NsdServiceInfo) {
                    val addr = s.hostAddresses.firstOrNull { it is Inet4Address } ?: s.hostAddresses.firstOrNull()
                    addr?.hostAddress?.let { add(FoundMac(s.serviceName, it, s.port)) }
                    runCatching { nsd.unregisterServiceInfoCallback(this) }
                }
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
            })
        } else {
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(s: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    s.host?.hostAddress?.let { add(FoundMac(s.serviceName, it, s.port)) }
                }
            })
        }
    }

    private fun add(mac: FoundMac) {
        found.update { list -> list.filterNot { it.name == mac.name } + mac }
        // The paired Mac's address can change; keep the core pointed at it.
        val s = core.syncStatus()
        if (s.paired && (s.peerName == null || s.peerName == mac.name || found.value.size == 1)) {
            core.setSyncAddress(mac.host, mac.port.toUShort())
            syncSoon()
        }
    }

    val SyncStatus.summary: String
        get() = when {
            !paired -> "Not paired"
            lastError != null -> lastError!!
            lastSyncAt != null -> "Synced"
            else -> "Paired"
        }
}
