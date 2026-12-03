package app.gimodi.android.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.core.array
import app.gimodi.android.session.ChannelInfo
import app.gimodi.android.session.Permissions
import app.gimodi.android.session.Role
import app.gimodi.android.session.ServerSession
import app.gimodi.android.session.SessionState
import app.gimodi.android.ui.common.ConfirmDialog
import kotlinx.coroutines.launch

private enum class ChannelDialog { Edit, CreateChild, Delete, Access }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelActionsSheet(
    session: ServerSession,
    channel: ChannelInfo,
    state: SessionState,
    onJoin: () -> Unit,
    onOpenChat: () -> Unit,
    onDismiss: () -> Unit,
    onError: (String) -> Unit,
) {
    var dialog by remember { mutableStateOf<ChannelDialog?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(channel.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
        channel.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp)) }
        Spacer(Modifier.size(8.dp))
        if (channel.isJoinable) {
            if (channel.id != state.currentChannelId) SheetAction(Icons.AutoMirrored.Filled.Login, "Beitreten") { onJoin(); onDismiss() }
            SheetAction(Icons.AutoMirrored.Filled.Chat, "Chat öffnen") { onOpenChat(); onDismiss() }
        }
        if (channel.isGroup && (state.has(Permissions.CHANNEL_CREATE) || state.has(Permissions.CHANNEL_CREATE_TEMPORARY))) {
            SheetAction(Icons.Default.Add, "Kanal in dieser Gruppe erstellen") { dialog = ChannelDialog.CreateChild }
        }
        if (state.has(Permissions.CHANNEL_UPDATE)) {
            SheetAction(Icons.Default.Edit, "Bearbeiten") { dialog = ChannelDialog.Edit }
            if (state.has(Permissions.ROLE_MANAGE)) SheetAction(Icons.Default.Security, "Zugriffsrechte") { dialog = ChannelDialog.Access }
            SheetAction(Icons.Default.ArrowUpward, "Nach oben") { moveChannel(session, state, channel, -1); onDismiss() }
            SheetAction(Icons.Default.ArrowDownward, "Nach unten") { moveChannel(session, state, channel, +1); onDismiss() }
        }
        if (state.has(Permissions.CHANNEL_DELETE) && !channel.isDefault) {
            SheetAction(Icons.Default.Delete, "Löschen", danger = true) { dialog = ChannelDialog.Delete }
        }
        Spacer(Modifier.size(24.dp))
    }
    when (dialog) {
        ChannelDialog.Edit -> ChannelEditDialog(session, state, existing = channel, parentId = channel.parentId, onError = onError, onDismiss = { dialog = null; onDismiss() })
        ChannelDialog.CreateChild -> ChannelEditDialog(session, state, existing = null, parentId = channel.id, onError = onError, onDismiss = { dialog = null; onDismiss() })
        ChannelDialog.Access -> ChannelAccessDialog(session, channel, onError = onError, onDismiss = { dialog = null; onDismiss() })
        ChannelDialog.Delete -> ConfirmDialog(
            title = "Kanal löschen?",
            text = "„${channel.name}“ wird mit allen Nachrichten und Dateien gelöscht." + if (channel.isGroup) " Unterkanäle werden nach oben verschoben." else "",
            confirmLabel = "Löschen",
            destructive = true,
            onConfirm = { session.deleteChannel(channel.id) },
            onDismiss = { dialog = null; onDismiss() },
        )
        null -> Unit
    }
}

/** Reorders a channel among its siblings, sending one channel:update per changed sibling (like the desktop client). */
private fun moveChannel(session: ServerSession, state: SessionState, channel: ChannelInfo, delta: Int) {
    val siblings = state.channels.values.filter { it.parentId == channel.parentId }.sortedWith(compareBy({ it.sortOrder }, { it.name.lowercase() })).toMutableList()
    val index = siblings.indexOfFirst { it.id == channel.id }
    val target = index + delta
    if (index < 0 || target !in siblings.indices) return
    siblings.add(target, siblings.removeAt(index))
    siblings.forEachIndexed { order, sibling ->
        if (sibling.sortOrder != order) session.updateChannel(sibling.id, mapOf("sortOrder" to order))
    }
}

