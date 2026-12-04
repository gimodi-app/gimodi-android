package app.gimodi.android.ui.server

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.gimodi.android.session.SessionState
import app.gimodi.android.ui.theme.DangerColor
import app.gimodi.android.ui.theme.SpeakingColor
import app.gimodi.android.voice.AudioRoute
import app.gimodi.android.voice.VoiceState

fun AudioRoute.icon(): ImageVector = when (this) {
    AudioRoute.Speaker -> Icons.AutoMirrored.Filled.VolumeUp
    AudioRoute.Earpiece -> Icons.Default.PhoneInTalk
    AudioRoute.Headset -> Icons.Default.Headset
    AudioRoute.Bluetooth -> Icons.Default.Bluetooth
}

@Composable
fun VoiceBar(
    state: SessionState,
    voice: VoiceState,
    onMute: () -> Unit,
    onDeafen: () -> Unit,
    onRoute: (AudioRoute) -> Unit,
    onLeave: () -> Unit,
    onRequestVoice: () -> Unit,
    onCancelRequest: () -> Unit,
    onRequestMicPermission: () -> Unit,
) {
    val channel = state.currentChannel ?: return
    var routeMenu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val speakingNow = state.clientId != null && state.clientId in voice.speaking
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            voice.connecting -> "Verbinde Sprache…"
                            voice.active -> "Sprache verbunden"
                            else -> "Im Kanal"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (voice.active && !voice.connecting) SpeakingColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(channel.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (voice.connecting) CircularProgressIndicator(Modifier.size(20.dp))
                FilledIconToggleButton(checked = voice.muted || voice.deafened, onCheckedChange = { onMute() }) {
                    Icon(
                        if (voice.muted || voice.deafened) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = if (voice.muted) "Mikrofon einschalten" else "Stummschalten",
                        tint = if (speakingNow) SpeakingColor else androidx.compose.ui.graphics.Color.Unspecified,
                    )
                }
                FilledIconToggleButton(checked = voice.deafened, onCheckedChange = { onDeafen() }) {
                    Icon(if (voice.deafened) Icons.Default.HeadsetOff else Icons.Default.Headset, contentDescription = "Taub schalten")
                }
                Row {
                    IconButton(onClick = { routeMenu = true }) { Icon(voice.route.icon(), contentDescription = "Audioausgabe") }
                    DropdownMenu(expanded = routeMenu, onDismissRequest = { routeMenu = false }) {
                        voice.routes.forEach { route ->
                            DropdownMenuItem(
                                text = { Text(route.label) },
                                leadingIcon = { Icon(route.icon(), contentDescription = null) },
                                onClick = { routeMenu = false; onRoute(route) },
                            )
                        }
                    }
                }
                IconButton(onClick = onLeave) { Icon(Icons.Default.CallEnd, contentDescription = "Kanal verlassen", tint = DangerColor) }
            }
            if (!voice.micPermission) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Kein Mikrofonzugriff – du hörst nur zu.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRequestMicPermission) { Text("Erlauben") }
                }
            } else if (channel.moderated && !state.canSpeak) {
                val requested = state.clientId in state.voiceRequests
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PanTool, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (requested) "Sprechrecht angefragt" else "Moderierter Kanal: du darfst nicht sprechen.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = if (requested) onCancelRequest else onRequestVoice) { Text(if (requested) "Zurückziehen" else "Anfragen") }
                }
            }
            voice.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}
