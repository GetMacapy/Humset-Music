package local.humset.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.humset.App
import local.humset.Mac
import local.humset.Move
import local.humset.artistLine
import local.humset.formatTime
import uniffi.humset_core.LinkCommand
import uniffi.humset_core.LinkStatus

/** What the Mac is playing, on its own strip of glass above the mini player. */
@Composable
fun MacStrip(mac: Mac, open: () -> Unit) {
    val track = mac.state?.track ?: return
    val jelly = rememberJelly()
    Row(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().gives(jelly).liquidGlass(26.dp, jelly = jelly).pressable(RoundedCornerShape(26.dp), onClick = open)
            .height(44.dp).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.LaptopMac, null, tint = LocalTint.current.accent, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(12.dp))
        Text("${track.title} on ${mac.name}", style = sans(13, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Box(Modifier.size(44.dp).pressable(CircleShape, 0.88f, haptic = true) { App.instance.link.toggle() }, contentAlignment = Alignment.Center) {
            Icon(if (mac.active) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (mac.active) "Pause on the Mac" else "Play on the Mac", tint = Ink1, modifier = Modifier.size(24.dp))
        }
    }
}

/** The phone and the Mac: what plays where, the Mac's controls, and moving the music. */
@Composable
fun DevicesSheet(close: () -> Unit) {
    val link = App.instance.link
    val mac by link.mac.collectAsState()
    val moving by link.moving.collectAsState()
    val ps by LocalPlayer.current
    val here = ps.status.isActive
    // A move is likely now: have the Mac's song ready to start here.
    LaunchedEffect(mac?.state?.track?.id) { if (!here && mac?.active == true) mac?.state?.track?.let { App.instance.client.core.prepare(listOf(it.id)) } }
    Sheet(close) {
        SheetTitle("Where it plays")
        Panel {
            DeviceRow(
                Icons.Rounded.Smartphone, "This phone", line(here, ps.current?.track?.title), here, moving == Move.HERE,
                canMove = !here && moving == null && mac?.state?.track != null && (mac?.active == true || ps.current == null),
            ) { link.playHere() }
            Hair(58)
            val m = mac
            DeviceRow(
                Icons.Rounded.LaptopMac, m?.name ?: App.instance.sync.status.collectAsState().value.peerName ?: "Your Mac",
                if (m == null) "Not connected. Open Humset Music on it." else line(m.active, m.state?.track?.title),
                m?.active == true, moving == Move.TO_MAC, canMove = m != null && !m.active && moving == null && ps.current != null && (here || m.state?.track == null || mac?.active != true),
            ) { link.playOnMac() }
        }
        mac?.let { if (it.state?.track != null) MacControls(it) }
    }
}

private fun line(active: Boolean, title: String?) = if (title == null) "Nothing playing" else if (active) title else "Paused"

@Composable
private fun DeviceRow(icon: ImageVector, name: String, line: String, active: Boolean, moving: Boolean, canMove: Boolean, move: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(start = 18.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (active) LocalTint.current.accent else Ink2, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = sans(16, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, style = sans(13, FontWeight.Normal, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        when {
            moving -> CircularProgressIndicator(Modifier.size(20.dp), color = Ink1, strokeWidth = 2.dp)
            active -> Bars(true, Ink1, 16.dp)
            canMove -> GhostPill("Play here", onClick = move)
        }
    }
}

@Composable
private fun MacControls(mac: Mac) {
    val link = App.instance.link
    val s = mac.state ?: return
    val track = s.track ?: return
    var at by remember { mutableDoubleStateOf(mac.position) }
    /** Where a finger holds the line; the Mac hears about it once, when it rests. */
    var held by remember { mutableStateOf<Float?>(null) }
    var loud by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(mac) { while (true) { at = mac.position; delay(250) } }
    LaunchedEffect(held) { held?.let { delay(180); link.send(LinkCommand.Seek(it.toDouble())); delay(700); held = null } }
    LaunchedEffect(loud) { loud?.let { delay(80); link.send(LinkCommand.SetVolume(it.toDouble())); delay(700); loud = null } }
    Column(Modifier.padding(horizontal = INSET.dp).padding(top = 22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(track.thumbnail, 60.dp, 10.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, style = display(16), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val failed = s.status == LinkStatus.FAILED
                Text(if (failed) s.message ?: "It couldn't be played." else track.artistLine, style = sans(14, FontWeight.Normal, if (failed) Warn else Ink2), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        val now = held?.toDouble() ?: at
        if (s.durationSecs > 0) {
            ThinSlider("Position on the Mac", now.toFloat(), 0f..s.durationSecs.toFloat(), formatTime(now), Modifier.padding(top = 8.dp)) { held = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(now), style = sans(12, FontWeight.Medium, Ink3))
                Text(formatTime(s.durationSecs), style = sans(12, FontWeight.Medium, Ink3))
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            Skip(Icons.Rounded.FastRewind, "Previous on the Mac") { link.send(LinkCommand.Previous) }
            Box(Modifier.size(60.dp).pressable(CircleShape, 0.92f, haptic = true) { link.toggle() }.clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Icon(if (mac.active) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (mac.active) "Pause on the Mac" else "Play on the Mac", tint = Color.Black, modifier = Modifier.size(32.dp))
            }
            Skip(Icons.Rounded.FastForward, "Next on the Mac") { link.send(LinkCommand.Next) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = Ink3, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            val v = loud ?: s.volume.toFloat()
            ThinSlider("Volume on the Mac", v, 0f..1f, "${(v * 100).toInt()} percent", Modifier.weight(1f)) { loud = it }
        }
    }
}

@Composable
private fun Skip(icon: ImageVector, label: String, go: () -> Unit) {
    Box(Modifier.size(52.dp).pressable(CircleShape, 0.88f, haptic = true, onClick = go), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Ink1, modifier = Modifier.size(32.dp))
    }
}
