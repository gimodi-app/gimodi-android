package app.gimodi.android.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.util.Log
import androidx.core.content.ContextCompat
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.core.bool
import app.gimodi.android.core.jsonOf
import app.gimodi.android.core.obj
import app.gimodi.android.core.string
import app.gimodi.android.session.ServerSession
import io.github.crow_misia.mediasoup.Consumer
import io.github.crow_misia.mediasoup.Device
import io.github.crow_misia.mediasoup.Producer
import io.github.crow_misia.mediasoup.RecvTransport
import io.github.crow_misia.mediasoup.SendTransport
import io.github.crow_misia.mediasoup.Transport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnectionFactory
import org.webrtc.SoftwareVideoDecoderFactory
import org.webrtc.SoftwareVideoEncoderFactory
import org.webrtc.audio.JavaAudioDeviceModule

data class VoiceState(
    val active: Boolean = false,
    val connecting: Boolean = false,
    val channelId: String? = null,
    val muted: Boolean = false,
    val deafened: Boolean = false,
    val micPermission: Boolean = true,
    val transmitting: Boolean = false,
    val speaking: Set<String> = emptySet(),
    val route: AudioRoute = AudioRoute.Speaker,
    val routes: List<AudioRoute> = listOf(AudioRoute.Speaker),
    val error: String? = null,
)

/**
 * mediasoup voice for the current channel: one send transport (microphone) and one receive
 * transport (peers' voice). All native calls run on a single dedicated thread.
 */
