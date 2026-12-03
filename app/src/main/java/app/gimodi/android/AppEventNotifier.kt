package app.gimodi.android

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.gimodi.android.session.SessionEvent
import app.gimodi.android.session.SessionManager
import app.gimodi.android.ui.server.renderPlainText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Posts system notifications for mentions and pokes while the app is in the background. */
class AppEventNotifier(private val context: Context, private val sessions: SessionManager, private val scope: CoroutineScope) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        scope.launch {
            sessions.active.flatMapLatest { it?.events ?: emptyFlow() }.collect { event ->
                val foreground = withContext(Dispatchers.Main) {
                    ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                }
                if (foreground) return@collect
                val session = sessions.active.value ?: return@collect
                when (event) {
                    is SessionEvent.Mention -> Notifications.showMessage(
                        context,
                        "${event.from} in #${event.channelName}",
                        renderPlainText(event.content, session.state.value, session.nicknames.value),
                    )
                    is SessionEvent.Poked -> Notifications.showMessage(context, "${event.from} hat dich angestupst", event.message ?: "")
                    is SessionEvent.Kicked -> Notifications.showMessage(context, "Verbindung beendet", event.reason)
                    is SessionEvent.Banned -> Notifications.showMessage(context, "Gebannt", event.reason)
                    else -> Unit
                }
            }
        }
    }
}
