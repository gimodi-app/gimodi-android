package app.gimodi.android.ui.server

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gimodi.android.app
import app.gimodi.android.net.ServerErrorException
import app.gimodi.android.session.ChannelInfo
import app.gimodi.android.session.ClientInfo
import app.gimodi.android.session.ConnectFailure
import app.gimodi.android.session.ConnectionStatus
import app.gimodi.android.session.Permissions
import app.gimodi.android.session.SERVER_CHAT_ID
import app.gimodi.android.session.ServerSession
import app.gimodi.android.session.SessionEvent
import app.gimodi.android.ui.common.TextInputDialog
import kotlinx.coroutines.launch

private sealed interface PasswordPrompt {
    val channel: ChannelInfo
    data class Join(override val channel: ChannelInfo, val wrong: Boolean) : PasswordPrompt
    data class Read(override val channel: ChannelInfo, val wrong: Boolean) : PasswordPrompt
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScreen(serverId: String, onBack: () -> Unit, onAdmin: () -> Unit, onEditServer: (String) -> Unit) {
    val app = app()
    val saved = remember(serverId) { app.serverStore.get(serverId) }
    if (saved == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val session = remember(serverId) { app.sessions.open(saved) }
    val state by session.state.collectAsStateWithLifecycle()
    val voice by session.voice.state.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var selectedChat by rememberSaveable(serverId) { mutableStateOf<String?>(null) }
    var userSheet by remember { mutableStateOf<ClientInfo?>(null) }
    var channelSheet by remember { mutableStateOf<ChannelInfo?>(null) }
    var passwordPrompt by remember { mutableStateOf<PasswordPrompt?>(null) }
    var showMembers by remember { mutableStateOf(false) }
    var createChannel by remember { mutableStateOf(false) }
    var redeemToken by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    var pendingJoin by remember { mutableStateOf<Pair<ChannelInfo, String?>?>(null) }

    fun error(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    fun openChat(channelId: String, password: String? = null) {
        selectedChat = channelId
        scope.launch {
            drawer.close()
            try {
                session.openChat(channelId, password)
            } catch (e: ServerErrorException) {
                val channel = state.channels[channelId]
                if (e.code == "BAD_PASSWORD" && channel != null) passwordPrompt = PasswordPrompt.Read(channel, wrong = password != null)
                else error(e.message ?: "Chat nicht verfügbar")
            } catch (e: Exception) {
                error(e.message ?: "Chat nicht verfügbar")
            }
        }
    }

    fun doJoin(channel: ChannelInfo, password: String?) {
        scope.launch {
            drawer.close()
            try {
                session.joinChannel(channel.id, password)
                selectedChat = channel.id
            } catch (e: ServerErrorException) {
                if (e.code == "BAD_PASSWORD") passwordPrompt = PasswordPrompt.Join(channel, wrong = password != null)
                else error(e.message ?: "Beitritt fehlgeschlagen")
            } catch (e: Exception) {
                error(e.message ?: "Beitritt fehlgeschlagen")
            }
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) session.voice.onMicPermissionGranted()
        pendingJoin?.let { (channel, password) -> doJoin(channel, password) }
        pendingJoin = null
    }

    fun join(channel: ChannelInfo, password: String? = null) {
        if (!channel.isJoinable) return
        if (channel.hasPassword && password == null && !state.has(Permissions.CHANNEL_BYPASS_PASSWORD)) {
            passwordPrompt = PasswordPrompt.Join(channel, wrong = false)
            return
        }
        if (!voice.micPermission || androidx.core.content.ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingJoin = channel to password
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        doJoin(channel, password)
    }

    LaunchedEffect(session) {
        session.events.collect { event ->
            when (event) {
                is SessionEvent.Poked -> snackbar.showSnackbar("${event.from} stupst dich an" + (event.message?.let { ": $it" } ?: ""))
                is SessionEvent.Mention -> if (selectedChat != event.channelId) snackbar.showSnackbar("${event.from} hat dich in #${event.channelName} erwähnt")
                is SessionEvent.Info -> snackbar.showSnackbar(event.message)
                is SessionEvent.Error -> snackbar.showSnackbar(event.message)
                is SessionEvent.Kicked, is SessionEvent.Banned -> Unit
            }
        }
    }
    // Follow the joined channel; open the drawer on first connect so the user can pick a channel.
    LaunchedEffect(state.currentChannelId) {
        state.currentChannelId?.let { selectedChat = it }
    }
    LaunchedEffect(state.status) {
        if (state.status == ConnectionStatus.Connected && selectedChat == null) {
            selectedChat = SERVER_CHAT_ID
            session.openChat(SERVER_CHAT_ID)
            drawer.open()
        } else if (state.status == ConnectionStatus.Connected) {
            selectedChat?.let { id -> runCatching { session.openChat(id) } }
        }
    }
    LaunchedEffect(state.channels.keys) {
        val chat = selectedChat
        if (chat != null && chat != SERVER_CHAT_ID && state.status == ConnectionStatus.Connected && chat !in state.channels) selectedChat = SERVER_CHAT_ID
    }
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }

    val failure = state.failure
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = state.status == ConnectionStatus.Connected,
        drawerContent = {
            ChannelDrawer(
                state = state,
                speaking = voice.speaking,
                selectedChat = selectedChat,
                onOpenChat = { openChat(it) },
                onJoin = { join(it) },
                onChannelMenu = { channelSheet = it },
                onUser = { userSheet = it },
                onCreateChannel = { createChannel = true },
            )
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                when (val chat = selectedChat) {
                                    null -> state.serverName
                                    SERVER_CHAT_ID -> "Server-Chat"
                                    else -> "#" + (state.channels[chat]?.name ?: "")
                                },
                                maxLines = 1,
                            )
                            Text(
                                if (state.status == ConnectionStatus.Connected) state.serverName else state.statusMessage ?: "",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        }
                    },
                    navigationIcon = {
                        if (state.status == ConnectionStatus.Connected) {
                            IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, contentDescription = "Kanäle") }
                        } else {
                            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                        }
                    },
                    actions = {
                        if (state.status == ConnectionStatus.Connected) {
                            IconButton(onClick = { showMembers = true }) { Icon(Icons.Default.People, contentDescription = "Mitglieder") }
                        }
                        IconButton(onClick = { overflow = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Mehr") }
                        DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                            val adminAccess = listOf(
                                Permissions.SERVER_ADMIN_MENU, Permissions.ROLE_MANAGE, Permissions.SERVER_MANAGE_SETTINGS,
                                Permissions.BAN_LIST, Permissions.TOKEN_LIST, Permissions.TOKEN_CREATE,
                            ).any { state.has(it) }
                            if (adminAccess) DropdownMenuItem(text = { Text("Server-Verwaltung") }, onClick = { overflow = false; onAdmin() })
                            if (state.userId != null) DropdownMenuItem(text = { Text("Token einlösen") }, onClick = { overflow = false; redeemToken = true })
                            DropdownMenuItem(text = { Text("Server bearbeiten") }, onClick = { overflow = false; onEditServer(serverId) })
                            DropdownMenuItem(text = { Text("Trennen") }, onClick = { overflow = false; app.sessions.closeActive(); onBack() })
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (state.currentChannelId != null && state.status == ConnectionStatus.Connected) {
                    VoiceBar(
                        state = state,
                        voice = voice,
                        onMute = { session.voice.setMuted(!(voice.muted || voice.deafened)) },
                        onDeafen = { session.voice.setDeafened(!voice.deafened) },
                        onRoute = { session.voice.selectRoute(it) },
                        onLeave = { scope.launch { runCatching { session.leaveChannel() }.onFailure { error(it.message ?: "Fehler") } } },
                        onRequestVoice = { session.requestVoice() },
                        onCancelRequest = { session.cancelVoiceRequest() },
                        onRequestMicPermission = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                when {
                    failure != null -> FailureView(failure, session, onEditServer = { onEditServer(serverId) }, onBack = onBack)
                    state.status != ConnectionStatus.Connected && state.clientId == null -> Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator()
                        Text(state.statusMessage ?: "Verbinde…", modifier = Modifier.padding(16.dp))
                    }
                    else -> Column(Modifier.fillMaxSize()) {
                        if (state.status != ConnectionStatus.Connected) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (!state.hasAdmin && state.userId != null) {
                            Text(
                                "Dieser Server hat noch keinen Admin. Löse das Admin-Token aus dem Server-Log über „Token einlösen“ ein.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                        val chat = selectedChat
                        val channel = chat?.let { state.channels[it] }
                        if (channel != null && channel.isJoinable && channel.id != state.currentChannelId) {
                            JoinBanner(channel.name) { join(channel) }
                        }
                        if (chat != null) {
                            ChatPane(
                                session = session,
                                chatId = chat,
                                state = state,
                                onChannelClick = { openChat(it) },
                                onError = ::error,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    passwordPrompt?.let { prompt ->
        TextInputDialog(
            title = "Passwort für #${prompt.channel.name}",
            label = "Kanalpasswort",
            password = true,
            message = if (prompt is PasswordPrompt.Join && prompt.wrong || prompt is PasswordPrompt.Read && prompt.wrong) "Falsches Passwort." else null,
            confirmLabel = if (prompt is PasswordPrompt.Join) "Beitreten" else "Öffnen",
            onConfirm = { pw -> if (prompt is PasswordPrompt.Join) join(prompt.channel, pw) else openChat(prompt.channel.id, pw) },
            onDismiss = { passwordPrompt = null },
        )
    }
    userSheet?.let { client ->
        UserActionsSheet(session, state.clients[client.id] ?: client, state, onDismiss = { userSheet = null }, onError = ::error)
    }
    channelSheet?.let { channel ->
        ChannelActionsSheet(
            session, state.channels[channel.id] ?: channel, state,
            onJoin = { join(channel) }, onOpenChat = { openChat(channel.id) },
            onDismiss = { channelSheet = null }, onError = ::error,
        )
    }
    if (createChannel) {
        ChannelEditDialog(session, state, existing = null, parentId = null, onError = ::error, onDismiss = { createChannel = false })
    }
    if (redeemToken) {
        TextInputDialog(
            title = "Token einlösen", label = "Token", confirmLabel = "Einlösen",
            onConfirm = { token -> scope.launch { runCatching { session.redeemToken(token) }.onFailure { error(it.message ?: "Ungültiges Token") } } },
            onDismiss = { redeemToken = false },
        )
    }
    if (showMembers) {
        ModalBottomSheet(onDismissRequest = { showMembers = false }) {
            Text("Online (${state.clients.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
            androidx.compose.foundation.lazy.LazyColumn {
                val byChannel = state.clients.values.groupBy { it.channelId?.takeIf { id -> id in state.channels } }
                byChannel.entries.sortedBy { it.key?.let { id -> state.channels[id]?.sortOrder } ?: Int.MAX_VALUE }.forEach { (channelId, clients) ->
                    item(key = "h-$channelId") {
                        Text(
                            channelId?.let { "#" + state.channels[it]?.name } ?: "Nicht in einem Kanal",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                    clients.sortedWith(compareBy({ it.rolePosition ?: Int.MAX_VALUE }, { it.nickname.lowercase() })).forEach { client ->
                        item(key = client.id) { UserRow(client, state, voice.speaking, indent = 0) { showMembers = false; userSheet = client } }
                    }
                }
            }
        }
    }
}

@Composable
private fun FailureView(failure: ConnectFailure, session: ServerSession, onEditServer: () -> Unit, onBack: () -> Unit) {
    var confirmChanged by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (failure) {
            is ConnectFailure.UntrustedCertificate -> {
                Text("Unbekanntes Zertifikat", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Der Server verwendet ein selbst ausgestelltes Zertifikat. Vergleiche den Fingerprint mit dem, den dir der " +
                        "Server-Betreiber nennt (er steht im Server-Log). Nach dem Vertrauen wird nur noch genau dieses Zertifikat akzeptiert.",
                )
                Text(failure.sha256, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { session.trustCertificate(failure.sha256) }, modifier = Modifier.fillMaxWidth()) { Text("Vertrauen und verbinden") }
                OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Abbrechen") }
            }
            is ConnectFailure.CertificateChanged -> {
                Text("Zertifikat geändert!", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.error)
                Text(
                    "Der Server zeigt ein anderes Zertifikat als beim letzten Mal. Das passiert, wenn der Server neu aufgesetzt wurde – " +
                        "oder wenn jemand die Verbindung abfängt. Verbinde dich nur, wenn du sicher bist.",
                )
                Text("Bisher: ${failure.pinned}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                Text("Jetzt: ${failure.sha256}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Nicht verbinden") }
                TextButton(onClick = { confirmChanged = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Neuem Zertifikat vertrauen", color = MaterialTheme.colorScheme.error)
                }
            }
            is ConnectFailure.Rejected -> {
                Text("Verbindung abgelehnt", style = MaterialTheme.typography.headlineSmall)
                Text(failure.message)
                when (failure.code) {
                    "IDENTITY_PROOF_REQUIRED" -> Text("Der Server verlangt einen Identitätsnachweis. Prüfe, ob die richtige Identität eingerichtet ist.")
                    "NICKNAME_REGISTERED", "NICKNAME_TAKEN", "BAD_PASSWORD" -> OutlinedButton(onClick = onEditServer, modifier = Modifier.fillMaxWidth()) {
                        Text("Server-Einstellungen ändern")
                    }
                }
                Button(onClick = { session.connect() }, modifier = Modifier.fillMaxWidth()) { Text("Erneut versuchen") }
            }
            is ConnectFailure.Ended -> {
                Text(failure.message)
                Button(onClick = { session.connect() }, modifier = Modifier.fillMaxWidth()) { Text("Erneut versuchen") }
            }
        }
    }
    if (confirmChanged && failure is ConnectFailure.CertificateChanged) {
        AlertDialog(
            onDismissRequest = { confirmChanged = false },
            title = { Text("Wirklich vertrauen?") },
            text = { Text("Bestätige den neuen Fingerprint beim Server-Betreiber, bevor du fortfährst.") },
            confirmButton = { TextButton(onClick = { confirmChanged = false; session.trustCertificate(failure.sha256) }) { Text("Vertrauen", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmChanged = false }) { Text("Abbrechen") } },
        )
    }
}
