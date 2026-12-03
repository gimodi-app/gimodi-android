package app.gimodi.android.ui.server

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.gimodi.android.session.ChannelInfo
import app.gimodi.android.session.ClientInfo
import app.gimodi.android.session.Permissions
import app.gimodi.android.session.SERVER_CHAT_ID
import app.gimodi.android.session.SessionState
import app.gimodi.android.ui.common.InitialAvatar
import app.gimodi.android.ui.theme.SpeakingColor
import app.gimodi.android.ui.theme.parseRoleColor

@Composable
fun ChannelDrawer(
    state: SessionState,
    speaking: Set<String>,
    selectedChat: String?,
    onOpenChat: (String) -> Unit,
    onJoin: (ChannelInfo) -> Unit,
    onChannelMenu: (ChannelInfo) -> Unit,
    onUser: (ClientInfo) -> Unit,
    onCreateChannel: () -> Unit,
) {
    ModalDrawerSheet(Modifier.fillMaxHeight()) {
        Column(Modifier.padding(16.dp)) {
            Text(state.serverName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${state.clients.size} online", style = MaterialTheme.typography.labelMedium)
                if (state.identityVerified) {
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(" Identität bestätigt", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        HorizontalDivider()
        val canCreate = state.has(Permissions.CHANNEL_CREATE) || state.has(Permissions.CHANNEL_CREATE_TEMPORARY) ||
            state.has(Permissions.CHANNEL_GROUP_CREATE) || state.has(Permissions.CHANNEL_PLACEHOLDER_CREATE)
        LazyColumn(Modifier.weight(1f)) {
            item {
                DrawerRow(
                    selected = selectedChat == SERVER_CHAT_ID,
                    onClick = { onOpenChat(SERVER_CHAT_ID) },
                    onLongClick = {},
                ) {
                    Icon(Icons.Default.Forum, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Server-Chat")
                }
            }
            for ((top, children) in state.channelTree()) {
                if (top.isGroup) {
                    item(key = top.id) {
                        Text(
                            top.name.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                                .combinedClickableCompat(onClick = {}, onLongClick = { onChannelMenu(top) })
                                .padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    children.forEach { child -> channelItems(child, state, speaking, selectedChat, onOpenChat, onJoin, onChannelMenu, onUser, indent = 8) }
                } else {
                    channelItems(top, state, speaking, selectedChat, onOpenChat, onJoin, onChannelMenu, onUser, indent = 0)
                    children.forEach { child -> channelItems(child, state, speaking, selectedChat, onOpenChat, onJoin, onChannelMenu, onUser, indent = 8) }
                }
            }
            val lobby = state.clients.values.filter { it.channelId == null || !state.channels.containsKey(it.channelId) }
            if (lobby.isNotEmpty()) {
                item {
                    Text(
                        "NICHT IN EINEM KANAL",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                lobby.sortedBy { it.nickname.lowercase() }.forEach { client ->
                    item(key = "lobby-${client.id}") { UserRow(client, state, speaking, indent = 0, onClick = { onUser(client) }) }
                }
            }
        }
        if (canCreate) {
            HorizontalDivider()
            TextButton(onClick = onCreateChannel, modifier = Modifier.padding(8.dp)) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Kanal erstellen")
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.channelItems(
    channel: ChannelInfo,
    state: SessionState,
    speaking: Set<String>,
    selectedChat: String?,
    onOpenChat: (String) -> Unit,
    onJoin: (ChannelInfo) -> Unit,
    onChannelMenu: (ChannelInfo) -> Unit,
    onUser: (ClientInfo) -> Unit,
    indent: Int,
) {
    val members = state.membersOf(channel.id)
    item(key = channel.id) {
        if (channel.isPlaceholder) {
            Text(
                channel.name,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
                    .combinedClickableCompat(onClick = {}, onLongClick = { onChannelMenu(channel) })
                    .padding(start = (24 + indent).dp, top = 6.dp, bottom = 6.dp),
            )
            return@item
        }
        val current = channel.id == state.currentChannelId
        DrawerRow(
            selected = selectedChat == channel.id,
            onClick = { onOpenChat(channel.id) },
            onLongClick = { onChannelMenu(channel) },
            indent = indent,
        ) {
            Icon(
                if (current) Icons.Default.VolumeUp else Icons.Default.RecordVoiceOver,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                channel.name,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
            )
            if (channel.hasPassword) Icon(Icons.Default.Lock, contentDescription = "Passwort", modifier = Modifier.size(14.dp))
            if (channel.moderated) Icon(Icons.Default.PanTool, contentDescription = "Moderiert", modifier = Modifier.size(14.dp))
            if (channel.isTemporary) Icon(Icons.Default.Timer, contentDescription = "Temporär", modifier = Modifier.size(14.dp))
            if (members.isNotEmpty() || channel.maxUsers != null) {
                Text(
                    " ${members.size}${channel.maxUsers?.let { "/$it" } ?: ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!current) {
                TextButton(onClick = { onJoin(channel) }) { Text("Beitreten") }
            }
        }
    }
    members.forEach { client ->
        item(key = "${channel.id}-${client.id}") { UserRow(client, state, speaking, indent = indent + 32, onClick = { onUser(client) }) }
    }
}

@Composable
fun UserRow(client: ClientInfo, state: SessionState, speaking: Set<String>, indent: Int, onClick: () -> Unit) {
    val talking = client.id in speaking
    Row(
        Modifier.fillMaxWidth()
            .combinedClickableCompat(onClick = onClick, onLongClick = onClick)
            .padding(start = (16 + indent).dp, end = 16.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InitialAvatar(
            client.nickname,
            size = 24.dp,
            color = parseRoleColor(client.roleColor),
            modifier = if (talking) Modifier.border(2.dp, SpeakingColor, CircleShape) else Modifier,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            client.nickname + if (client.id == state.clientId) " (du)" else "",
            color = parseRoleColor(client.roleColor) ?: MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        client.badge?.let { badge ->
            Text(
                badge,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 4.dp),
            )
        }
        val channel = client.channelId?.let { state.channels[it] }
        if (channel?.moderated == true && client.id in state.voiceRequests) {
            Icon(Icons.Default.PanTool, contentDescription = "Möchte sprechen", modifier = Modifier.size(14.dp), tint = Color(0xFFFFA000))
        }
        if (client.deafened) Icon(Icons.Default.HeadsetOff, contentDescription = "Taub", modifier = Modifier.size(16.dp))
        else if (client.muted) Icon(Icons.Default.MicOff, contentDescription = "Stumm", modifier = Modifier.size(16.dp))
        else if (channel != null) Icon(Icons.Default.Headset, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
    }
}

@Composable
private fun DrawerRow(
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    indent: Int = 0,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickableCompat(onClick = onClick, onLongClick = onLongClick)
            .padding(start = (8 + indent).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        content = content,
    )
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)
