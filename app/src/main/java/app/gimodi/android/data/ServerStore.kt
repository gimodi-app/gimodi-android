package app.gimodi.android.data

import android.content.Context
import app.gimodi.android.core.GimodiJson
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A server bookmark. The server password is stored encrypted with [SecretCipher]. */
@Serializable
data class SavedServer(
    val id: String = UUID.randomUUID().toString(),
    val address: String,
    val nickname: String,
    val label: String? = null,
    val encryptedPassword: String? = null,
    val certificateSha256: String? = null,
    val lastChannelId: String? = null,
    val serverName: String? = null,
    val iconHash: String? = null,
) {
    val displayName: String get() = label?.takeIf { it.isNotBlank() } ?: serverName ?: address
    val password: String? get() = encryptedPassword?.let { runCatching { SecretCipher.decrypt(it) }.getOrNull() }
}

class ServerStore(context: Context) {
    private val file = File(context.filesDir, "servers.json")
    private val serializer = ListSerializer(SavedServer.serializer())
    private val _servers = MutableStateFlow(load())
    val servers: StateFlow<List<SavedServer>> = _servers.asStateFlow()

    fun get(id: String): SavedServer? = _servers.value.firstOrNull { it.id == id }

    fun upsert(server: SavedServer) = mutate { list ->
        if (list.any { it.id == server.id }) list.map { if (it.id == server.id) server else it } else list + server
    }

    fun update(id: String, transform: (SavedServer) -> SavedServer) = mutate { list ->
        list.map { if (it.id == id) transform(it) else it }
    }

    fun delete(id: String) = mutate { list -> list.filterNot { it.id == id } }

    fun withPassword(server: SavedServer, password: String?): SavedServer =
        server.copy(encryptedPassword = password?.takeIf { it.isNotEmpty() }?.let { SecretCipher.encrypt(it) })

    @Synchronized
    private fun mutate(block: (List<SavedServer>) -> List<SavedServer>) {
        _servers.update(block)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(GimodiJson.encodeToString(serializer, _servers.value))
        tmp.renameTo(file)
    }

    private fun load(): List<SavedServer> = try {
        if (file.exists()) GimodiJson.decodeFromString(serializer, file.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}
