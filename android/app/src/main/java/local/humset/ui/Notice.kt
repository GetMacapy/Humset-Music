package local.humset.ui

import androidx.compose.animation.core.spring
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.humset.App
import local.humset.Notice

/** One message at a time, with its action. It stays longer when there's something to undo. */
@Composable
fun NoticeBar(modifier: Modifier) {
    val app = App.instance
    val notice by app.notice.collectAsState()
    var shown by remember { mutableStateOf<Notice?>(null) }
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        shown = n
        delay(if (n.action != null) 6_000 else 3_200)
        if (app.notice.value === n) app.notice.value = null
    }
    AnimatedVisibility(notice != null, modifier, enter = fadeIn(tween(150)) + scaleIn(if (LocalMotion.current) spring(0.5f, 420f) else tween(150), 0.86f), exit = fadeOut(tween(150)) + scaleOut(tween(150), 0.94f)) {
        val n = shown ?: return@AnimatedVisibility
        Row(
            Modifier.padding(12.dp).widthIn(max = 520.dp).fillMaxWidth().liquidGlass(24.dp, tintAlpha = 0.6f).clip(RoundedCornerShape(24.dp))
                .clickable(onClickLabel = "Dismiss") { app.notice.value = null }
                .semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 18.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(n.text, style = sans(14, FontWeight.Medium), modifier = Modifier.weight(1f).padding(vertical = 15.dp))
            if (n.action != null) {
                Text(
                    n.action, style = sans(14, FontWeight.SemiBold, LocalTint.current.accent),
                    modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { app.notice.value = null; n.onAction() }.padding(horizontal = 14.dp, vertical = 14.dp),
                )
            }
        }
    }
}
