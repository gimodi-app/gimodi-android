package app.gimodi.android.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoveDown
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.core.array
import app.gimodi.android.core.jsonOf
import app.gimodi.android.session.ClientInfo
import app.gimodi.android.session.Permissions
import app.gimodi.android.session.Role
import app.gimodi.android.session.ServerSession
import app.gimodi.android.session.SessionState
import app.gimodi.android.session.UserDetails
import app.gimodi.android.ui.common.InitialAvatar
import app.gimodi.android.ui.common.TextInputDialog
import app.gimodi.android.ui.common.formatTimestamp
import app.gimodi.android.ui.theme.parseRoleColor
import kotlinx.coroutines.launch

private enum class UserDialog { Info, Poke, Move, Kick, Ban, Role }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserActionsSheet(session: ServerSession, client: ClientInfo, state: SessionState, onDismiss: () -> Unit, onError: (String) -> Unit) {
    var dialog by remember { mutableStateOf<UserDialog?>(null) }
    val me = client.id == state.clientId
    val myChannel = state.currentChannel
    val sameModeratedChannel = myChannel?.moderated == true && client.channelId == myChannel.id

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            InitialAvatar(client.nickname, color = parseRoleColor(client.roleColor), size = 44.dp)
            Spacer(Modifier.size(12.dp))
            Column {
                Text(client.nickname, style = MaterialTheme.typography.titleLarge)
                Text(
                    listOfNotNull(client.badge, client.channelId?.let { state.channels[it]?.name }?.let { "in #$it" }).joinToString(" · ")
                        .ifEmpty { "kein Kanal" },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.size(8.dp))
        Action(Icons.Default.Info, "Informationen") { dialog = UserDialog.Info }
        if (!me && state.has(Permissions.USER_POKE)) Action(Icons.Default.NotificationsActive, "Anstupsen") { dialog = UserDialog.Poke }
        if (!me && state.has(Permissions.USER_MOVE) && myChannel != null && client.channelId != myChannel.id) {
            Action(Icons.AutoMirrored.Filled.Login, "In meinen Kanal holen") { session.moveUser(client.id, myChannel.id); onDismiss() }
        }
        if (state.has(Permissions.USER_MOVE) && !me) Action(Icons.Default.MoveDown, "Verschieben nach …") { dialog = UserDialog.Move }
        if (sameModeratedChannel && !me) {
            if (client.id in state.voiceGranted) {
                if (state.has(Permissions.VOICE_REVOKE)) Action(Icons.Default.MicOff, "Sprechrecht entziehen") { session.revokeVoice(client.id); onDismiss() }
            } else if (state.has(Permissions.VOICE_GRANT)) {
                Action(Icons.Default.Mic, if (client.id in state.voiceRequests) "Anfrage annehmen (Sprechrecht)" else "Sprechrecht erteilen") {
                    session.grantVoice(client.id); onDismiss()
                }
            }
        }
        if (state.has(Permissions.USER_ASSIGN_ROLE) && client.userId != null) Action(Icons.Default.Shield, "Rolle zuweisen") { dialog = UserDialog.Role }
        if (!me && state.has(Permissions.USER_KICK)) Action(Icons.Default.PersonRemove, "Vom Server werfen", danger = true) { dialog = UserDialog.Kick }
        if (!me && state.has(Permissions.USER_BAN)) Action(Icons.Default.Block, "Bannen", danger = true) { dialog = UserDialog.Ban }
        Spacer(Modifier.size(24.dp))
    }

