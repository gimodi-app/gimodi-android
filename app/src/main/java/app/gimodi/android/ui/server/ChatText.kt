package app.gimodi.android.ui.server

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import app.gimodi.android.session.SessionState

/** Colors used when rendering chat markup. */
data class ChatTextColors(val link: Color, val mention: Color, val codeBackground: Color)

private val TOKEN = Regex(
    "(```(?:[a-zA-Z0-9_+-]*\\n)?([\\s\\S]*?)```)" + // 1,2 code block
        "|(`([^`\\n]+)`)" + // 3,4 inline code
        "|(\\*\\*([^*\\n]+)\\*\\*)" + // 5,6 bold
        "|(~~([^~\\n]+)~~)" + // 7,8 strike
        "|(\\*([^*\\n]+)\\*)" + // 9,10 italic
        "|(\\b_([^_\\n]+)_\\b)" + // 11,12 italic
        "|(@u\\(([^)\\s]+)\\))" + // 13,14 mention
        "|(#c\\(([^)\\s]+)\\))" + // 15,16 channel
        "|(https?://[^\\s<>]+[^\\s<>.,;:!?)\\]'\"])", // 17 url
)

/** Resolves a mention id (userId or clientId) to a display name. */
fun mentionName(id: String, state: SessionState, nicknames: Map<String, String>): String =
    state.clients[id]?.nickname
        ?: state.clients.values.firstOrNull { it.userId == id }?.nickname
        ?: nicknames[id]
        ?: "Unbekannt"

/** Renders the Markdown subset used by Gimodi plus `@u(id)` mentions and `#c(id)` channel references. */
fun renderChatText(
    content: String,
    state: SessionState,
    nicknames: Map<String, String>,
    colors: ChatTextColors,
    onChannelClick: (String) -> Unit = {},
): AnnotatedString = buildAnnotatedString {
    var index = 0
    for (match in TOKEN.findAll(content)) {
        if (match.range.first > index) append(content.substring(index, match.range.first))
        val g = match.groups
        when {
            g[1] != null -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = colors.codeBackground)) {
                append(g[2]!!.value.trimEnd('\n'))
            }
            g[3] != null -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = colors.codeBackground)) { append(g[4]!!.value) }
            g[5] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[6]!!.value) }
            g[7] != null -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(g[8]!!.value) }
            g[9] != null -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[10]!!.value) }
            g[11] != null -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[12]!!.value) }
            g[13] != null -> withStyle(SpanStyle(color = colors.mention, fontWeight = FontWeight.SemiBold)) {
                append("@" + mentionName(g[14]!!.value, state, nicknames))
            }
            g[15] != null -> {
                val channelId = g[16]!!.value
                val name = state.channels[channelId]?.name ?: "unbekannt"
                withLink(
                    LinkAnnotation.Clickable(
                        tag = channelId,
                        styles = TextLinkStyles(SpanStyle(color = colors.mention, fontWeight = FontWeight.SemiBold)),
                    ) { onChannelClick(channelId) },
                ) { append("#$name") }
            }
            g[17] != null -> withLink(
                LinkAnnotation.Url(g[17]!!.value, TextLinkStyles(SpanStyle(color = colors.link, textDecoration = TextDecoration.Underline))),
            ) { append(g[17]!!.value) }
        }
        index = match.range.last + 1
    }
    if (index < content.length) append(content.substring(index))
}

/** Plain-text rendering for notifications and reply previews. */
fun renderPlainText(content: String, state: SessionState, nicknames: Map<String, String>): String =
    TOKEN.replace(content) { match ->
        val g = match.groups
        when {
            g[1] != null -> g[2]!!.value
            g[3] != null -> g[4]!!.value
            g[5] != null -> g[6]!!.value
            g[7] != null -> g[8]!!.value
            g[9] != null -> g[10]!!.value
            g[11] != null -> g[12]!!.value
            g[13] != null -> "@" + mentionName(g[14]!!.value, state, nicknames)
            g[15] != null -> "#" + (state.channels[g[16]!!.value]?.name ?: "unbekannt")
            else -> match.value
        }
    }

/** Converts typed `@nickname` mentions of online users into the `@u(id)` wire format. */
fun encodeMentions(text: String, state: SessionState): String {
    val byNick = state.clients.values.associateBy { it.nickname.lowercase() }
    return Regex("(^|\\s)@([^\\s@]+)").replace(text) { match ->
        val client = byNick[match.groupValues[2].lowercase()]
        if (client == null) match.value else "${match.groupValues[1]}@u(${client.userId ?: client.id})"
    }
}
