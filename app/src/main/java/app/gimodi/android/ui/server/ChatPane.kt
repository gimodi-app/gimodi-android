package app.gimodi.android.ui.server

import android.content.ClipData
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gimodi.android.session.ChatMessage
import app.gimodi.android.session.ClientInfo
import app.gimodi.android.session.Permissions
import app.gimodi.android.session.SERVER_CHAT_ID
import app.gimodi.android.session.ServerSession
import app.gimodi.android.session.SessionState
import app.gimodi.android.ui.common.formatBytes
import app.gimodi.android.ui.common.formatTimestamp
import app.gimodi.android.ui.theme.parseRoleColor
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient

private val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🎉", "👀", "✅")

/** Image loader that uses the pinned client for this server and a normal client for everything else. */
@Composable
fun rememberSessionImageLoader(session: ServerSession): ImageLoader {
    val context = LocalContext.current
    return remember(session) {
        val external = OkHttpClient()
        val factory = Call.Factory { request ->
            val sameServer = request.url.host.equals(session.address.host, ignoreCase = true) && request.url.port == session.address.port
            (if (sameServer) session.httpClient else external).newCall(request)
        }
        ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory(callFactory = { factory })) }.build()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatPane(
    session: ServerSession,
    chatId: String,
    state: SessionState,
    onChannelClick: (String) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val chats by session.chats.collectAsStateWithLifecycle()
    val typing by session.typing.collectAsStateWithLifecycle()
    val nicknames by session.nicknames.collectAsStateWithLifecycle()
    val chat = chats[chatId]
    val messages = chat?.messages ?: emptyList()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val imageLoader = rememberSessionImageLoader(session)
    val colors = ChatTextColors(
        link = MaterialTheme.colorScheme.primary,
        mention = MaterialTheme.colorScheme.tertiary,
        codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest,
    )

    var input by remember(chatId) { mutableStateOf("") }
    var replyTo by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var editing by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var actionsFor by remember { mutableStateOf<ChatMessage?>(null) }
    var uploadProgress by remember { mutableStateOf<Float?>(null) }

    val joined = chatId == state.currentChannelId
    val isServerChat = chatId == SERVER_CHAT_ID
    val canWrite = if (isServerChat) state.has(Permissions.CHAT_SERVER) else chat?.writeRestricted != true

    // Messages are rendered newest-first in a reversed list; load older ones near the top.
    val reversed = remember(messages) { messages.asReversed() }
    val nearTop by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 } }
    LaunchedEffect(nearTop, reversed.size) {
        if (reversed.isNotEmpty() && nearTop >= reversed.size - 5) session.loadOlder(chatId)
    }
    LaunchedEffect(messages.lastOrNull()?.id) {
        if (listState.firstVisibleItemIndex <= 2) listState.animateScrollToItem(0)
    }

    val uploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            uploadProgress = 0f
            try {
                FileTransfer.upload(context, session, chatId, uri) { uploadProgress = it }
            } catch (e: Exception) {
                onError(e.message ?: "Upload fehlgeschlagen")
            } finally {
                uploadProgress = null
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty()) return
        val encoded = encodeMentions(text, state)
        val edit = editing
        if (edit != null) session.editMessage(edit.id, encoded) else session.sendMessage(chatId, encoded, replyTo?.id)
        input = ""
        replyTo = null
        editing = null
    }

    Column(modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                chat?.readRestricted == true -> CenterNote("Du darfst diesen Chat nicht lesen.")
                chat?.error != null && messages.isEmpty() -> CenterNote(chat.error)
                chat?.loaded == true && messages.isEmpty() -> CenterNote("Noch keine Nachrichten.")
                chat == null || (!chat.loaded && chat.loading) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            LazyColumn(state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
                itemsIndexed(reversed, key = { _, m -> m.id }) { index, message ->
                    val previous = reversed.getOrNull(index + 1)
                    val grouped = previous != null && !previous.isSystemEvent && !message.isSystemEvent &&
                        previous.clientId == message.clientId && previous.userId == message.userId &&
                        message.timestamp - previous.timestamp < 5 * 60_000 && message.replyTo == null
                    MessageRow(
                        message = message,
                        grouped = grouped,
                        session = session,
                        state = state,
                        nicknames = nicknames,
                        colors = colors,
                        pinned = message.id in (chat?.pinned ?: emptySet()),
                        imageLoader = imageLoader,
                        onChannelClick = onChannelClick,
                        onLongPress = { actionsFor = message },
                        onReaction = { emoji -> session.toggleReaction(message, emoji) },
                        onOpenFile = { file ->
                            scope.launch {
                                try {
                                    FileTransfer.downloadAndOpen(context, session, file.absoluteUrl(session.address.httpBase), file.fileId, file.filename, file.mimeType)
                                } catch (e: Exception) {
                                    onError(e.message ?: "Datei konnte nicht geöffnet werden")
                                }
                            }
                        },
                    )
                }
                if (chat?.loading == true && messages.isNotEmpty()) {
                    item { Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) } }
                }
            }
        }

        val typers = typing[chatId].orEmpty().filter { it.clientId != state.clientId }
        if (typers.isNotEmpty()) {
            Text(
                typers.joinToString(", ") { it.nickname } + if (typers.size == 1) " schreibt…" else " schreiben…",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        uploadProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }

        if (canWrite) {
            MentionSuggestions(input, state) { client ->
                input = input.replace(Regex("@([^\\s@]*)$"), "@${client.nickname} ")
            }
            (replyTo ?: editing)?.let { target ->
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        (if (editing != null) "Bearbeiten: " else "Antwort an ${session.displayName(target)}: ") +
                            renderPlainText(target.file?.filename ?: target.content, state, nicknames),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { replyTo = null; if (editing != null) input = ""; editing = null }) { Icon(Icons.Default.Close, contentDescription = "Abbrechen") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                if (joined && !isServerChat) {
                    IconButton(onClick = { uploadLauncher.launch("*/*") }, enabled = uploadProgress == null) {
                        Icon(Icons.Default.AttachFile, contentDescription = "Datei senden")
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        if (it.isNotEmpty()) session.notifyTyping(chatId)
                    },
                    placeholder = { Text(if (isServerChat) "Nachricht an alle" else "Nachricht an #${state.channels[chatId]?.name ?: ""}") },
                    modifier = Modifier.weight(1f).heightIn(max = 160.dp),
                    maxLines = 6,
                )
                IconButton(onClick = ::send, enabled = input.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Senden") }
            }
        } else {
            Text(
                if (isServerChat) "Du darfst im Server-Chat nicht schreiben." else "Du darfst in diesem Kanal nicht schreiben.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )
        }
    }

    actionsFor?.let { message ->
        val mine = (message.userId != null && message.userId == state.userId) || message.clientId == state.clientId
        val canDelete = state.userId != null && (mine || state.has(if (isServerChat) Permissions.CHAT_SERVER_DELETE else Permissions.CHAT_DELETE_ANY))
        val pinned = message.id in (chat?.pinned ?: emptySet())
        ModalBottomSheet(onDismissRequest = { actionsFor = null }) {
            if (!isServerChat && state.userId != null) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    QUICK_REACTIONS.forEach { emoji ->
                        TextButton(onClick = { session.toggleReaction(message, emoji); actionsFor = null }) { Text(emoji, style = MaterialTheme.typography.titleLarge) }
                    }
                }
            }
            if (canWrite && !isServerChat) {
                ListItem(
                    headlineContent = { Text("Antworten") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.Reply, null) },
                    modifier = Modifier.clickable { replyTo = message; editing = null; actionsFor = null },
                )
            }
            ListItem(
                headlineContent = { Text("Text kopieren") },
                leadingContent = { Icon(Icons.Default.ContentCopy, null) },
                modifier = Modifier.clickable {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Nachricht", renderPlainText(message.content, state, nicknames)))) }
                    actionsFor = null
                },
            )
            if (mine && state.userId != null && message.file == null && !isServerChat) {
                ListItem(
                    headlineContent = { Text("Bearbeiten") },
                    leadingContent = { Icon(Icons.Default.Edit, null) },
                    modifier = Modifier.clickable {
                        editing = message
                        replyTo = null
                        input = renderPlainText(message.content, state, nicknames)
                        actionsFor = null
                    },
                )
            }
            if (!isServerChat && state.has(Permissions.CHAT_PIN)) {
                ListItem(
                    headlineContent = { Text(if (pinned) "Lösen" else "Anheften") },
                    leadingContent = { Icon(Icons.Default.PushPin, null) },
                    modifier = Modifier.clickable { session.setPinned(message.id, !pinned); actionsFor = null },
                )
            }
            if (canDelete) {
                ListItem(
                    headlineContent = { Text("Löschen", color = MaterialTheme.colorScheme.error) },
                    leadingContent = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable { session.deleteMessage(chatId, message.id); actionsFor = null },
                )
            }
            Spacer(Modifier.size(24.dp))
        }
    }
}