    when (dialog) {
        UserDialog.Info -> UserInfoDialog(session, client) { dialog = null }
        UserDialog.Poke -> TextInputDialog(
            title = "${client.nickname} anstupsen", label = "Nachricht (optional)", allowEmpty = true, confirmLabel = "Anstupsen",
            onConfirm = { session.poke(client.id, it.ifBlank { null }); onDismiss() }, onDismiss = { dialog = null },
        )
        UserDialog.Kick -> TextInputDialog(
            title = "${client.nickname} vom Server werfen", label = "Grund (optional)", allowEmpty = true, confirmLabel = "Werfen",
            onConfirm = { session.kick(client.id, it.ifBlank { null }); onDismiss() }, onDismiss = { dialog = null },
        )
        UserDialog.Ban -> BanDialog(client.nickname, onBan = { reason, seconds -> session.ban(client.id, reason, seconds); onDismiss() }, onDismiss = { dialog = null })
        UserDialog.Move -> ChannelPickerDialog(state, exclude = client.channelId, onPick = { session.moveUser(client.id, it); onDismiss() }, onDismiss = { dialog = null })
        UserDialog.Role -> RoleAssignDialog(session, client, onError) { dialog = null }
        null -> Unit
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(label, color = color) },
        leadingContent = { Icon(icon, contentDescription = null, tint = color) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun UserInfoDialog(session: ServerSession, client: ClientInfo, onDismiss: () -> Unit) {
    var info by remember { mutableStateOf<UserDetails?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(client.id) {
        try {
            info = session.userInfo(client.id)
        } catch (e: Exception) {
            error = e.message
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(client.nickname) },
        text = {
            Column {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                info?.let { i ->
                    i.clientVersion?.let { Text("Client: $it") }
                    i.connectedAt?.let { Text("Verbunden seit: ${formatTimestamp(it)}") }
                    i.ip?.let { Text("IP: $it") }
                    Text(if (i.userId != null) "Mit Identität" else "Anonym")
                }
                client.fingerprint?.let {
                    Text("Fingerprint:", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                    Text(it.chunked(4).joinToString(" "), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
}

private val BAN_DURATIONS = listOf(
    "1 Stunde" to 3600L,
    "1 Tag" to 86_400L,
    "7 Tage" to 604_800L,
    "30 Tage" to 2_592_000L,
    "Dauerhaft" to 0L,
)

@Composable
fun BanDialog(name: String, onBan: (String?, Long) -> Unit, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    var duration by remember { mutableStateOf(BAN_DURATIONS[1].second) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$name bannen") },
        text = {
            Column {
                OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text("Grund (optional)") }, singleLine = true)
                BAN_DURATIONS.forEach { (label, seconds) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = duration == seconds, onClick = { duration = seconds }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = duration == seconds, onClick = { duration = seconds })
                        Text(label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onBan(reason.ifBlank { null }, duration); onDismiss() }) { Text("Bannen", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
fun ChannelPickerDialog(state: SessionState, exclude: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kanal wählen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                state.channelTree().forEach { (top, children) ->
                    (listOf(top) + children).filter { it.isJoinable && it.id != exclude }.forEach { channel ->
                        Text(
                            (if (channel.parentId != null) "   " else "") + channel.name,
                            modifier = Modifier.fillMaxWidth().clickable { onPick(channel.id); onDismiss() }.padding(vertical = 10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun RoleAssignDialog(session: ServerSession, client: ClientInfo, onError: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var roles by remember { mutableStateOf<List<Role>>(emptyList()) }
    var current by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(client.id) {
        try {
            val data = session.request("admin:get-user-roles", jsonOf("clientId" to client.id)).data
            roles = data.array("allRoles")?.map { GimodiJson.decodeFromJsonElement(Role.serializer(), it) }?.sortedBy { it.position } ?: emptyList()
            current = data.array("roles")?.map { GimodiJson.decodeFromJsonElement(Role.serializer(), it).id }?.toSet() ?: emptySet()
        } catch (e: Exception) {
            onError(e.message ?: "Rollen konnten nicht geladen werden")
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rolle für ${client.nickname}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Eine Zuweisung ersetzt alle bisherigen Rollen.", style = MaterialTheme.typography.bodySmall)
                roles.forEach { role ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = role.id in current, onClick = {
                            scope.launch {
                                try {
                                    session.request("admin:assign-role", jsonOf("clientId" to client.id, "roleId" to role.id))
                                    current = setOf(role.id)
                                } catch (e: Exception) {
                                    onError(e.message ?: "Fehler")
                                }
                            }
                        }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = role.id in current, onClick = null)
                        Text(role.name, color = parseRoleColor(role.color) ?: MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fertig") } },
    )
}
