package app.gimodi.android.net

import app.gimodi.android.core.jsonOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class GimodiSocketTest {
    private val server = MockWebServer()

    /** Fake server: answers requests by type and pushes an event after `server:connect`. */
    private val serverListener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = Json.parseToJsonElement(text).jsonObject
            val type = frame["type"]!!.jsonPrimitive.content
            val id = frame["id"]?.jsonPrimitive?.content
            when (type) {
                "server:connect" -> {
                    webSocket.send("""{"type":"server:client-joined","data":{"clientId":"c2","nickname":"bob"}}""")
                    webSocket.send("""{"type":"server:welcome","id":"$id","data":{"clientId":"c1","serverName":"Test"}}""")
                }
                "channel:join" -> webSocket.send("""{"type":"server:error","id":"$id","data":{"code":"BAD_PASSWORD","message":"Incorrect channel password."}}""")
                "forced" -> webSocket.send("""{"type":"channel:joined","id":null,"data":{"channelId":"lobby"}}""")
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) = Unit
    }

    @Before fun setUp() {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(serverListener).build())
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun socket(scope: kotlinx.coroutines.CoroutineScope) =
        GimodiSocket(OkHttpClient(), server.url("/").toString().replace("http", "ws"), scope)

    @Test fun `replies are correlated and events delivered in order`() = runBlocking {
        val socket = socket(this)
        socket.open()
        val reply = socket.request("server:connect", jsonOf("nickname" to "alice"))
        assertEquals("server:welcome", reply.type)
        assertEquals("c1", reply.data["clientId"]!!.jsonPrimitive.content)
        val event = withTimeout(2000) { socket.events.receive() }
        assertEquals("server:client-joined", event.type)
        socket.close()
    }

    @Test fun `server errors become exceptions with code`() = runBlocking {
        val socket = socket(this)
        socket.open()
        val error = assertThrows(ServerErrorException::class.java) {
            runBlocking { socket.request("channel:join", jsonOf("channelId" to "x")) }
        }
        assertEquals("BAD_PASSWORD", error.code)
        socket.close()
    }

    @Test fun `frames with null id are events`() = runBlocking {
        val socket = socket(this)
        socket.open()
        socket.send("forced")
        val event = withTimeout(2000) { socket.events.receive() }
        assertEquals("channel:joined", event.type)
        assertEquals(null, event.id)
        socket.close()
    }
}
