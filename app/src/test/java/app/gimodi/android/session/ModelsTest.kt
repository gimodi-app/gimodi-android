package app.gimodi.android.session

import app.gimodi.android.core.GimodiJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    @Test fun `client with null rolePosition and missing fields decodes`() {
        val client = GimodiJson.parseToJsonElement("""{"id":"c1","nickname":"bob","rolePosition":null,"extra":1}""").jsonObject.decodeClient()!!
        assertEquals("bob", client.nickname)
        assertNull(client.rolePosition)
        assertFalse(client.muted)
    }

    @Test fun `history message without nickname decodes`() {
        val msg = GimodiJson.parseToJsonElement(
            """{"id":"m1","userId":"u1","content":"hi","timestamp":5,"reactions":[{"emoji":"👍","count":2,"userIds":["a","b"],"currentUser":true}]}""",
        ).jsonObject.decodeMessage()!!
        assertNull(msg.nickname)
        assertEquals(1, msg.reactions.size)
        assertTrue(msg.reactions[0].currentUser)
    }

    @Test fun `file attachments are detected`() {
        val file = FileAttachment.parse("""{"type":"file","fileId":"f1","filename":"a.png","size":3,"mimeType":"image/png","url":"/files/f1/a.png"}""")!!
        assertTrue(file.isImage)
        assertEquals("https://h:1/files/f1/a.png", file.absoluteUrl("https://h:1"))
        assertNull(FileAttachment.parse("""{"type":"other"}"""))
        assertNull(FileAttachment.parse("just text with \"file\""))
    }

    @Test fun `merge keeps order, dedupes and preserves known fields`() {
        val a = ChatMessage(id = "1", nickname = "bob", content = "a", timestamp = 1)
        val b = ChatMessage(id = "2", content = "b", timestamp = 2)
        val updatedA = ChatMessage(id = "1", content = "a", timestamp = 1)
        val merged = ServerSession.mergeMessages(listOf(b), listOf(updatedA, a))
        assertEquals(listOf("1", "2"), merged.map { it.id })
        assertEquals("bob", merged[0].nickname)
    }

    @Test fun `channel tree nests children under groups and sorts`() {
        val state = SessionState(
            channels = listOf(
                ChannelInfo(id = "g", name = "Games", type = "group", sortOrder = 1),
                ChannelInfo(id = "b", name = "B", parentId = "g", sortOrder = 2),
                ChannelInfo(id = "a", name = "A", parentId = "g", sortOrder = 1),
                ChannelInfo(id = "lobby", name = "Lobby", sortOrder = 0),
                ChannelInfo(id = "orphan", name = "Orphan", parentId = "missing", sortOrder = 5),
            ).associateBy { it.id },
        )
        val tree = state.channelTree()
        assertEquals(listOf("lobby", "g", "orphan"), tree.map { it.first.id })
        assertEquals(listOf("a", "b"), tree[1].second.map { it.id })
    }

    @Test fun `canSpeak follows moderation rules`() {
        val channel = ChannelInfo(id = "m", moderated = true)
        val base = SessionState(clientId = "me", channels = mapOf("m" to channel), currentChannelId = "m")
        assertFalse(base.canSpeak)
        assertTrue(base.copy(voiceGranted = setOf("me")).canSpeak)
        assertTrue(base.copy(permissions = setOf(Permissions.CHANNEL_BYPASS_MODERATION)).canSpeak)
    }
}