class VoiceEngine(private val context: Context, private val session: ServerSession) {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "gimodi-voice") }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val audioRouter = AudioRouter(context)

    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var device: Device? = null
    private var sendTransport: SendTransport? = null
    private var recvTransport: RecvTransport? = null
    private var micProducer: Producer? = null
    private var micSource: AudioSource? = null
    private var micTrack: AudioTrack? = null
    private val consumers = mutableMapOf<String, PeerConsumer>()
    private val pendingConsumes = mutableListOf<JsonObject>()
    private var canSpeak = false
    private var statsJob: Job? = null
    private val lastSpeech = mutableMapOf<String, Long>()
    @Volatile private var localLevelAt = 0L
    private var lastIceRestart = 0L

    private class PeerConsumer(val clientId: String, val consumer: Consumer)

    // ------------------------------------------------------------ lifecycle

    suspend fun start(channelId: String, canSpeak: Boolean) = withContext(dispatcher) {
        stopInternal()
        this@VoiceEngine.canSpeak = canSpeak
        _state.update { it.copy(active = true, connecting = true, channelId = channelId, error = null, micPermission = hasMicPermission()) }
        try {
            ensureFactory()
            val routerCaps = session.request("voice:get-rtp-capabilities").data.obj("rtpCapabilities")
                ?: error("Keine RTP-Fähigkeiten vom Server")
            val device = Device(factory!!).also { device = it }
            val audioCaps = audioOnly(routerCaps)
            try {
                device.load(audioCaps.toString(), null)
            } catch (e: Exception) {
                Log.w(TAG, "Device.load rejected router RTP capabilities: $routerCaps")
                throw e
            }
            session.request("voice:rtp-capabilities", jsonOf("rtpCapabilities" to GimodiJson.parseToJsonElement(device.rtpCapabilities)))

            val send = session.request("voice:create-transport", jsonOf("direction" to "send")).data
            sendTransport = device.createSendTransport(
                sendListener, send.string("id")!!, send.obj("iceParameters").toString(),
                send["iceCandidates"].toString(), send.obj("dtlsParameters").toString(),
            )
            val recv = session.request("voice:create-transport", jsonOf("direction" to "recv")).data
            recvTransport = device.createRecvTransport(
                recvListener, recv.string("id")!!, recv.obj("iceParameters").toString(),
                recv["iceCandidates"].toString(), recv.obj("dtlsParameters").toString(),
            )
            val queued = pendingConsumes.toList()
            pendingConsumes.clear()
            queued.forEach { consumeNow(it) }

            audioRouter.start()
            _state.update { it.copy(route = audioRouter.route, routes = audioRouter.availableRoutes()) }
            if (canSpeak) startMic()
            sendMuteState()
            startStatsLoop()
            _state.update { it.copy(connecting = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "voice start failed", e)
            stopInternal()
            _state.update { it.copy(error = "Sprachverbindung fehlgeschlagen: ${e.message}") }
        }
    }

    suspend fun stop() = withContext(dispatcher) { stopInternal() }

    fun release() {
        scope.launch {
            stopInternal()
            factory?.dispose()
            factory = null
            audioDeviceModule?.release()
            audioDeviceModule = null
        }.invokeOnCompletion {
            scope.cancel()
            executor.shutdown()
        }
    }

    private fun stopInternal() {
        statsJob?.cancel()
        statsJob = null
        pendingConsumes.clear()
        consumers.values.forEach { runCatching { it.consumer.close() } }
        consumers.clear()
        closeMic()
        runCatching { sendTransport?.close() }
        runCatching { recvTransport?.close() }
        sendTransport = null
        recvTransport = null
        runCatching { device?.dispose() }
        device = null
        lastSpeech.clear()
        if (_state.value.active) audioRouter.stop()
        _state.update { it.copy(active = false, connecting = false, channelId = null, transmitting = false, speaking = emptySet()) }
    }

    private fun ensureFactory() {
        if (factory != null) return
        val adm = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setSamplesReadyCallback { samples -> onLocalSamples(samples.data) }
            .createAudioDeviceModule()
        audioDeviceModule = adm
        // libmediasoupclient always probes audio and video when loading the device; without video
        // codec factories the generated SDP has an empty m=video section and Device.load() fails.
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
            .setVideoDecoderFactory(SoftwareVideoDecoderFactory())
            .createPeerConnectionFactory()
    }

    // ------------------------------------------------------------ microphone

    fun setCanSpeak(allowed: Boolean) {
        scope.launch {
            canSpeak = allowed
            if (!_state.value.active) return@launch
            if (allowed) startMic() else closeMic()
        }
    }

    /** Called after the user granted the microphone permission. */
    fun onMicPermissionGranted() {
        scope.launch {
            _state.update { it.copy(micPermission = true) }
            if (_state.value.active && canSpeak) startMic()
        }
    }

    private fun startMic() {
        if (micProducer != null) return
        val transport = sendTransport ?: return
        if (!hasMicPermission()) {
            _state.update { it.copy(micPermission = false) }
            return
        }
        val factory = factory ?: return
        val source = factory.createAudioSource(MediaConstraints())
        val track = factory.createAudioTrack("mic", source)
        track.setEnabled(!effectiveMuted())
        try {
            micProducer = transport.produce(
                object : Producer.Listener {
                    override fun onTransportClose(producer: Producer) {
                        scope.launch { if (micProducer === producer) closeMic() }
                    }
                },
                track,
                emptyList(),
                """{"opusStereo":false,"opusDtx":true,"opusFec":true}""",
            )
            micSource = source
            micTrack = track
            if (effectiveMuted()) micProducer?.pause()
            _state.update { it.copy(transmitting = true, error = null) }
        } catch (e: Exception) {
            Log.w(TAG, "produce failed", e)
            track.dispose()
            source.dispose()
            _state.update { it.copy(error = if (e.message?.contains("MODERATED") == true) "Moderierter Kanal: keine Sprecherlaubnis" else "Mikrofon: ${e.message}") }
        }
    }

    private fun closeMic() {
        runCatching { micProducer?.close() }
        micProducer = null
        runCatching { micTrack?.dispose() }
        micTrack = null
        runCatching { micSource?.dispose() }
        micSource = null
        _state.update { it.copy(transmitting = false) }
    }

    fun setMuted(muted: Boolean) = scope.launch {
        _state.update { it.copy(muted = muted, deafened = if (!muted) false else it.deafened) }
        applyMuteState()
    }

    fun setDeafened(deafened: Boolean) = scope.launch {
        _state.update { it.copy(deafened = deafened) }
        applyMuteState()
    }

    fun selectRoute(route: AudioRoute) = scope.launch {
        audioRouter.select(route)
        _state.update { it.copy(route = route, routes = audioRouter.availableRoutes()) }
    }

    private fun effectiveMuted() = _state.value.muted || _state.value.deafened

    private fun applyMuteState() {
        val muted = effectiveMuted()
        micTrack?.setEnabled(!muted)
        micProducer?.let { if (muted) it.pause() else it.resume() }
        val volume = if (_state.value.deafened) 0.0 else 1.0
        consumers.values.forEach { (it.consumer.track as? AudioTrack)?.setVolume(volume) }
        if (_state.value.active) sendMuteState()
    }

    private fun sendMuteState() {
        session.send("voice:mute-state", jsonOf("muted" to effectiveMuted(), "deafened" to _state.value.deafened))
    }

    private fun hasMicPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------ consumers

    fun onConsume(data: JsonObject) {
        scope.launch {
            if (data.string("kind") != "audio" || data.bool("screenAudio") == true) return@launch
            if (!_state.value.active) return@launch
            if (recvTransport == null) pendingConsumes += data else consumeNow(data)
        }
    }

    private suspend fun consumeNow(data: JsonObject) {
        val transport = recvTransport ?: return
        val clientId = data.string("clientId") ?: return
        val consumerId = data.string("consumerId") ?: return
        consumers.entries.filter { it.value.clientId == clientId }.forEach { (id, peer) ->
            runCatching { peer.consumer.close() }
            consumers.remove(id)
        }
        try {
            val consumer = transport.consume(
                object : Consumer.Listener {
                    override fun onTransportClose(consumer: Consumer) {
                        scope.launch { consumers.remove(consumer.id) }
                    }
                },
                consumerId,
                data.string("producerId")!!,
                "audio",
                data.obj("rtpParameters").toString(),
            )
            (consumer.track as? AudioTrack)?.setVolume(if (_state.value.deafened) 0.0 else 1.0)
            consumers[consumerId] = PeerConsumer(clientId, consumer)
            session.request("voice:consumer-resume", jsonOf("consumerId" to consumerId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "consume failed for $clientId", e)
        }
    }

    fun onPeerGone(clientId: String) = closeConsumersOf(clientId)

    fun onPeerMicClosed(clientId: String) = closeConsumersOf(clientId)

    @Suppress("UNUSED_PARAMETER")
    fun onPeerMediaStopped(clientId: String, screen: Boolean) {
        // Only voice is consumed; screen/webcam consumers are never created on mobile.
    }

    private fun closeConsumersOf(clientId: String) {
        scope.launch {
            consumers.entries.filter { it.value.clientId == clientId }.forEach { (id, peer) ->
                runCatching { peer.consumer.close() }
                consumers.remove(id)
            }
            lastSpeech.remove(clientId)
        }
    }

    // ------------------------------------------------------------ transport listeners

    private val sendListener = object : SendTransport.Listener {
        override fun onConnect(transport: Transport, dtlsParameters: String) = connectTransport(transport, dtlsParameters)

        override fun onConnectionStateChange(transport: Transport, newState: String) = onTransportState(transport, newState)

        override fun onProduce(transport: Transport, kind: String, rtpParameters: String, appData: String?): String = runBlocking(Dispatchers.IO) {
            val reply = session.request(
                "voice:produce",
                jsonOf(
                    "transportId" to transport.id,
                    "kind" to kind,
                    "rtpParameters" to GimodiJson.parseToJsonElement(rtpParameters),
                    "appData" to GimodiJson.parseToJsonElement(appData?.ifBlank { null } ?: "{}"),
                ),
            )
            reply.data.string("producerId") ?: error("Keine Producer-ID")
        }

        override fun onProduceData(transport: Transport, sctpStreamParameters: String, label: String, protocol: String, appData: String?): String =
            error("Data channels are not supported")
    }

    private val recvListener = object : RecvTransport.Listener {
        override fun onConnect(transport: Transport, dtlsParameters: String) = connectTransport(transport, dtlsParameters)

        override fun onConnectionStateChange(transport: Transport, newState: String) = onTransportState(transport, newState)
    }

    private fun connectTransport(transport: Transport, dtlsParameters: String) {
        runBlocking(Dispatchers.IO) {
            session.request(
                "voice:connect-transport",
                jsonOf("transportId" to transport.id, "dtlsParameters" to GimodiJson.parseToJsonElement(dtlsParameters)),
            )
        }
    }

    private fun onTransportState(transport: Transport, newState: String) {
        if (newState != "failed" && newState != "disconnected") return
        if (!session.hasFeature("restart-ice")) return
        scope.launch {
            val now = System.currentTimeMillis()
            if (now - lastIceRestart < 5000) return@launch
            lastIceRestart = now
            try {
                val reply = session.request("voice:restart-ice", jsonOf("transportId" to transport.id))
                reply.data.obj("iceParameters")?.let { transport.restartIce(it.toString()) }
            } catch (e: Exception) {
                Log.w(TAG, "ICE restart failed", e)
            }
        }
    }

    // ------------------------------------------------------------ speaking detection

    private fun onLocalSamples(data: ByteArray) {
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var sum = 0.0
        val count = buffer.remaining()
        if (count == 0) return
        while (buffer.hasRemaining()) {
            val sample = buffer.get().toDouble() / Short.MAX_VALUE
            sum += sample * sample
        }
        if (sqrt(sum / count) > LOCAL_SPEECH_RMS) localLevelAt = System.currentTimeMillis()
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                for (peer in consumers.values) {
                    val level = runCatching { audioLevel(GimodiJson.parseToJsonElement(peer.consumer.stats)) }.getOrNull() ?: continue
                    if (level > REMOTE_SPEECH_LEVEL) lastSpeech[peer.clientId] = now
                }
                val me = session.state.value.clientId
                val speaking = lastSpeech.filterValues { now - it < SPEECH_HOLD_MS }.keys.toMutableSet()
                if (me != null && micProducer != null && !effectiveMuted() && now - localLevelAt < SPEECH_HOLD_MS) speaking += me
                if (speaking != _state.value.speaking) _state.update { it.copy(speaking = speaking) }
                delay(STATS_INTERVAL_MS)
            }
        }
    }

    /**
     * Reduces the router capabilities to audio. The client only sends and receives voice; with video
     * codecs, libmediasoupclient's RTX handling fails on some devices ("type_error.305"), and the
     * server then also skips creating video consumers for this client.
     */
    private fun audioOnly(caps: JsonObject): JsonObject {
        fun JsonElement.isAudio() = ((this as? JsonObject)?.get("kind") as? JsonPrimitive)?.content == "audio"
        return JsonObject(
            caps + mapOf(
                "codecs" to JsonArray((caps["codecs"] as? JsonArray).orEmpty().filter { it.isAudio() }),
                "headerExtensions" to JsonArray((caps["headerExtensions"] as? JsonArray).orEmpty().filter { it.isAudio() }),
            ),
        )
    }

    /** Finds the audioLevel of an inbound-rtp entry in a WebRTC stats report of unknown shape. */
    private fun audioLevel(element: JsonElement): Double? = when (element) {
        is JsonArray -> element.firstNotNullOfOrNull { audioLevel(it) }
        is JsonObject -> {
            val type = (element["type"] as? JsonPrimitive)?.content
            val level = (element["audioLevel"] as? JsonPrimitive)?.doubleOrNull
            if (type == "inbound-rtp" && level != null) level else element.values.firstNotNullOfOrNull { audioLevel(it) }
        }
        else -> null
    }

    companion object {
        private const val TAG = "GimodiVoice"
        private const val LOCAL_SPEECH_RMS = 0.02
        private const val REMOTE_SPEECH_LEVEL = 0.02
        private const val SPEECH_HOLD_MS = 400L
        private const val STATS_INTERVAL_MS = 200L
    }
}
