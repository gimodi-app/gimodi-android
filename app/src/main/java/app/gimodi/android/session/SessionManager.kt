package app.gimodi.android.session

import android.content.Context
import app.gimodi.android.data.SavedServer
import app.gimodi.android.data.ServerStore
import app.gimodi.android.identity.IdentityStore
import app.gimodi.android.voice.VoiceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Holds the one active server session (mobile clients connect to one server at a time). */
class SessionManager(
    private val context: Context,
    private val identityStore: IdentityStore,
    private val serverStore: ServerStore,
    private val scope: CoroutineScope,
) {
    private val _active = MutableStateFlow<ServerSession?>(null)
    val active: StateFlow<ServerSession?> = _active.asStateFlow()

    /** Returns the session for [server], connecting (and closing any other session) if necessary. */
    fun open(server: SavedServer): ServerSession {
        _active.value?.let { current ->
            if (current.serverId == server.id) {
                current.reconnectNow()
                return current
            }
            current.close()
        }
        val session = ServerSession(server, identityStore, serverStore, { VoiceEngine(context.applicationContext, it) }, scope)
        _active.value = session
        session.connect()
        return session
    }

    fun closeActive() {
        _active.value?.close()
        _active.value = null
    }

    /** Called when the app returns to the foreground. */
    fun onForeground() {
        _active.value?.reconnectNow()
    }
}
