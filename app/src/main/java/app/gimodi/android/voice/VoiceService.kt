package app.gimodi.android.voice

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.gimodi.android.GimodiApplication
import app.gimodi.android.Notifications
import app.gimodi.android.R
import app.gimodi.android.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the process alive during a voice session and offers mute/deafen/leave in the notification. */
class VoiceService : Service() {
    private val sessions: SessionManager get() = (application as GimodiApplication).sessions

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = sessions.active.value
        when (intent?.action) {
            ACTION_TOGGLE_MUTE -> session?.voice?.let { it.setMuted(!it.state.value.muted) }
            ACTION_TOGGLE_DEAFEN -> session?.voice?.let { it.setDeafened(!it.state.value.deafened) }
            ACTION_LEAVE -> session?.let { s ->
                (application as GimodiApplication).appScope.launch { runCatching { s.leaveChannel() } }
            }
        }
        val state = session?.voice?.state?.value
        val channelName = session?.state?.value?.currentChannel?.name ?: "Sprachkanal"
        val serverName = session?.state?.value?.serverName ?: "Gimodi"
        val muted = state?.muted == true
        val deafened = state?.deafened == true
        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_VOICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(channelName)
            .setContentText(
                serverName + when {
                    deafened -> " · Taub geschaltet"
                    muted -> " · Stumm"
                    else -> ""
                },
            )
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(Notifications.openAppIntent(this))
            .addAction(0, if (muted) "Mikro an" else "Stumm", actionIntent(ACTION_TOGGLE_MUTE))
            .addAction(0, if (deafened) "Hören" else "Taub", actionIntent(ACTION_TOGGLE_DEAFEN))
            .addAction(0, "Verlassen", actionIntent(ACTION_LEAVE))
            .build()
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        ServiceCompat.startForeground(this, Notifications.ID_VOICE, notification, type)
        return START_NOT_STICKY
    }

    private fun actionIntent(action: String) = android.app.PendingIntent.getService(
        this,
        action.hashCode(),
        Intent(this, VoiceService::class.java).setAction(action),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_TOGGLE_MUTE = "app.gimodi.android.TOGGLE_MUTE"
        const val ACTION_TOGGLE_DEAFEN = "app.gimodi.android.TOGGLE_DEAFEN"
        const val ACTION_LEAVE = "app.gimodi.android.LEAVE"
        const val ACTION_REFRESH = "app.gimodi.android.REFRESH"
    }
}

/** Starts, refreshes and stops [VoiceService] following the active session's voice state. */
class VoiceServiceController(private val context: Context, private val sessions: SessionManager, private val scope: CoroutineScope) {
    private var job: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        job = scope.launch {
            sessions.active.flatMapLatest { session ->
                if (session == null) flowOf(null)
                else combine(session.voice.state, session.state) { voice, state ->
                    if (!voice.active) null else Triple(state.currentChannel?.name, voice.muted, voice.deafened)
                }
            }.map { it }.distinctUntilChanged().collect { info ->
                val intent = Intent(context, VoiceService::class.java)
                if (info == null) {
                    context.stopService(intent)
                } else {
                    runCatching { ContextCompat.startForegroundService(context, intent.setAction(VoiceService.ACTION_REFRESH)) }
                }
            }
        }
    }
}
