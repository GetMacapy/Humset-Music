package local.humset.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.launch
import local.humset.App
import local.humset.FoundMac
import local.humset.ReadyService

/** Pairing with Humset Music on the Mac, and how the last sync went. */
@Composable
fun MacSettings() {
    val sync = App.instance.sync
    val status by sync.status.collectAsState()
    val found by sync.found.collectAsState()
    val syncing by sync.syncing.collectAsState()
    val mac by App.instance.link.mac.collectAsState()
    val prefs by App.instance.settings.flow.collectAsState()
    val tint = LocalTint.current
    val scope = rememberCoroutineScope()
    var pairWith by remember { mutableStateOf<FoundMac?>(null) }
    var manual by remember { mutableStateOf(false) }
            Column(
                Modifier.padding(horizontal = INSET.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MacBadge(status.paired, syncing)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (status.paired) status.peerName ?: "Your Mac" else "Your Mac", style = display(17))
                        val line = when {
                            !status.paired -> "Not paired yet"
                            mac != null -> "Connected"
                            syncing -> "Syncing…"
                            status.lastError != null -> status.lastError!!
                            status.lastSyncAt != null -> "Synced " + DateUtils.getRelativeTimeSpanString(status.lastSyncAt!! * 1000)
                            else -> "Paired"
                        }
                        Text(line, style = sans(13, FontWeight.Medium, if (status.lastError != null && !syncing && status.paired) Warn else Ink2))
                    }
                }
                if (status.paired) {
                    Text(
                        "See and control what your Mac plays, and move music between the two. Where you left off, history, recent searches and lyrics choices stay in step too, all over your Wi-Fi." +
                            if (status.accountFromMac) " Signed in with the YouTube account your Mac shares." else "",
                        style = sans(14, FontWeight.Normal, Ink2),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryPill("Sync now", icon = Icons.Rounded.Sync) { scope.launch { sync.syncOnce() } }
                        GhostPill("Unpair", icon = Icons.Rounded.LinkOff) { sync.forget() }
                    }
                    Row(
                        Modifier.fillMaxWidth().pressable(RoundedCornerShape(corner(18.dp)), haptic = true) {
                            App.instance.settings.update { it.copy(reachable = !it.reachable) }
                            ReadyService.update(App.instance)
                        }.background(veil(0.07f), RoundedCornerShape(corner(18.dp))).padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Reachable when closed", style = sans(16, FontWeight.Medium))
                            Text("Your Mac can start music here while Humset Music isn't open. Shows a quiet notification and uses a little battery.", style = sans(13, FontWeight.Normal, Ink2))
                        }
                        Spacer(Modifier.width(14.dp))
                        Toggle(prefs.reachable)
                    }
                } else {
                    Text(
                        "Pair once to control each from the other, move music between them, and keep history, searches and your place in the song in step, straight over your Wi-Fi.",
                        style = sans(14, FontWeight.Normal, Ink2),
                    )
                    Text("On the Mac: Humset Music › Settings › Phone › Pair a Phone. Then tap it below.", style = sans(14, FontWeight.Medium, Ink1))
                    if (found.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                            Bars(true, tint.accent)
                            Text("Looking for Humset Music on your Wi-Fi…", style = sans(14, FontWeight.Medium, Ink2))
                        }
                    }
                    found.forEach { mac ->
                        Row(
                            Modifier.fillMaxWidth().pressable(RoundedCornerShape(corner(14.dp)), haptic = true) { pairWith = mac }
                                .glass(RoundedCornerShape(corner(14.dp)), alpha = 0.1f).padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Laptop, null, tint = Ink1)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(mac.name, style = sans(15, FontWeight.SemiBold))
                                Text("${mac.host}:${mac.port}", style = sans(12, FontWeight.Normal, Ink3))
                            }
                            Text("Pair", style = sans(14, FontWeight.SemiBold, tint.accent))
                        }
                    }
                    GhostPill("Enter the Mac's address instead") { manual = true }
                }
            }
    pairWith?.let { mac -> PairSheet(mac.name, mac.host, mac.port.toString(), editable = false) { pairWith = null } }
    if (manual) PairSheet("your Mac", "", "47853", editable = true) { manual = false }
}

/** The Mac, with a slow pulse while it's looking or syncing. */
@Composable
private fun MacBadge(paired: Boolean, busy: Boolean) {
    val tint = LocalTint.current
    val busyNow = busy || !paired
    val phase = rememberPhase(busyNow && LocalMotion.current, 2400, 30)
    Box(contentAlignment = Alignment.Center) {
        if (busyNow) Box(Modifier.size(56.dp).graphicsLayer { val p = 1.05f + 0.16f * sin(phase.value * 2 * PI).toFloat(); scaleX = p; scaleY = p; alpha = 0.3f }.clip(CircleShape).background(tint.accent))
        Box(Modifier.size(56.dp).glass(CircleShape, alpha = 0.14f), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Laptop, null, tint = Ink1, modifier = Modifier.size(26.dp))
        }
    }
}

/** Six big digit boxes for the Mac's code. */
@Composable
private fun PairSheet(name: String, host0: String, port0: String, editable: Boolean, close: () -> Unit) {
    val sync = App.instance.sync
    val tint = LocalTint.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var host by remember { mutableStateOf(host0) }
    var port by remember { mutableStateOf(port0) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun go() {
        if (code.length != 6 || host.isBlank() || busy) return
        busy = true
        scope.launch {
            error = sync.pair(host.trim(), port.toIntOrNull() ?: 47853, code)
            busy = false
            if (error == null) close()
        }
    }
    Sheet(close) {
        SheetTitle("Pair with $name", "Type the six digits Humset Music shows on the Mac in Settings › Phone.")
        Column(Modifier.padding(horizontal = INSET.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (editable) {
                Field(host, { host = it }, "Mac's address, like 192.168.1.20", KeyboardType.Uri)
                Field(port, { port = it.filter(Char::isDigit) }, "Port", KeyboardType.Number)
            }
            BasicTextField(
                code, { code = it.filter(Char::isDigit).take(6); if (code.length == 6) go() },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                cursorBrush = SolidColor(Color.Transparent),
                decorationBox = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        repeat(6) { i ->
                            val c = code.getOrNull(i)
                            val on = i == code.length
                            Box(
                                Modifier.weight(1f).height(62.dp).clip(RoundedCornerShape(14.dp))
                                    .background(veil(if (c != null) 0.12f else 0.06f))
                                    .border(if (on) 2.dp else 1.dp, if (on) tint.accent else veil(0.12f), RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(c?.toString() ?: "", style = display(22), textAlign = TextAlign.Center)
                            }
                        }
                    }
                },
            )
            error?.let { Text(it, style = sans(14, FontWeight.Medium, Warn)) }
            PrimaryPill(if (busy) "Pairing…" else "Pair", Modifier.align(Alignment.End), enabled = code.length == 6 && !busy) { go() }
        }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, type: KeyboardType) {
    Box(Modifier.fillMaxWidth().glass(RoundedCornerShape(corner(14.dp)), alpha = 0.06f).padding(horizontal = 16.dp, vertical = 15.dp)) {
        if (value.isEmpty()) Text(hint, style = sans(15, FontWeight.Normal, Ink3))
        BasicTextField(
            value, onChange, singleLine = true, textStyle = sans(15, FontWeight.Medium),
            cursorBrush = SolidColor(Ink1), keyboardOptions = KeyboardOptions(keyboardType = type),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
