package app.gimodi.android.session

import android.util.Log
import app.gimodi.android.BuildConfig
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.core.array
import app.gimodi.android.core.bool
import app.gimodi.android.core.int
import app.gimodi.android.core.jsonOf
import app.gimodi.android.core.long
import app.gimodi.android.core.obj
import app.gimodi.android.core.string
import app.gimodi.android.core.stringList
import app.gimodi.android.data.SavedServer
import app.gimodi.android.data.ServerStore
import app.gimodi.android.identity.IdentityStore
import app.gimodi.android.net.CertificateChangedException
import app.gimodi.android.net.ConnectionClosedException
import app.gimodi.android.net.Envelope
import app.gimodi.android.net.GimodiSocket
import app.gimodi.android.net.ServerAddress
import app.gimodi.android.net.ServerErrorException
import app.gimodi.android.net.UnknownCertificateException
import app.gimodi.android.net.findCertificateProblem
import app.gimodi.android.net.trustServer
import app.gimodi.android.voice.VoiceEngine
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient

/**
 * A connection to one Gimodi server: connect/reconnect, protocol state (channels, clients, chats)
 * and all user actions. State is exposed as flows for the UI; voice is delegated to [voice].
 */
class ServerSession(
    initialServer: SavedServer,
    private val identityStore: IdentityStore,
    private val serverStore: ServerStore,
    voiceFactory: (ServerSession) -> VoiceEngine,
    parentScope: CoroutineScope,
) {
    val serverId: String = initialServer.id
    val server: SavedServer get() = serverStore.get(serverId) ?: initialServerSnapshot
    private val initialServerSnapshot = initialServer
    val address: ServerAddress = ServerAddress.parse(initialServer.address)

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob())

    private val _state = MutableStateFlow(SessionState(serverName = initialServer.displayName))
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _chats = MutableStateFlow<Map<String, ChannelChat>>(emptyMap())
    val chats: StateFlow<Map<String, ChannelChat>> = _chats.asStateFlow()

    private val _typing = MutableStateFlow<Map<String, List<TypingUser>>>(emptyMap())
    val typing: StateFlow<Map<String, List<TypingUser>>> = _typing.asStateFlow()

    /** userId → nickname for authors that are not online. */
    private val _nicknames = MutableStateFlow<Map<String, String>>(emptyMap())
    val nicknames: StateFlow<Map<String, String>> = _nicknames.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    @Volatile private var socket: GimodiSocket? = null
    @Volatile var httpClient: OkHttpClient = buildHttpClient(initialServer.certificateSha256)
        private set
    private var connectionJob: Job? = null
    @Volatile private var stopRequested = false
    private val subscriptions = mutableSetOf<String>()
    private val channelPasswords = mutableMapOf<String, String>()
    private var lastTypingSent = 0L
    private val pendingNicknameLookups = mutableSetOf<String>()

    val voice: VoiceEngine = voiceFactory(this)

    init {
        scope.launch {
            while (isActive) {
                delay(1000)
                val now = System.currentTimeMillis()
                _typing.update { map -> map.mapValues { (_, users) -> users.filter { it.until > now } }.filterValues { it.isNotEmpty() } }
            }
        }
    }

    // ---------------------------------------------------------------- connection

    fun connect() {
        if (connectionJob?.isActive == true) return
        stopRequested = false
        connectionJob = scope.launch { connectionLoop() }
    }

    /** Retries immediately if the session is waiting for a reconnect. */
    fun reconnectNow() {
        if (stopRequested) return
        if (connectionJob?.isActive != true) connect()
    }

    /** Trusts [sha256] for this server and reconnects. */
    fun trustCertificate(sha256: String) {
        serverStore.update(serverId) { it.copy(certificateSha256 = sha256) }
        httpClient = buildHttpClient(sha256)
        _state.update { it.copy(failure = null) }
        connect()
    }

    fun disconnect() {
        stopRequested = true
        scope.launch { voice.stop() }
        connectionJob?.cancel()
        socket?.close()
        socket = null
        _state.update { it.copy(status = ConnectionStatus.Disconnected, statusMessage = "Getrennt") }
    }

    fun close() {
        disconnect()
        voice.release()
        scope.cancel()
    }

    private suspend fun connectionLoop() {
        var attempt = 0
        while (scope.isActive && !stopRequested) {
            val reconnecting = attempt > 0 || _state.value.clientId != null
            _state.update {
                it.copy(
                    status = if (reconnecting) ConnectionStatus.Reconnecting else ConnectionStatus.Connecting,
                    statusMessage = if (reconnecting) "Verbindung wird wiederhergestellt…" else "Verbinde…",
                    failure = null,
                )
            }
            val previousChannel = _state.value.currentChannelId ?: if (reconnecting) server.lastChannelId else null
            var retry = true
            try {
                val socket = GimodiSocket(httpClient, address.webSocketUrl, scope)
                this.socket = socket
                socket.open()
                handshake(socket)
                attempt = 0
                afterConnect(previousChannel, reconnecting)
                for (event in socket.events) {
                    try {
                        handleEvent(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "event ${event.type} failed", e)
                    }
                }
                val reason = socket.closed.await()
                retry = _state.value.failure == null
                if (retry) _state.update { it.copy(statusMessage = reason.message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerErrorException) {
                retry = handleConnectError(e, reconnecting)
            } catch (e: Exception) {
                val certProblem = e.findCertificateProblem()
                if (certProblem != null) {
                    val failure = when (certProblem) {
                        is UnknownCertificateException -> ConnectFailure.UntrustedCertificate(certProblem.sha256, certProblem.subject)
                        is CertificateChangedException -> ConnectFailure.CertificateChanged(certProblem.sha256, certProblem.pinned)
                        else -> ConnectFailure.Ended(certProblem.message ?: "Zertifikatsfehler")
                    }
                    _state.update { it.copy(status = ConnectionStatus.Disconnected, failure = failure, statusMessage = failure.message) }
                    retry = false
                } else {
                    _state.update { it.copy(statusMessage = (e as? ConnectionClosedException)?.message ?: e.message ?: "Verbindungsfehler") }
                }
            } finally {
                socket?.close()
                socket = null
            }
            scope.launch { voice.stop() }
            if (!retry || stopRequested) {
                _state.update { it.copy(status = ConnectionStatus.Disconnected) }
                return
            }
            _state.update { it.copy(status = ConnectionStatus.Reconnecting, clientId = null) }
            val backoff = (1000L shl attempt.coerceAtMost(5)).coerceAtMost(30_000L)
            attempt++
            delay(backoff)
        }
    }

    /** Returns true if the error is worth retrying. */
    private fun handleConnectError(e: ServerErrorException, reconnecting: Boolean): Boolean {
        val retryable = reconnecting && e.code == "NICKNAME_TAKEN"
        if (!retryable) {
            _state.update {
                it.copy(status = ConnectionStatus.Disconnected, failure = ConnectFailure.Rejected(e.code, e.message ?: e.code), statusMessage = e.message)
            }
        }
        return retryable
    }

    private suspend fun handshake(socket: GimodiSocket) {
        val identity = identityStore.identity.value
        var signature: String? = null
        if (identity != null) {
            signature = try {
                val challenge = socket.request("server:auth-challenge").data
                challenge.string("nonce")?.let { identityStore.signProof(it, address.proofHost) }
            } catch (_: ServerErrorException) {
                null
            }
        }
        val saved = server
        val welcome = socket.request(
            "server:connect",
            jsonOf(
                "nickname" to saved.nickname,
                "password" to saved.password,
                "clientVersion" to "android-${BuildConfig.VERSION_NAME}",
                "publicKey" to identity?.publicKeyArmored,
                "signature" to signature,
                "mode" to "full",
            ).withoutNulls(),
        )
        applyWelcome(welcome.data)
    }

    private fun applyWelcome(data: JsonObject) {
        val channels = data.array("channels")?.mapNotNull { (it as? JsonObject)?.decodeChannel() } ?: emptyList()
        val clients = data.array("clients")?.mapNotNull { (it as? JsonObject)?.decodeClient() } ?: emptyList()
        _state.update {
            it.copy(
                status = ConnectionStatus.Connected,
                statusMessage = null,
                failure = null,
                serverName = data.string("serverName") ?: it.serverName,
                serverVersion = data.string("serverVersion"),
                iconHash = data.string("iconHash"),
                protocolVersion = data.int("protocolVersion") ?: 1,
                features = data.stringList("features").toSet(),
                clientId = data.string("clientId"),
                userId = data.string("userId"),
                permissions = data.stringList("permissions").toSet(),
                identityVerified = data.bool("identityVerified") ?: false,
                hasAdmin = data.bool("hasAdmin") ?: true,
                maxFileSize = data.long("maxFileSize"),
                channels = channels.associateBy { c -> c.id },
                clients = clients.associateBy { c -> c.id },
                currentChannelId = null,
                voiceGranted = data.stringList("voiceGrantedClients").toSet(),
                voiceRequests = data.stringList("voiceRequestClients").toSet(),
            )
        }
        rememberNicknames(clients)
        serverStore.update(serverId) { it.copy(serverName = data.string("serverName"), iconHash = data.string("iconHash")) }
    }

    private suspend fun afterConnect(previousChannel: String?, reconnecting: Boolean) {
        if (previousChannel != null && reconnecting && _state.value.channels[previousChannel]?.isJoinable == true) {
            runCatching { joinChannel(previousChannel, channelPasswords[previousChannel]) }
        }
        val resubscribe = synchronized(subscriptions) { subscriptions.toList() }
        for (channelId in resubscribe) {
            if (channelId != _state.value.currentChannelId) runCatching { subscribe(channelId) }
        }
        _chats.value.keys.forEach { channelId -> refreshHistory(channelId) }
    }

    // ---------------------------------------------------------------- requests

    suspend fun request(type: String, data: JsonObject = JsonObject(emptyMap())): Envelope {
        val socket = socket ?: throw ConnectionClosedException("Nicht verbunden")
        return socket.request(type, data)
    }

    fun send(type: String, data: JsonObject = JsonObject(emptyMap())) {
        socket?.send(type, data)
    }

    fun hasFeature(feature: String) = feature in _state.value.features

    private fun launchAction(block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _events.tryEmit(SessionEvent.Error(e.message ?: "Fehler"))
        }
    }

    // ---------------------------------------------------------------- channels

    /** Joins a channel (voice + chat). Throws [ServerErrorException], e.g. BAD_PASSWORD. */
    suspend fun joinChannel(channelId: String, password: String? = null) {
        voice.stop()
        val reply = request("channel:join", jsonOf("channelId" to channelId, "password" to password).withoutNulls())
        if (password != null) channelPasswords[channelId] = password
        applyJoined(reply.data)
    }

    suspend fun leaveChannel() {
        voice.stop()
        request("channel:leave")
        _state.update { s ->
            val me = s.clientId
            s.copy(currentChannelId = null, clients = me?.let { s.clients.updateClient(it) { c -> c.copy(channelId = null) } } ?: s.clients)
        }
        serverStore.update(serverId) { it.copy(lastChannelId = null) }
    }

    private suspend fun applyJoined(data: JsonObject) {
        val channelId = data.string("channelId") ?: return
        val members = data.array("clients")?.mapNotNull { it as? JsonObject } ?: emptyList()
        _state.update { s ->
            var clients = s.clients
            for (m in members) {
                val id = m.string("id") ?: continue
                clients = clients.updateClient(id) { c -> c.copy(channelId = channelId) }
            }
            s.clientId?.let { me -> clients = clients.updateClient(me) { c -> c.copy(channelId = channelId) } }
            val moderated = data.bool("moderated") ?: false
            s.copy(
                currentChannelId = channelId,
                clients = clients,
                voiceGranted = if (moderated) s.voiceGranted + data.stringList("voiceGranted") else s.voiceGranted,
                voiceRequests = if (moderated) s.voiceRequests + data.stringList("voiceRequests") else s.voiceRequests,
            )
        }
        updateChat(channelId) {
            it.copy(readRestricted = data.bool("readRestricted") ?: false, writeRestricted = data.bool("writeRestricted") ?: false)
        }
        serverStore.update(serverId) { it.copy(lastChannelId = channelId) }
        refreshHistory(channelId)
        startVoice()
    }

    private fun startVoice() {
        val s = _state.value
        val channelId = s.currentChannelId ?: return
        scope.launch { voice.start(channelId, s.canSpeak) }
    }

    suspend fun createChannel(
        name: String,
        type: String = "channel",
        parentId: String? = null,
        password: String? = null,
        maxUsers: Int? = null,
        description: String? = null,
        moderated: Boolean = false,
        temporary: Boolean = false,
    ) {
        request(
            "channel:create",
            jsonOf(
                "name" to name, "type" to type, "parentId" to parentId, "password" to password?.ifEmpty { null },
                "maxUsers" to maxUsers, "description" to description, "moderated" to moderated, "temporary" to temporary,
            ).withoutNulls(),
        ).data.obj("channel")?.decodeChannel()?.let { channel -> _state.update { it.copy(channels = it.channels + (channel.id to channel)) } }
    }

    /** Partial channel update; only the given keys are sent (null values mean "remove"). */
    fun updateChannel(channelId: String, changes: Map<String, Any?>) {
        send("channel:update", jsonOf("channelId" to channelId, *changes.toList().toTypedArray()))
    }

    fun deleteChannel(channelId: String) = send("channel:delete", jsonOf("channelId" to channelId))

    // ---------------------------------------------------------------- chat

    /** Makes a channel chat readable without joining it. */
    suspend fun openChat(channelId: String, password: String? = null) {
        if (channelId == SERVER_CHAT_ID) {
            if (_chats.value[SERVER_CHAT_ID]?.loaded != true) refreshHistory(SERVER_CHAT_ID)
            return
        }
        if (channelId != _state.value.currentChannelId) {
            if (password != null) channelPasswords[channelId] = password
            subscribe(channelId)
        }
        if (_chats.value[channelId]?.loaded != true) refreshHistory(channelId)
    }

    fun closeChat(channelId: String) {
        if (channelId == SERVER_CHAT_ID || channelId == _state.value.currentChannelId) return
        synchronized(subscriptions) { subscriptions.remove(channelId) }
        send("chat:unsubscribe", jsonOf("channelId" to channelId))
    }

    private suspend fun subscribe(channelId: String) {
        val reply = request("chat:subscribe", jsonOf("channelId" to channelId, "password" to channelPasswords[channelId]).withoutNulls())
        synchronized(subscriptions) { subscriptions.add(channelId) }
        updateChat(channelId) {
            it.copy(readRestricted = reply.data.bool("readRestricted") ?: false, writeRestricted = reply.data.bool("writeRestricted") ?: false)
        }
    }

    private fun refreshHistory(channelId: String) {
        scope.launch {
            updateChat(channelId) { it.copy(loading = true, error = null) }
            try {
                val (messages, pinned) = fetchHistory(channelId, before = null)
                updateChat(channelId) { chat ->
                    chat.copy(
                        messages = mergeMessages(chat.messages, messages),
                        loading = false,
                        loaded = true,
                        hasMore = messages.size >= HISTORY_PAGE,
                        pinned = pinned ?: chat.pinned,
                    )
                }
                resolveUnknownAuthors(messages)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateChat(channelId) { it.copy(loading = false, loaded = true, error = (e as? ServerErrorException)?.message ?: e.message) }
            }
        }
    }

    fun loadOlder(channelId: String) {
        val chat = _chats.value[channelId] ?: return
        if (chat.loading || !chat.hasMore) return
        val oldest = chat.messages.firstOrNull()?.timestamp ?: return
        scope.launch {
            updateChat(channelId) { it.copy(loading = true) }
            try {
                val (messages, _) = fetchHistory(channelId, before = oldest)
                updateChat(channelId) { it.copy(messages = mergeMessages(it.messages, messages), loading = false, hasMore = messages.size >= HISTORY_PAGE) }
                resolveUnknownAuthors(messages)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateChat(channelId) { it.copy(loading = false, error = e.message) }
            }
        }
    }

    private suspend fun fetchHistory(channelId: String, before: Long?): Pair<List<ChatMessage>, Set<String>?> {
        if (channelId == SERVER_CHAT_ID) {
            val reply = request("chat:server-history", jsonOf("before" to before, "limit" to HISTORY_PAGE).withoutNulls())
            return reply.data.array("messages").toMessages() to null
        }
        val reply = request(
            "chat:history",
            jsonOf("channelId" to channelId, "before" to before, "limit" to HISTORY_PAGE, "password" to channelPasswords[channelId]).withoutNulls(),
        )
        val pinned = reply.data.array("pinnedMessageIds")?.let { reply.data.stringList("pinnedMessageIds").toSet() }
        return reply.data.array("messages").toMessages().map { it.copy(channelId = channelId) } to pinned
    }

    fun sendMessage(channelId: String, content: String, replyTo: String? = null) = launchAction {
        val text = content.trim()
        if (text.isEmpty()) return@launchAction
        require(text.length <= MAX_MESSAGE_LENGTH) { "Nachricht zu lang (max. $MAX_MESSAGE_LENGTH Zeichen)" }
        if (channelId == SERVER_CHAT_ID) {
            requestOrSilent("chat:server-send", jsonOf("content" to text))
        } else {
            requestOrSilent("chat:send", jsonOf("channelId" to channelId, "content" to text, "replyTo" to replyTo).withoutNulls())
        }
    }

    /** Sends a request whose success has no reply; only errors come back within a short window. */
    private suspend fun requestOrSilent(type: String, data: JsonObject) {
        try {
            socket?.request(type, data, 2.seconds)
        } catch (e: ConnectionClosedException) {
            if (socket == null) throw e
        }
    }

    fun editMessage(messageId: String, newContent: String) = launchAction {
        request("chat:edit", jsonOf("messageId" to messageId, "newContent" to newContent.trim()))
    }

    fun deleteMessage(channelId: String, messageId: String) = launchAction {
        if (channelId == SERVER_CHAT_ID) request("chat:server-delete", jsonOf("messageId" to messageId))
        else request("chat:delete", jsonOf("messageId" to messageId))
    }

    fun toggleReaction(message: ChatMessage, emoji: String) = launchAction {
        val mine = message.reactions.any { it.emoji == emoji && it.currentUser }
        requestOrSilent(if (mine) "chat:unreact" else "chat:react", jsonOf("messageId" to message.id, "emoji" to emoji))
    }

    fun setPinned(messageId: String, pinned: Boolean) = launchAction {
        requestOrSilent(if (pinned) "chat:pin-message" else "chat:unpin-message", jsonOf("messageId" to messageId))
    }

    fun notifyTyping(channelId: String) {
        if (channelId == SERVER_CHAT_ID) return
        val now = System.currentTimeMillis()
        if (now - lastTypingSent < 2000) return
        lastTypingSent = now
        send("chat:typing", jsonOf("channelId" to channelId))
    }

    /** Returns the headers authorizing an HTTP upload (token if supported, client id otherwise). */
    suspend fun uploadAuthHeaders(purpose: String, channelId: String? = null): Map<String, String> {
        if (hasFeature("upload-token")) {
            val reply = request("file:upload-token", jsonOf("purpose" to purpose, "channelId" to channelId).withoutNulls())
            return mapOf("X-Upload-Token" to (reply.data.string("token") ?: error("Kein Upload-Token")))
        }
        return mapOf("X-Client-Id" to (_state.value.clientId ?: error("Nicht verbunden")))
    }

    // ---------------------------------------------------------------- voice moderation

    fun requestVoice() = launchAction { request("voice:request") }

    fun cancelVoiceRequest() = launchAction { request("voice:cancel-request") }

    // ---------------------------------------------------------------- admin helpers

    fun kick(clientId: String, reason: String?) = launchAction { request("admin:kick", jsonOf("clientId" to clientId, "reason" to reason).withoutNulls()) }

    fun ban(clientId: String, reason: String?, durationSeconds: Long) = launchAction {
        request("admin:ban", jsonOf("clientId" to clientId, "reason" to reason, "duration" to durationSeconds).withoutNulls())
    }

    fun poke(clientId: String, message: String?) = launchAction { request("admin:poke", jsonOf("clientId" to clientId, "message" to message).withoutNulls()) }

    fun moveUser(clientId: String, channelId: String) = launchAction { request("admin:move-user", jsonOf("clientId" to clientId, "channelId" to channelId)) }

    fun grantVoice(clientId: String) = launchAction { request("admin:grant-voice", jsonOf("clientId" to clientId)) }

    fun revokeVoice(clientId: String) = launchAction { request("admin:revoke-voice", jsonOf("clientId" to clientId)) }

    suspend fun userInfo(clientId: String): UserDetails =
        GimodiJson.decodeFromJsonElement(UserDetails.serializer(), request("user:get-info", jsonOf("clientId" to clientId)).data)

    suspend fun redeemToken(token: String) {
        val reply = request("token:redeem", jsonOf("token" to token.trim()))
        _state.update { it.copy(permissions = reply.data.stringList("permissions").toSet(), hasAdmin = true) }
        _events.tryEmit(SessionEvent.Info("Token eingelöst: Rolle ${reply.data.string("role") ?: ""}"))
    }

    // ---------------------------------------------------------------- events

    private suspend fun handleEvent(event: Envelope) {
        val d = event.data
        when (event.type) {
            "server:client-joined" -> {
                if (d.bool("observe") == true) return
                val id = d.string("clientId") ?: return
                val client = ClientInfo(
                    id = id, userId = d.string("userId"), nickname = d.string("nickname") ?: "", channelId = d.string("channelId"),
                    badge = d.string("badge"), roleColor = d.string("roleColor"), rolePosition = d.int("rolePosition"), fingerprint = d.string("fingerprint"),
                )
                _state.update { it.copy(clients = it.clients + (id to client)) }
                rememberNicknames(listOf(client))
            }
            "server:client-left" -> {
                val id = d.string("clientId") ?: return
                voice.onPeerGone(id)
                _state.update { it.copy(clients = it.clients - id, voiceGranted = it.voiceGranted - id, voiceRequests = it.voiceRequests - id) }
            }
            "server:client-moved" -> {
                val id = d.string("clientId") ?: return
                val to = d.string("toChannelId")
                _state.update { it.copy(clients = it.clients.updateClient(id) { c -> c.copy(channelId = to) }) }
            }
            "server:kicked" -> endSession(SessionEvent.Kicked(d.string("reason") ?: "Vom Server geworfen"), "KICKED")
            "server:banned" -> endSession(SessionEvent.Banned(d.string("reason") ?: "Gebannt"), "BANNED")
            "server:shutdown" -> _state.update { it.copy(statusMessage = d.string("reason") ?: "Server wird heruntergefahren") }
            "server:poked" -> _events.tryEmit(SessionEvent.Poked(d.string("fromNickname") ?: "?", d.string("message")))
            "server:permissions-changed" -> {
                _state.update { it.copy(permissions = d.stringList("permissions").toSet()) }
                if (_state.value.currentChannelId != null) voice.setCanSpeak(_state.value.canSpeak)
            }
            "server:admin-changed" -> {
                val id = d.string("clientId") ?: return
                _state.update { s ->
                    s.copy(clients = s.clients.updateClient(id) { c ->
                        c.copy(
                            badge = d.string("badge"),
                            roleColor = if (d.containsKey("roleColor")) d.string("roleColor") else c.roleColor,
                            rolePosition = if (d.containsKey("rolePosition")) d.int("rolePosition") else c.rolePosition,
                        )
                    })
                }
            }
            "role:color-changed" -> {
                val userIds = d.stringList("userIds").toSet()
                val color = d.string("roleColor")
                _state.update { s -> s.copy(clients = s.clients.mapValues { (_, c) -> if (c.userId in userIds) c.copy(roleColor = color) else c }) }
            }
            "server:icon-changed" -> _state.update { it.copy(iconHash = d.string("hash")) }
            "channel:joined" -> {
                voice.stop()
                applyJoined(d)
                _events.tryEmit(SessionEvent.Info("Du wurdest in einen anderen Kanal verschoben"))
            }
            "channel:user-joined" -> {
                val id = d.string("clientId") ?: return
                val channelId = d.string("channelId")
                _state.update { s ->
                    val existing = s.clients[id] ?: ClientInfo(id = id, userId = d.string("userId"), nickname = d.string("nickname") ?: "")
                    s.copy(clients = s.clients + (id to existing.copy(channelId = channelId)))
                }
            }
            "channel:user-left" -> {
                val id = d.string("clientId") ?: return
                voice.onPeerGone(id)
                _state.update { s ->
                    s.copy(
                        clients = s.clients.updateClient(id) { c -> if (c.channelId == d.string("channelId")) c.copy(channelId = null) else c },
                        voiceGranted = s.voiceGranted - id,
                        voiceRequests = s.voiceRequests - id,
                    )
                }
            }
            "channel:created" -> d.obj("channel")?.decodeChannel()?.let { ch -> _state.update { it.copy(channels = it.channels + (ch.id to ch)) } }
            "channel:updated" -> handleChannelUpdated(d)
            "channel:deleted" -> {
                val id = d.string("channelId") ?: return
                _state.update { it.copy(channels = it.channels - id) }
                synchronized(subscriptions) { subscriptions.remove(id) }
            }
            "channel:voice-requested" -> d.string("clientId")?.let { id -> _state.update { it.copy(voiceRequests = it.voiceRequests + id) } }
            "channel:voice-request-cancelled" -> d.string("clientId")?.let { id -> _state.update { it.copy(voiceRequests = it.voiceRequests - id) } }
            "channel:voice-granted" -> d.string("clientId")?.let { id ->
                _state.update { it.copy(voiceGranted = it.voiceGranted + id, voiceRequests = it.voiceRequests - id) }
                if (id == _state.value.clientId) voice.setCanSpeak(true)
            }
            "channel:voice-revoked" -> d.string("clientId")?.let { id ->
                _state.update { it.copy(voiceGranted = it.voiceGranted - id) }
                if (id == _state.value.clientId) voice.setCanSpeak(_state.value.canSpeak) else voice.onPeerMicClosed(id)
            }
            "chat:receive" -> d.decodeMessage()?.let { onChatMessage(it) }
            "chat:server-receive" -> d.decodeMessage()?.let { msg ->
                updateChat(SERVER_CHAT_ID) { it.copy(messages = mergeMessages(it.messages, listOf(msg))) }
            }
            "chat:server-deleted" -> d.string("messageId")?.let { id -> updateChat(SERVER_CHAT_ID) { c -> c.copy(messages = c.messages.filterNot { it.id == id }) } }
            "chat:message-edited" -> {
                val id = d.string("messageId") ?: return
                val channelId = d.string("channelId") ?: return
                updateMessage(channelId, id) { it.copy(content = d.string("newContent") ?: it.content, editedAt = d.long("editedAt")) }
            }
            "chat:deleted" -> {
                val id = d.string("messageId") ?: return
                val channelId = d.string("channelId") ?: return
                updateChat(channelId) { c -> c.copy(messages = c.messages.filterNot { it.id == id }, pinned = c.pinned - id) }
            }
            "chat:reaction-update" -> {
                val id = d.string("messageId") ?: return
                val reactions = d.array("reactions")?.mapNotNull {
                    runCatching { GimodiJson.decodeFromJsonElement(Reaction.serializer(), it) }.getOrNull()
                } ?: emptyList()
                _chats.update { chats -> chats.mapValues { (_, c) -> c.copy(messages = c.messages.map { m -> if (m.id == id) m.copy(reactions = reactions) else m }) } }
            }
            "chat:message-pinned" -> d.string("channelId")?.let { ch -> d.string("messageId")?.let { id -> updateChat(ch) { it.copy(pinned = it.pinned + id) } } }
            "chat:message-unpinned" -> d.string("channelId")?.let { ch -> d.string("messageId")?.let { id -> updateChat(ch) { it.copy(pinned = it.pinned - id) } } }
            "chat:link-preview" -> {
                val id = d.string("messageId") ?: return
                val channelId = d.string("channelId") ?: return
                val previews = d.array("previews")?.mapNotNull { runCatching { GimodiJson.decodeFromJsonElement(LinkPreview.serializer(), it) }.getOrNull() } ?: emptyList()
                updateMessage(channelId, id) { it.copy(linkPreviews = previews) }
            }
            "chat:preview-removed" -> d.string("channelId")?.let { ch -> d.string("messageId")?.let { id -> updateMessage(ch, id) { it.copy(linkPreviews = emptyList()) } } }
            "chat:typing" -> {
                val channelId = d.string("channelId") ?: return
                val clientId = d.string("clientId") ?: return
                val user = TypingUser(clientId, d.string("nickname") ?: "", System.currentTimeMillis() + 3000)
                _typing.update { map -> map + (channelId to ((map[channelId] ?: emptyList()).filterNot { it.clientId == clientId } + user)) }
            }
            "chat:cleared" -> d.string("channelId")?.let { ch -> updateChat(ch) { it.copy(messages = emptyList(), pinned = emptySet()) } }
            "chat:purged" -> {
                val clientId = d.string("clientId")
                val userId = d.string("userId")
                _chats.update { chats ->
                    chats.mapValues { (_, c) ->
                        c.copy(messages = c.messages.filterNot { m -> (clientId != null && m.clientId == clientId) || (userId != null && m.userId == userId) })
                    }
                }
            }
            "voice:consume" -> voice.onConsume(d)
            "voice:mute-state-changed" -> {
                val id = d.string("clientId") ?: return
                _state.update { it.copy(clients = it.clients.updateClient(id) { c -> c.copy(muted = d.bool("muted") ?: c.muted, deafened = d.bool("deafened") ?: c.deafened) }) }
            }
            "screen:stopped", "webcam:stopped" -> d.string("clientId")?.let { voice.onPeerMediaStopped(it, event.type.startsWith("screen")) }
            "server:error" -> d.string("message")?.let { _events.tryEmit(SessionEvent.Error(it)) }
        }
    }

    private fun handleChannelUpdated(d: JsonObject) {
        val channel = d.obj("channel")?.decodeChannel()
        if (channel != null) {
            val before = _state.value.channels[channel.id]
            _state.update { it.copy(channels = it.channels + (channel.id to channel)) }
            if (channel.id == _state.value.currentChannelId && before?.moderated != channel.moderated) {
                if (!channel.moderated) _state.update { it.copy(voiceGranted = emptySet(), voiceRequests = emptySet()) }
                voice.setCanSpeak(_state.value.canSpeak)
            }
            return
        }
        val id = d.string("channelId") ?: return
        val updates = d.obj("updates") ?: return
        _state.update { s ->
            val existing = s.channels[id] ?: return@update s
            s.copy(channels = s.channels + (id to existing.copy(isDefault = updates.bool("isDefault") ?: existing.isDefault)))
        }
    }

    private fun onChatMessage(message: ChatMessage) {
        val channelId = message.channelId ?: return
        message.userId?.let { uid -> message.nickname?.let { nick -> _nicknames.update { it + (uid to nick) } } }
        updateChat(channelId) { it.copy(messages = mergeMessages(it.messages, listOf(message))) }
        _typing.update { map -> map + (channelId to (map[channelId] ?: emptyList()).filterNot { it.clientId == message.clientId }) }
        val s = _state.value
        val mentioned = (s.userId != null && message.content.contains("@u(${s.userId})")) ||
            (s.clientId != null && message.content.contains("@u(${s.clientId})"))
        if (mentioned && message.clientId != s.clientId) {
            _events.tryEmit(SessionEvent.Mention(channelId, s.channels[channelId]?.name ?: "", message.nickname ?: "?", message.content))
        }
    }

    private fun endSession(event: SessionEvent, code: String) {
        _events.tryEmit(event)
        val message = when (event) {
            is SessionEvent.Kicked -> "Vom Server geworfen: ${event.reason}"
            is SessionEvent.Banned -> "Gebannt: ${event.reason}"
            else -> code
        }
        stopRequested = true
        _state.update { it.copy(failure = ConnectFailure.Rejected(code, message), statusMessage = message) }
    }

    // ---------------------------------------------------------------- helpers

    fun displayName(message: ChatMessage): String {
        message.nickname?.let { return it }
        val s = _state.value
        message.clientId?.let { s.clients[it]?.nickname }?.let { return it }
        message.userId?.let { uid -> s.clients.values.firstOrNull { it.userId == uid }?.nickname ?: _nicknames.value[uid] }?.let { return it }
        return "[Anonym]"
    }

    private fun rememberNicknames(clients: Collection<ClientInfo>) {
        val known = clients.mapNotNull { c -> c.userId?.let { it to c.nickname } }
        if (known.isNotEmpty()) _nicknames.update { it + known }
    }

    private fun resolveUnknownAuthors(messages: List<ChatMessage>) {
        val known = _nicknames.value.keys + _state.value.clients.values.mapNotNull { it.userId }
        val unknown = messages.mapNotNull { it.userId }.filter { it !in known }.toSet()
        val toFetch = synchronized(pendingNicknameLookups) { (unknown - pendingNicknameLookups).also { pendingNicknameLookups.addAll(it) } }
        if (toFetch.isEmpty()) return
        scope.launch {
            try {
                val reply = request("user:get-nicknames", jsonOf("userIds" to toFetch.toList()))
                val map = reply.data.obj("nicknames")?.mapValues { (it.value as? JsonPrimitive)?.content ?: "" } ?: emptyMap()
                _nicknames.update { it + map }
            } catch (_: Exception) {
            } finally {
                synchronized(pendingNicknameLookups) { pendingNicknameLookups.removeAll(toFetch) }
            }
        }
    }

    private fun updateChat(channelId: String, transform: (ChannelChat) -> ChannelChat) {
        _chats.update { it + (channelId to transform(it[channelId] ?: ChannelChat())) }
    }

    private fun updateMessage(channelId: String, messageId: String, transform: (ChatMessage) -> ChatMessage) {
        updateChat(channelId) { c -> c.copy(messages = c.messages.map { if (it.id == messageId) transform(it) else it }) }
    }

    private fun buildHttpClient(pin: String?): OkHttpClient = OkHttpClient.Builder()
        .trustServer(pin)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(0, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val TAG = "GimodiSession"
        const val HISTORY_PAGE = 50
        const val MAX_MESSAGE_LENGTH = 4000

        fun mergeMessages(existing: List<ChatMessage>, incoming: List<ChatMessage>): List<ChatMessage> {
            if (incoming.isEmpty()) return existing
            val byId = LinkedHashMap<String, ChatMessage>(existing.size + incoming.size)
            existing.forEach { byId[it.id] = it }
            incoming.forEach { msg ->
                val old = byId[msg.id]
                byId[msg.id] = if (old != null) {
                    msg.copy(
                        nickname = msg.nickname ?: old.nickname,
                        reactions = msg.reactions.ifEmpty { old.reactions },
                        linkPreviews = msg.linkPreviews.ifEmpty { old.linkPreviews },
                    )
                } else msg
            }
            return byId.values.sortedBy { it.timestamp }
        }
    }
}

private fun Map<String, ClientInfo>.updateClient(id: String, transform: (ClientInfo) -> ClientInfo): Map<String, ClientInfo> {
    val existing = this[id] ?: return this
    return this + (id to transform(existing))
}

private fun JsonArray?.toMessages(): List<ChatMessage> = this?.mapNotNull { (it as? JsonObject)?.decodeMessage() } ?: emptyList()

/** Removes keys whose value is JSON null, for requests where the server treats "absent" differently from null. */
fun JsonObject.withoutNulls(): JsonObject = JsonObject(filterValues { it !is kotlinx.serialization.json.JsonNull })
