package app.gimodi.android.net

import app.gimodi.android.core.GimodiJson
import app.gimodi.android.core.string
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** One protocol frame: `{ type, id?, data }`. */
data class Envelope(val type: String, val id: String?, val data: JsonObject)

/** A `server:error` reply. */
class ServerErrorException(val code: String, message: String) : Exception(message)

/** The socket closed or failed; [reason] is a user-facing explanation when known. */
class ConnectionClosedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * A single WebSocket connection to a Gimodi server with request/response correlation and heartbeat.
 *
 * Frames that answer a pending request complete that request and are not emitted as events;
 * every other frame is delivered in order through [events].
 */
class GimodiSocket(
    private val httpClient: OkHttpClient,
    private val url: String,
    private val scope: CoroutineScope,
    private val requestTimeout: Duration = 10.seconds,
) {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Envelope>>()
    private val sequence = AtomicLong()
    private val eventChannel = Channel<Envelope>(Channel.UNLIMITED)
    private val opened = CompletableDeferred<Unit>()

    /** Completes once the socket is closed, with the reason. */
    val closed = CompletableDeferred<ConnectionClosedException>()

    /** Server-pushed events in arrival order. Single consumer. */
    val events: ReceiveChannel<Envelope> get() = eventChannel

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var lastReceivedAt = System.currentTimeMillis()
    private var heartbeatJob: Job? = null

    /** Opens the socket. Throws the transport error (inspect with [findCertificateProblem]). */
    suspend fun open(timeout: Duration = 10.seconds) {
        val request = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(request, Listener())
        try {
            withTimeout(timeout) { opened.await() }
        } catch (e: TimeoutCancellationException) {
            close()
            throw ConnectionClosedException("Zeitüberschreitung: Der Server antwortet nicht.", e)
        }
        startHeartbeat()
    }

    /** Sends a request and waits for its reply. Throws [ServerErrorException] for `server:error`. */
    suspend fun request(type: String, data: JsonObject = JsonObject(emptyMap()), timeout: Duration = requestTimeout): Envelope {
        val id = sequence.incrementAndGet().toString()
        val deferred = CompletableDeferred<Envelope>()
        pending[id] = deferred
        try {
            if (!sendFrame(type, data, id)) throw ConnectionClosedException("Nicht verbunden.")
            val reply = try {
                withTimeout(timeout) { deferred.await() }
            } catch (e: TimeoutCancellationException) {
                throw ConnectionClosedException("Zeitüberschreitung bei $type", e)
            }
            if (reply.type == "server:error") {
                throw ServerErrorException(reply.data.string("code") ?: "UNKNOWN", reply.data.string("message") ?: "Fehler")
            }
            return reply
        } finally {
            pending.remove(id)
        }
    }

    /** Sends a fire-and-forget message. Returns false if the socket is not open. */
    fun send(type: String, data: JsonObject = JsonObject(emptyMap())): Boolean = sendFrame(type, data, null)

    fun close() {
        heartbeatJob?.cancel()
        webSocket?.close(1000, null)
        webSocket?.cancel()
        markClosed(ConnectionClosedException("Verbindung getrennt."))
    }

    private fun sendFrame(type: String, data: JsonObject, id: String?): Boolean {
        val frame = buildJsonObject {
            put("type", type)
            if (id != null) put("id", id)
            put("data", data)
        }
        return webSocket?.send(GimodiJson.encodeToString(JsonObject.serializer(), frame)) ?: false
    }

    private fun startHeartbeat() {
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                send("server:ping")
                if (System.currentTimeMillis() - lastReceivedAt > HEARTBEAT_TIMEOUT_MS) {
                    webSocket?.cancel()
                    markClosed(ConnectionClosedException("Verbindung verloren."))
                }
            }
        }
    }

    private fun markClosed(reason: ConnectionClosedException) {
        heartbeatJob?.cancel()
        if (closed.complete(reason)) {
            opened.completeExceptionally(reason)
            pending.values.forEach { it.completeExceptionally(reason) }
            eventChannel.close()
        }
    }

    internal fun handleFrame(text: String) {
        lastReceivedAt = System.currentTimeMillis()
        val element: JsonElement = try {
            GimodiJson.parseToJsonElement(text)
        } catch (_: Exception) {
            return
        }
        val obj = element as? JsonObject ?: return
        val type = obj.string("type") ?: return
        val idElement = obj["id"]
        val id = (idElement as? JsonPrimitive)?.takeIf { idElement !is JsonNull }?.content
        val data = (obj["data"] as? JsonObject) ?: obj["data"]?.takeIf { it !is JsonNull }?.jsonObject ?: JsonObject(emptyMap())
        val envelope = Envelope(type, id, data)
        val waiter = id?.let { pending[it] }
        if (waiter != null) {
            waiter.complete(envelope)
        } else if (type != "server:ping") {
            eventChannel.trySend(envelope)
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            lastReceivedAt = System.currentTimeMillis()
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handleFrame(text)

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            markClosed(ConnectionClosedException(reason.ifBlank { "Verbindung vom Server geschlossen." }))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            markClosed(ConnectionClosedException(reason.ifBlank { "Verbindung geschlossen." }))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val reason = ConnectionClosedException(t.message ?: "Verbindungsfehler", t)
            opened.completeExceptionally(t)
            markClosed(reason)
        }
    }

    companion object {
        const val HEARTBEAT_INTERVAL_MS = 10_000L
        const val HEARTBEAT_TIMEOUT_MS = 20_000L
    }
}
