package app.gimodi.android.ui.servers

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gimodi.android.app
import app.gimodi.android.data.SavedServer
import app.gimodi.android.session.ConnectionStatus
import app.gimodi.android.ui.common.ConfirmDialog
import app.gimodi.android.ui.common.InitialAvatar

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ServerListScreen(onOpen: (String) -> Unit, onAdd: () -> Unit, onEdit: (String) -> Unit, onIdentity: () -> Unit) {
    val app = app()
    val servers by app.serverStore.servers.collectAsStateWithLifecycle()
    val identity by app.identityStore.identity.collectAsStateWithLifecycle()
    val active by app.sessions.active.collectAsStateWithLifecycle()
    val activeState = active?.state?.collectAsStateWithLifecycle()?.value
    var deleteTarget by remember { mutableStateOf<SavedServer?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gimodi") },
                actions = { IconButton(onClick = onIdentity) { Icon(Icons.Default.Key, contentDescription = "Identität") } },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) { Icon(Icons.Default.Add, contentDescription = "Server hinzufügen") }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        ) {
            if (identity == null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Keine Identität", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Mit einer Identität behältst du auf jedem Server deinen Namen, deine Rollen und Rechte. " +
                                    "Du kannst eine neue anlegen oder deine Desktop-Identität importieren.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.padding(4.dp))
                            Button(onClick = onIdentity) { Text("Identität einrichten") }
                        }
                    }
                }
            }
            if (servers.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("Noch keine Server. Füge einen mit + hinzu.", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            items(servers, key = { it.id }) { server ->
                var menu by remember { mutableStateOf(false) }
                val isActive = active?.serverId == server.id
                val status = if (isActive) when (activeState?.status) {
                    ConnectionStatus.Connected -> "Verbunden"
                    ConnectionStatus.Connecting -> "Verbinde…"
                    ConnectionStatus.Reconnecting -> "Verbindung wird wiederhergestellt…"
                    else -> activeState?.statusMessage ?: "Getrennt"
                } else null
                Card(Modifier.fillMaxWidth().combinedClickable(onClick = { onOpen(server.id) }, onLongClick = { menu = true })) {
                    ListItem(
                        leadingContent = { InitialAvatar(server.displayName) },
                        headlineContent = { Text(server.displayName) },
                        supportingContent = {
                            Text(listOfNotNull("${server.nickname} @ ${server.address}", status).joinToString("\n"))
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Optionen") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("Bearbeiten") }, onClick = { menu = false; onEdit(server.id) })
                                    if (isActive) {
                                        DropdownMenuItem(text = { Text("Trennen") }, onClick = { menu = false; app.sessions.closeActive() })
                                    }
                                    DropdownMenuItem(text = { Text("Entfernen") }, onClick = { menu = false; deleteTarget = server })
                                }
                            }
                        },
                    )
                }
            }
            item { Spacer(Modifier.width(1.dp).padding(bottom = 72.dp)) }
        }
    }

    deleteTarget?.let { target ->
        ConfirmDialog(
            title = "Server entfernen?",
            text = "${target.displayName} wird aus der Liste entfernt.",
            confirmLabel = "Entfernen",
            destructive = true,
            onConfirm = {
                if (app.sessions.active.value?.serverId == target.id) app.sessions.closeActive()
                app.serverStore.delete(target.id)
            },
            onDismiss = { deleteTarget = null },
        )
    }
}
