package local.humset

import androidx.compose.foundation.layout.displayCutoutPadding
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import local.humset.ui.HumsetTheme
import local.humset.ui.Ink2
import local.humset.ui.LocalPalette
import local.humset.ui.LocalTint
import local.humset.ui.RoundButton
import local.humset.ui.sans

/**
 * Google's own sign-in page, with its address above it. Humset Music never sees what is typed here; it
 * takes the sign-in Google hands back for music.youtube.com and leaves nothing in the browser.
 */
class SignInActivity : ComponentActivity() {
    private var web: WebView? = null
    private var host by mutableStateOf("accounts.google.com")
    private var loading by mutableFloatStateOf(0f)
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A password is typed here: keep it out of screenshots and the recent apps list.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        wipe()
        val view = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { host = url?.let { android.net.Uri.parse(it).host } ?: host }
                override fun onPageFinished(view: WebView, url: String?) = look(url)
                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) = look(url)
            }
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onProgressChanged(view: WebView, p: Int) { loading = if (p >= 100) 0f else p / 100f }
            }
            loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")
        }
        web = view
        setContent {
            HumsetTheme {
                BackHandler { if (view.canGoBack()) view.goBack() else finish() }
                Column(Modifier.fillMaxSize().background(LocalPalette.current.ground).statusBarsPadding().navigationBarsPadding().displayCutoutPadding().imePadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RoundButton(Icons.Rounded.Close, "Cancel", 40.dp) { finish() }
                        Row(Modifier.weight(1f).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                            Icon(Icons.Rounded.Lock, null, tint = Ink2, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(host, style = sans(15, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.size(40.dp))
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp)) {
                        if (loading > 0f) Box(Modifier.fillMaxWidth(loading).height(2.dp).background(LocalTint.current.accent))
                    }
                    AndroidView({ view }, Modifier.weight(1f).fillMaxWidth())
                    Text(
                        "Used for your library and likes only. Songs are always played without your account.",
                        style = sans(13, color = Ink2), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }

    /** Back at YouTube Music with a sign-in: that's everything needed. */
    private fun look(url: String?) {
        if (done || url == null || android.net.Uri.parse(url).host != "music.youtube.com") return
        val cookie = CookieManager.getInstance().getCookie("https://music.youtube.com") ?: return
        if (cookie.split(';').none { it.trim().startsWith("SAPISID=") || it.trim().startsWith("__Secure-3PAPISID=") }) return
        done = true
        App.instance.account.signIn(cookie)
        finish()
    }

    private fun wipe() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
    }

    override fun onDestroy() {
        web?.let { (it.parent as? ViewGroup)?.removeView(it); it.stopLoading(); it.clearCache(true); it.destroy() }
        web = null
        if (isFinishing) wipe()
        super.onDestroy()
    }
}
