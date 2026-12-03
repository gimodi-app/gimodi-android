package app.gimodi.android.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ServerAddressTest {
    @Test fun `bare host gets default port`() {
        val a = ServerAddress.parse("Chat.Example.com")
        assertEquals("chat.example.com", a.host)
        assertEquals(6833, a.port)
        assertEquals("wss://chat.example.com:6833/", a.webSocketUrl)
        assertEquals("https://chat.example.com:6833", a.httpBase)
    }

    @Test fun `explicit port and scheme are kept`() {
        assertEquals(ServerAddress("192.0.2.10", 7000), ServerAddress.parse("wss://192.0.2.10:7000/"))
        assertEquals(ServerAddress("chat.example.com", 443), ServerAddress.parse("https://chat.example.com:443"))
    }

    @Test fun `port 443 is omitted from authority and proof host`() {
        val a = ServerAddress.parse("chat.example.com:443")
        assertEquals("chat.example.com", a.authority)
        assertEquals("chat.example.com", a.proofHost)
        assertEquals("wss://chat.example.com/", a.webSocketUrl)
    }

    @Test fun `ipv6 is bracketed`() {
        val a = ServerAddress.parse("[2001:db8::1]:6833")
        assertEquals("2001:db8::1", a.host)
        assertEquals("[2001:db8::1]:6833", a.authority)
    }

    @Test fun `unencrypted schemes are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.parse("ws://192.0.2.10:6833") }
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.parse("   ") }
    }
}