@Composable
private fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(label, color = color) },
        leadingContent = { Icon(icon, contentDescription = null, tint = color) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
fun ChannelEditDialog(
    session: ServerSession,
    state: SessionState,
    existing: ChannelInfo?,
    parentId: String?,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val creating = existing == null
    val allowedTypes = buildList {
        if (state.has(Permissions.CHANNEL_CREATE) || state.has(Permissions.CHANNEL_CREATE_TEMPORARY)) add("channel")
        if (parentId == null && state.has(Permissions.CHANNEL_GROUP_CREATE)) add("group")
        if (state.has(Permissions.CHANNEL_PLACEHOLDER_CREATE)) add("placeholder")
    }
    var type by remember { mutableStateOf(existing?.type ?: allowedTypes.firstOrNull() ?: "channel") }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var description by remember { mutableStateOf(existing?.description ?: "") }
    var password by remember { mutableStateOf("") }
    var removePassword by remember { mutableStateOf(false) }
    var maxUsers by remember { mutableStateOf(existing?.maxUsers?.toString() ?: "") }
    var moderated by remember { mutableStateOf(existing?.moderated ?: false) }
    var temporary by remember { mutableStateOf(!state.has(Permissions.CHANNEL_CREATE) && state.has(Permissions.CHANNEL_CREATE_TEMPORARY)) }
    var parent by remember { mutableStateOf(existing?.parentId ?: parentId) }
    val isChannel = type == "channel"
    val groups = state.channels.values.filter { it.isGroup && it.id != existing?.id }.sortedBy { it.sortOrder }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (creating) "Kanal erstellen" else "Kanal bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (creating && allowedTypes.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        allowedTypes.forEach { t ->
                            FilterChip(selected = type == t, onClick = { type = t }, label = {
                                Text(when (t) { "group" -> "Gruppe"; "placeholder" -> "Trenner"; else -> "Kanal" })
                            })
                        }
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (isChannel) {
                    OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Beschreibung") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = password, onValueChange = { password = it; removePassword = false },
                        label = { Text(if (existing?.hasPassword == true) "Neues Passwort (leer = unverändert)" else "Passwort (optional)") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                    if (existing?.hasPassword == true) {
                        LabeledSwitch("Passwort entfernen", removePassword) { removePassword = it; if (it) password = "" }
                    }
                    OutlinedTextField(
                        value = maxUsers, onValueChange = { maxUsers = it.filter(Char::isDigit) },
                        label = { Text("Max. Nutzer (leer = unbegrenzt)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    )
                    LabeledSwitch("Moderiert (Sprechrecht nötig)", moderated) { moderated = it }
                    if (creating && state.has(Permissions.CHANNEL_CREATE_TEMPORARY)) {
                        LabeledSwitch("Temporär (wird gelöscht, wenn leer)", temporary, enabled = state.has(Permissions.CHANNEL_CREATE)) { temporary = it }
                    }
                }
                if (type != "group" && groups.isNotEmpty()) {
                    Text("Gruppe", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth().clickable { parent = null }, verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected = parent == null, onClick = { parent = null })
                        Text("Keine (oberste Ebene)")
                    }
                    groups.forEach { g ->
                        Row(Modifier.fillMaxWidth().clickable { parent = g.id }, verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(selected = parent == g.id, onClick = { parent = g.id })
                            Text(g.name)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                val max = maxUsers.toIntOrNull()?.takeIf { it > 0 }
                if (creating) {
                    scope.launch {
                        try {
                            session.createChannel(
                                name = name.trim(), type = type, parentId = parent,
                                password = password.takeIf { isChannel && it.isNotEmpty() }, maxUsers = max.takeIf { isChannel },
                                description = description.trim().takeIf { isChannel && it.isNotEmpty() },
                                moderated = isChannel && moderated, temporary = isChannel && temporary,
                            )
                        } catch (e: Exception) {
                            onError(e.message ?: "Kanal konnte nicht erstellt werden")
                        }
                    }
                } else {
                    val changes = mutableMapOf<String, Any?>()
                    if (name.trim() != existing.name) changes["name"] = name.trim()
                    if (parent != existing.parentId) changes["parentId"] = parent
                    if (isChannel) {
                        if (description.trim() != (existing.description ?: "")) changes["description"] = description.trim()
                        if (removePassword) changes["password"] = null else if (password.isNotEmpty()) changes["password"] = password
                        if (max != existing.maxUsers) changes["maxUsers"] = max
                        if (moderated != existing.moderated) changes["moderated"] = moderated
                    }
                    if (changes.isNotEmpty()) session.updateChannel(existing.id, changes)
                }
                onDismiss()
            }) { Text(if (creating) "Erstellen" else "Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun LabeledSwitch(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Role-based restrictions of a channel: who may see, join, read and write. */
@Composable
private fun ChannelAccessDialog(session: ServerSession, channel: ChannelInfo, onError: (String) -> Unit, onDismiss: () -> Unit) {
    var roles by remember { mutableStateOf<List<Role>>(emptyList()) }
    var visibility by remember { mutableStateOf(channel.visibilityRoles.toSet()) }
    var allowed by remember { mutableStateOf(channel.allowedRoles.toSet()) }
    var read by remember { mutableStateOf(channel.readRoles.toSet()) }
    var write by remember { mutableStateOf(channel.writeRoles.toSet()) }
    LaunchedEffect(channel.id) {
        try {
            roles = session.request("role:list").data.array("roles")?.map { GimodiJson.decodeFromJsonElement(Role.serializer(), it) } ?: emptyList()
        } catch (e: Exception) {
            onError(e.message ?: "Rollen konnten nicht geladen werden")
            onDismiss()
        }
    }
    @Composable
    fun section(title: String, selected: Set<String>, onChange: (Set<String>) -> Unit) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        Text(if (selected.isEmpty()) "Alle" else "Nur ausgewählte Rollen", style = MaterialTheme.typography.bodySmall)
        roles.forEach { role ->
            Row(Modifier.fillMaxWidth().clickable { onChange(if (role.id in selected) selected - role.id else selected + role.id) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = role.id in selected, onCheckedChange = { onChange(if (it) selected + role.id else selected - role.id) })
                Text(role.name)
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zugriff: ${channel.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                section("Sichtbar für", visibility) { visibility = it }
                if (!channel.isPlaceholder) {
                    section("Beitreten", allowed) { allowed = it }
                    if (!channel.isGroup) {
                        section("Chat lesen", read) { read = it }
                        section("Chat schreiben", write) { write = it }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                session.updateChannel(
                    channel.id,
                    mapOf(
                        "visibilityRoles" to visibility.toList(), "allowedRoles" to allowed.toList(),
                        "readRoles" to read.toList(), "writeRoles" to write.toList(),
                    ),
                )
                onDismiss()
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
