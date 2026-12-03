package app.gimodi.android.net

import java.net.URI

/**
 * A parsed server address. Users type `host`, `host:port`, `wss://host:port` or `https://host:port`;
 * the default Gimodi port is 6833.
 */
data class ServerAddress(val host: String, val port: Int) {
    private val hostForUrl: String get() = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

    /** `host[:port]` exactly as an HTTP client sends it in the Host header (port 443 omitted). */
    val authority: String get() = if (port == 443) hostForUrl else "$hostForUrl:$port"

    val webSocketUrl: String get() = "wss://$authority/"
    val httpBase: String get() = "https://$authority"

    /** Host value an identity proof is bound to: lowercase authority, as normalized by the server. */
    val proofHost: String get() = authority.lowercase()

    override fun toString(): String = authority

    companion object {
        const val DEFAULT_PORT = 6833

        fun parse(input: String): ServerAddress {
            val trimmed = input.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Adresse fehlt" }
            val withScheme = when {
                trimmed.startsWith("wss://") || trimmed.startsWith("https://") -> trimmed
                trimmed.startsWith("ws://") || trimmed.startsWith("http://") ->
                    throw IllegalArgumentException("Unverschlüsselte Verbindungen werden nicht unterstützt")
                else -> "https://$trimmed"
            }
            val uri = try {
                URI(withScheme)
            } catch (e: Exception) {
                throw IllegalArgumentException("Ungültige Adresse")
            }
            val host = uri.host?.removePrefix("[")?.removeSuffix("]")
                ?: throw IllegalArgumentException("Ungültige Adresse")
            val port = if (uri.port in 1..65535) uri.port else DEFAULT_PORT
            return ServerAddress(host.lowercase(), port)
        }
    }
}
