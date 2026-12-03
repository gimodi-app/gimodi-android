package app.gimodi.android.session

enum class ConnectionStatus { Connecting, Connected, Reconnecting, Disconnected }

/** Why a connection attempt stopped for good (no automatic retry). */
sealed interface ConnectFailure {
    val message: String

    data class UntrustedCertificate(val sha256: String, val subject: String) : ConnectFailure {
        override val message = "Unbekanntes Server-Zertifikat"
    }

    data class CertificateChanged(val sha256: String, val pinned: String) : ConnectFailure {
        override val message = "Das Zertifikat des Servers hat sich geändert"
    }

    data class Rejected(val code: String, override val message: String) : ConnectFailure

    data class Ended(override val message: String) : ConnectFailure
}

data class SessionState(
    val status: ConnectionStatus = ConnectionStatus.Connecting,
    val statusMessage: String? = null,
    val failure: ConnectFailure? = null,
    val serverName: String = "",
    val serverVersion: String? = null,
    val iconHash: String? = null,
    val protocolVersion: Int = 1,
    val features: Set<String> = emptySet(),
    val clientId: String? = null,
    val userId: String? = null,
    val permissions: Set<String> = emptySet(),
    val identityVerified: Boolean = false,
    val hasAdmin: Boolean = true,
    val maxFileSize: Long? = null,
    val channels: Map<String, ChannelInfo> = emptyMap(),
    val clients: Map<String, ClientInfo> = emptyMap(),
    val currentChannelId: String? = null,
    val voiceGranted: Set<String> = emptySet(),
    val voiceRequests: Set<String> = emptySet(),
) {
    fun has(permission: String) = permission in permissions

    val me: ClientInfo? get() = clientId?.let { clients[it] }

    val currentChannel: ChannelInfo? get() = currentChannelId?.let { channels[it] }

    fun membersOf(channelId: String): List<ClientInfo> =
        clients.values.filter { it.channelId == channelId }.sortedWith(compareBy({ it.rolePosition ?: Int.MAX_VALUE }, { it.nickname.lowercase() }))

    /** True if I may produce audio in my current channel (moderation rules). */
    val canSpeak: Boolean
        get() {
            val channel = currentChannel ?: return false
            if (!channel.moderated) return true
            return has(Permissions.CHANNEL_BYPASS_MODERATION) || (clientId != null && clientId in voiceGranted)
        }

    /** Channel tree: top-level entries sorted, each with its sorted children. */
    fun channelTree(): List<Pair<ChannelInfo, List<ChannelInfo>>> {
        val byParent = channels.values.groupBy { it.parentId?.takeIf { p -> channels.containsKey(p) } }
        val order = compareBy<ChannelInfo>({ it.sortOrder }, { it.name.lowercase() })
        return (byParent[null] ?: emptyList()).sortedWith(order).map { top ->
            top to (byParent[top.id] ?: emptyList()).sortedWith(order)
        }
    }

    fun nicknameOf(clientId: String?): String? = clientId?.let { clients[it]?.nickname }
}

data class ChannelChat(
    val messages: List<ChatMessage> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val hasMore: Boolean = true,
    val pinned: Set<String> = emptySet(),
    val readRestricted: Boolean = false,
    val writeRestricted: Boolean = false,
    val error: String? = null,
)

data class TypingUser(val clientId: String, val nickname: String, val until: Long)

/** One-off notifications for the UI. */
sealed interface SessionEvent {
    data class Kicked(val reason: String) : SessionEvent
    data class Banned(val reason: String) : SessionEvent
    data class Poked(val from: String, val message: String?) : SessionEvent
    data class Mention(val channelId: String, val channelName: String, val from: String, val content: String) : SessionEvent
    data class Info(val message: String) : SessionEvent
    data class Error(val message: String) : SessionEvent
}

const val SERVER_CHAT_ID = "__server__"
