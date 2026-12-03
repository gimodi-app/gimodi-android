package app.gimodi.android

import android.app.Application
import app.gimodi.android.data.ServerStore
import app.gimodi.android.identity.IdentityStore
import app.gimodi.android.session.SessionManager
import app.gimodi.android.voice.VoiceServiceController
import android.util.Log
import io.github.crow_misia.mediasoup.MediasoupClient
import io.github.crow_misia.webrtc.log.LogHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/** Manual dependency container; lives as long as the process. */
class GimodiApplication : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var identityStore: IdentityStore
        private set
    lateinit var serverStore: ServerStore
        private set
    lateinit var sessions: SessionManager
        private set

    override fun onCreate() {
        super.onCreate()
        // Android ships a stripped BouncyCastle under the same name; use the full provider.
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        MediasoupClient.initialize(this, WebRtcLog)
        identityStore = IdentityStore(this)
        serverStore = ServerStore(this)
        sessions = SessionManager(this, identityStore, serverStore, appScope)
        Notifications.createChannels(this)
        VoiceServiceController(this, sessions, appScope).start()
        AppEventNotifier(this, sessions, appScope).start()
    }
}

/** Forwards WebRTC/mediasoup warnings and errors to logcat. */
private object WebRtcLog : LogHandler {
    override fun log(priority: Int, tag: String?, t: Throwable?, message: String?, vararg args: Any?) {
        if (priority < Log.WARN) return
        val text = message?.let { if (args.isEmpty()) it else runCatching { it.format(*args) }.getOrDefault(it) } ?: ""
        Log.println(priority, tag ?: "mediasoup", text + (t?.let { "\n" + Log.getStackTraceString(it) } ?: ""))
    }
}