@Composable
private fun CenterNote(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MentionSuggestions(input: String, state: SessionState, onPick: (ClientInfo) -> Unit) {
    val query = Regex("@([^\\s@]*)$").find(input)?.groupValues?.get(1) ?: return
    val matches = state.clients.values.filter { it.nickname.startsWith(query, ignoreCase = true) && it.id != state.clientId }
        .sortedBy { it.nickname.lowercase() }.take(8)
    if (matches.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        matches.forEach { client -> AssistChip(onClick = { onPick(client) }, label = { Text("@${client.nickname}") }) }
    }
}

@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MessageRow(
    message: ChatMessage,
    grouped: Boolean,
    session: ServerSession,
    state: SessionState,
    nicknames: Map<String, String>,
    colors: ChatTextColors,
    pinned: Boolean,
    imageLoader: ImageLoader,
    onChannelClick: (String) -> Unit,
    onLongPress: () -> Unit,
    onReaction: (String) -> Unit,
    onOpenFile: (app.gimodi.android.session.FileAttachment) -> Unit,
) {
    if (message.isSystemEvent) {
        Text(
            message.content,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        )
        return
    }
    val mentionsMe = (state.userId != null && message.content.contains("@u(${state.userId})")) ||
        (state.clientId != null && message.content.contains("@u(${state.clientId})"))
    Column(
        Modifier.fillMaxWidth()
            .background(if (mentionsMe) MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f) else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = {}, onLongClick = onLongPress)
            .padding(start = 16.dp, end = 16.dp, top = if (grouped) 1.dp else 8.dp, bottom = 1.dp),
    ) {
        if (message.replyTo != null) {
            Text(
                "↪ ${message.replyToNickname ?: "?"}: " + renderPlainText(
                    message.replyToContent?.let { c -> app.gimodi.android.session.FileAttachment.parse(c)?.filename ?: c } ?: "…", state, nicknames,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!grouped) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    session.displayName(message),
                    fontWeight = FontWeight.SemiBold,
                    color = parseRoleColor(message.roleColor) ?: MaterialTheme.colorScheme.onSurface,
                )
                message.badge?.let { badge ->
                    Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(badge, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
                Text(formatTimestamp(message.timestamp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (pinned) Icon(Icons.Default.PushPin, contentDescription = "Angeheftet", modifier = Modifier.size(14.dp))
            }
        }
        val file = message.file
        if (file != null) {
            if (file.isImage) {
                AsyncImage(
                    model = file.absoluteUrl(session.address.httpBase),
                    imageLoader = imageLoader,
                    contentDescription = file.filename,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.padding(top = 4.dp).widthIn(max = 280.dp).heightIn(max = 280.dp).clip(RoundedCornerShape(8.dp)).clickable { onOpenFile(file) },
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(top = 4.dp).clickable { onOpenFile(file) },
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.InsertDriveFile, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(file.filename, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatBytes(file.size), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        } else {
            Text(
                renderChatText(message.content, state, nicknames, colors, onChannelClick),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (message.editedAt != null) {
            Text("(bearbeitet)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        message.linkPreviews.forEach { preview ->
            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(top = 4.dp).fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    preview.siteName?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    preview.title?.let { Text(it, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    preview.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    preview.image?.let { image ->
                        AsyncImage(
                            model = image, imageLoader = imageLoader, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.padding(top = 6.dp).fillMaxWidth().heightIn(max = 160.dp).clip(RoundedCornerShape(6.dp)),
                        )
                    }
                }
            }
        }
        if (message.reactions.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
                message.reactions.forEach { reaction ->
                    FilterChip(
                        selected = reaction.currentUser,
                        onClick = { onReaction(reaction.emoji) },
                        label = { Text("${reaction.emoji} ${reaction.count}") },
                    )
                }
            }
        }
    }
}

@Composable
fun JoinBanner(channelName: String, onJoin: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Du liest #$channelName, ohne im Kanal zu sein.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Button(onClick = onJoin) { Text("Beitreten") }
        }
    }
}
