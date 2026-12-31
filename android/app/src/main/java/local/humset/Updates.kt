package local.humset

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Release(val version: String, val notes: String, val apk: String, val bytes: Long, val page: String)

/** GitHub said no: the repository is private or gone, or the token is wrong or expired. */
private class Refused : Exception()

sealed class Update {
    data object Idle : Update()
    data object Checking : Update()
    data object Current : Update()
    data class Found(val release: Release) : Update()
    data class Fetching(val release: Release, val done: Float) : Update()
    data class Installing(val release: Release) : Update()
    data class Failed(val reason: String, val release: Release? = null) : Update()
}

/**
 * New versions of Humset Music, from the configured GitHub repository. A download is installed only if it is
 * Humset Music, newer, and signed with the same key as the copy on this phone, so a tampered file
 * can't replace the app. Android itself asks before installing.
 */
class Updates(private val app: App, private val scope: CoroutineScope) {
    private val state = MutableStateFlow<Update>(Update.Idle)
    val now: StateFlow<Update> = state
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private var job: Job? = null

    val version: String = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "0"
    val repository: String? = app.packageManager.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA)
        .metaData?.getString("local.humset.updates.repository")?.removePrefix("github:")?.ifBlank { null }

    private val key = MutableStateFlow(prefs.getString("token", null)?.takeIf { it.isNotBlank() })
    /** Only for a private repository: a GitHub token, kept only on this phone and never in a backup. */
    val token: StateFlow<String?> = key

    private val closed = MutableStateFlow(false)
    /** The repository can't be read as it is, so a token may be needed. */
    val needsToken: StateFlow<Boolean> = closed
    /** A public repository needs no token, and refuses even that when sent one that has expired. */
    @Volatile private var sendToken = true

    fun setToken(t: String?) {
        val v = t?.trim()?.takeIf { it.isNotEmpty() }
        prefs.edit().apply { if (v == null) remove("token") else putString("token", v) }.apply()
        key.value = v
        sendToken = true
        state.value = Update.Idle
    }

    /** A daily look, if the setting allows it. */
    fun start() {
        if (repository == null || !app.settings.now.checkUpdates) return
        if (System.currentTimeMillis() - prefs.getLong("checked", 0L) < 20 * 3_600_000L) return
        scope.launch { check(quiet = true) }
    }

    suspend fun check(quiet: Boolean = false) {
        val repository = repository ?: return
        if (state.value is Update.Fetching || state.value is Update.Installing) return
        state.value = Update.Checking
        state.value = try {
            val r = withContext(Dispatchers.IO) {
                try {
                    latest(repository)
                } catch (e: Refused) {
                    if (key.value == null || !sendToken) throw e
                    sendToken = false
                    try { latest(repository) } catch (e: Refused) { sendToken = true; throw e }
                }
            }
            closed.value = false
            prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
            if (r != null && newer(r.version, version)) {
                // Said once per version; Settings keeps showing it.
                if (quiet && prefs.getString("told", null) != r.version) {
                    prefs.edit().putString("told", r.version).apply()
                    app.say("Humset Music ${r.version} is ready.", "Update") { get(r) }
                }
                Update.Found(r)
            } else Update.Current
        } catch (e: Refused) {
            closed.value = true
            if (quiet) Update.Idle else Update.Failed(
                if (key.value == null) "GitHub didn't show the releases. Try again later; if the repository is private, add an access token below."
                else "GitHub didn't accept the access token. It may have expired; add a new one below.",
            )
        } catch (e: Throwable) {
            Log.w("Humset", "update check failed", e)
            if (quiet) Update.Idle else Update.Failed("Couldn't reach GitHub. Check the connection and try again.")
        }
    }

    /** Downloads [r], checks it, and hands it to Android's installer. */
    fun get(r: Release) {
        if (job?.isActive == true) return
        if (!app.packageManager.canRequestPackageInstalls()) {
            // Android asks once whether Humset Music may install updates.
            state.value = Update.Failed("Allow Humset Music to install updates, then tap Update again.", r)
            app.startActivity(
                Intent(SystemSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        job = scope.launch {
            try {
                state.value = Update.Fetching(r, 0f)
                val file = withContext(Dispatchers.IO) { fetch(r) }
                check(file)
                state.value = Update.Installing(r)
                withContext(Dispatchers.IO) { install(file) }
            } catch (e: Throwable) {
                Log.w("Humset", "update failed", e)
                state.value = Update.Failed(e.message ?: "The update didn't download.", r)
            }
        }
    }

    /** What the installer said, from [InstallDone]. */
    fun finished(status: Int, message: String?) {
        val r = (state.value as? Update.Installing)?.release
        if (status != PackageInstaller.STATUS_SUCCESS) state.value = Update.Failed(
            if (status == PackageInstaller.STATUS_FAILURE_ABORTED) "The update was cancelled." else "Android didn't install it" + (message?.let { ": $it" } ?: "."),
            r,
        )
    }

    // ----- GitHub -----

    private fun github(url: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("User-Agent", "Humset-Android")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (sendToken) key.value?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        return c
    }

    private fun latest(repository: String): Release? {
        // The repository itself, first: a private one reads as missing without a working token.
        val repo = github("https://api.github.com/repos/$repository", "application/vnd.github+json")
        try {
            if (repo.responseCode == 401 || repo.responseCode == 403 || repo.responseCode == 404) throw Refused()
        } finally {
            repo.disconnect()
        }
        val c = github("https://api.github.com/repos/$repository/releases/latest", "application/vnd.github+json")
        try {
            if (c.responseCode == 404) return null
            if (c.responseCode == 401 || c.responseCode == 403) throw Refused()
            if (c.responseCode != 200) error("GitHub answered ${c.responseCode}")
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = o.optJSONArray("assets") ?: return null
            val apks = (0 until assets.length()).map { assets.getJSONObject(it) }.filter { it.optString("name").endsWith(".apk") }
            // The small app made for this phone, else the one for every device.
            val apk = apks.firstOrNull { it.optString("name").endsWith("-${Build.SUPPORTED_ABIS.first()}.apk") }
                ?: apks.firstOrNull { it.optString("name").endsWith("-all.apk") } ?: apks.firstOrNull() ?: return null
            return Release(
                o.optString("tag_name").removePrefix("v"), o.optString("body"), apk.getString("url"),
                apk.optLong("size"), o.optString("html_url"),
            )
        } finally {
            c.disconnect()
        }
    }

    private suspend fun fetch(r: Release): File {
        val dir = File(app.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "Humset-Music-${r.version}.apk")
        // GitHub answers with a short-lived link to the file, which is fetched without the token.
        val ask = github(r.apk, "application/octet-stream").apply { instanceFollowRedirects = false }
        val c = try {
            when (ask.responseCode) {
                200 -> ask
                301, 302, 303, 307, 308 -> {
                    val to = ask.getHeaderField("Location") ?: error("GitHub gave no download link.")
                    ask.disconnect()
                    (URL(to).openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "Humset-Android")
                        connectTimeout = 15_000
                        readTimeout = 30_000
                    }
                }
                401, 403, 404 -> error("GitHub didn't allow the download.")
                else -> error("The download answered ${ask.responseCode}")
            }
        } catch (e: Throwable) {
            ask.disconnect()
            throw e
        }
        try {
            if (c.responseCode != 200) error("The download answered ${c.responseCode}")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: r.bytes
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    var shown = 0f
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        val k = if (total > 0) got.toFloat() / total else 0f
                        if (k - shown > 0.01f) { shown = k; state.value = Update.Fetching(r, k) }
                        if (!kotlinx.coroutines.currentCoroutineContext().isActive) error("Cancelled")
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return out
    }

    /** Only Humset Music, only newer, only signed by the same key. */
    @Suppress("DEPRECATION")
    private fun check(file: File) {
        val pm = app.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val got = pm.getPackageArchiveInfo(file.path, flags) ?: error("The download isn't an app.")
        if (got.packageName != app.packageName) error("The download isn't Humset Music.")
        val mine = pm.getPackageInfo(app.packageName, flags)
        if (got.longVersionCode <= mine.longVersionCode) error("The download isn't newer than this copy.")
        val theirs = got.signingInfo?.apkContentsSigners?.map { it.toByteArray().contentHashCode() }?.toSet().orEmpty()
        val ours = mine.signingInfo?.apkContentsSigners?.map { it.toByteArray().contentHashCode() }?.toSet().orEmpty()
        if (theirs.isEmpty() || theirs != ours) error("The download isn't signed like this copy of Humset Music, so it wasn't installed.")
    }

    private fun install(file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            file.inputStream().use { input -> s.openWrite("base.apk", 0, file.length()).use { input.copyTo(it); s.fsync(it) } }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val done = PendingIntent.getBroadcast(app, id, Intent(app, InstallDone::class.java).setPackage(app.packageName), flags)
            s.commit(done.intentSender)
        }
    }

    companion object {
        /** "0.10.1" is newer than "0.9.3". */
        fun newer(a: String, b: String): Boolean {
            val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}

/** The installer's answer. It may first need the person to confirm, on Android's own screen. */
class InstallDone : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val ask = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
            context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        App.instance.updates.finished(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
