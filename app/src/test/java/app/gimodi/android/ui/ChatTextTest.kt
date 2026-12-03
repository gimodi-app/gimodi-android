package app.gimodi.android.ui

import app.gimodi.android.session.ChannelInfo
import app.gimodi.android.session.ClientInfo
import app.gimodi.android.session.SessionState
import app.gimodi.android.ui.server.encodeMentions
import app.gimodi.android.ui.server.renderPlainText
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTextTest {
    private val state = SessionState(
        clients = mapOf(
            "c1" to ClientInfo(id = "c1", userId = "u1", nickname = "Bob"),
            "c2" to ClientInfo(id = "c2", nickname = "anon"),
        ),
        channels = mapOf("lobby" to ChannelInfo(id = "lobby", name = "Lobby")),
    )

    @Test fun `mentions are encoded by userId or clientId`() {
        assertEquals("hi @u(u1) and @u(c2)", encodeMentions("hi @bob and @anon", state))
        assertEquals("mail a@bob.example", encodeMentions("mail a@bob.example", state))
        assertEquals("@unknown stays", encodeMentions("@unknown stays", state))
    }

    @Test fun `plain text resolves tokens and strips markdown`() {
        assertEquals("@Bob see #Lobby now bold", renderPlainText("@u(u1) see #c(lobby) **now** *bold*", state, emptyMap()))
        assertEquals("@Carol", renderPlainText("@u(u9)", state, mapOf("u9" to "Carol")))
    }
}
