package app.gimodi.android.session

import app.gimodi.android.core.GimodiJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class ChannelInfo(
    val id: String,
    val name: String = "",
    val parentId: String? = null,
    val hasPassword: Boolean = false,
    val maxUsers: Int? = null,
    val description: String? = null,
    val isDefault: Boolean = false,
    val sortOrder: Int = 0,
    val moderated: Boolean = false,
    val type: String = "channel",
    val isTemporary: Boolean = false,
    val allowedRoles: List<String> = emptyList(),
    val writeRoles: List<String> = emptyList(),
    val readRoles: List<String> = emptyList(),
    val visibilityRoles: List<String> = emptyList(),
    val userCount: Int = 0,
    val lastMessageAt: Long? = null,
) {
    val isGroup: Boolean get() = type == "group"
    val isPlaceholder: Boolean get() = type == "placeholder"
    val isJoinable: Boolean get() = type == "channel"
}

@Serializable
data class ClientInfo(
    val id: String,
    val userId: String? = null,
    val nickname: String = "",
    val channelId: String? = null,
    val badge: String? = null,
    val roleColor: String? = null,
    val rolePosition: Int? = null,
    val muted: Boolean = false,
    val deafened: Boolean = false,
    val fingerprint: String? = null,
)

@Serializable
data class Reaction(
    val emoji: String,
    val count: Int = 0,
    val userIds: List<String> = emptyList(),
    val currentUser: Boolean = false,
)

@Serializable
data class LinkPreview(
    val url: String,
    val title: String? = null,
    val description: String? = null,
    val image: String? = null,
    val siteName: String? = null,
)

@Serializable
data class ChatMessage(
    val id: String,
    val channelId: String? = null,
    val clientId: String? = null,
    val userId: String? = null,
    val nickname: String? = null,
    val badge: String? = null,
    val roleColor: String? = null,
    val content: String = "",
    val replyTo: String? = null,
    val replyToNickname: String? = null,
    val replyToContent: String? = null,
    val replyToUserId: String? = null,
    val timestamp: Long = 0,
    val editedAt: Long? = null,
    val linkPreviews: List<LinkPreview> = emptyList(),
    val reactions: List<Reaction> = emptyList(),
    /** Server chat only: "message" or "event" (system line). */
    val type: String? = null,
) {
    val isSystemEvent: Boolean get() = type == "event"
    val file: FileAttachment? by lazy { FileAttachment.parse(content) }
}

/** A file posted through HTTP upload; the message content is a JSON string of this shape. */
@Serializable
data class FileAttachment(
    val type: String = "",
    val fileId: String = "",
    val filename: String = "",
    val size: Long = 0,
    val mimeType: String = "application/octet-stream",
    val url: String = "",
) {
    val isImage: Boolean get() = mimeType.startsWith("image/")

    fun absoluteUrl(httpBase: String): String = if (url.startsWith("/")) httpBase + url else url

    companion object {
        fun parse(content: String): FileAttachment? {
            val trimmed = content.trim()
            if (!trimmed.startsWith("{") || !trimmed.contains("\"file\"")) return null
            return try {
                GimodiJson.decodeFromString(serializer(), trimmed).takeIf { it.type == "file" && it.fileId.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }
    }
}

@Serializable
data class Role(
    val id: String,
    val name: String = "",
    val badge: String? = null,
    val color: String? = null,
    val position: Int = 0,
    val permissions: List<String> = emptyList(),
)

@Serializable
data class PermissionDef(val key: String, val label: String = key)

@Serializable
data class PermissionGroup(val id: String, val label: String = id, val permissions: List<PermissionDef> = emptyList())

@Serializable
data class AdminUser(
    val userId: String,
    val name: String = "",
    val createdAt: Long? = null,
    val roles: List<Role> = emptyList(),
    val online: Boolean = false,
    val clientId: String? = null,
    val channelId: String? = null,
    val lastSeenAt: Long? = null,
    val registeredNicknames: List<String> = emptyList(),
    val nickname: String? = null,
)

/** Raw snake_case rows from admin:bans-list. */
@Serializable
data class BanEntry(
    val id: String,
    val ip: String? = null,
    val user_id: String? = null,
    val nickname: String? = null,
    val reason: String? = null,
    val created_at: Long? = null,
    val expires_at: Long? = null,
    val isExpired: Boolean = false,
)

@Serializable
data class TokenEntry(
    val token: String,
    val role: String = "",
    val created_at: Long? = null,
    val expires_at: Long? = null,
)

@Serializable
data class AuditEntry(
    val id: String,
    val action: String = "",
    val actor_nickname: String? = null,
    val target_nickname: String? = null,
    val details: String? = null,
    val created_at: Long = 0,
)

@Serializable
data class UserDetails(
    val nickname: String = "",
    val userId: String? = null,
    val clientVersion: String? = null,
    val connectedAt: Long? = null,
    val ip: String? = null,
)

/** Permission strings from gimodi-server src/permissions.js. */
object Permissions {
    const val CHANNEL_CREATE = "channel.create"
    const val CHANNEL_GROUP_CREATE = "channel.group_create"
    const val CHANNEL_PLACEHOLDER_CREATE = "channel.placeholder_create"
    const val CHANNEL_CREATE_TEMPORARY = "channel.create_temporary"
    const val CHANNEL_UPDATE = "channel.update"
    const val CHANNEL_DELETE = "channel.delete"
    const val CHANNEL_BYPASS_PASSWORD = "channel.bypass_password"
    const val CHANNEL_BYPASS_MODERATION = "channel.bypass_moderation"
    const val USER_KICK = "user.kick"
    const val USER_BAN = "user.ban"
    const val USER_MOVE = "user.move"
    const val USER_POKE = "user.poke"
    const val USER_ASSIGN_ROLE = "user.assign_role"
    const val BAN_LIST = "ban.list"
    const val BAN_REMOVE = "ban.remove"
    const val VOICE_GRANT = "voice.grant"
    const val VOICE_REVOKE = "voice.revoke"
    const val TOKEN_CREATE = "token.create"
    const val TOKEN_LIST = "token.list"
    const val TOKEN_DELETE = "token.delete"
    const val CHAT_SERVER = "chat.server"
    const val CHAT_DELETE_ANY = "chat.delete_any"
    const val CHAT_SERVER_DELETE = "chat.server_delete"
    const val CHAT_PIN = "chat.pin"
    const val ROLE_MANAGE = "role.manage"
    const val SERVER_ADMIN_MENU = "server.admin_menu"
    const val SERVER_MANAGE_SETTINGS = "server.manage_settings"
}

internal fun JsonObject.decodeChannel(): ChannelInfo? = runCatching { GimodiJson.decodeFromJsonElement(ChannelInfo.serializer(), this) }.getOrNull()

internal fun JsonObject.decodeClient(): ClientInfo? = runCatching { GimodiJson.decodeFromJsonElement(ClientInfo.serializer(), this) }.getOrNull()

internal fun JsonObject.decodeMessage(): ChatMessage? = runCatching { GimodiJson.decodeFromJsonElement(ChatMessage.serializer(), this) }.getOrNull()

internal val JsonPrimitive.stringOrNull: String? get() = if (isString) content else null
