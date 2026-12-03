package app.gimodi.android.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

enum class AudioRoute(val label: String) {
    Speaker("Lautsprecher"),
    Earpiece("Hörmuschel"),
    Headset("Kopfhörer"),
    Bluetooth("Bluetooth"),
}

/** Switches the audio mode and output device for a voice session. */
class AudioRouter(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    var route: AudioRoute = AudioRoute.Speaker
        private set

    fun availableRoutes(): List<AudioRoute> {
        val routes = mutableListOf(AudioRoute.Speaker)
        if (hasEarpiece()) routes += AudioRoute.Earpiece
        if (deviceFor(AudioRoute.Headset) != null || legacyHeadsetConnected()) routes += AudioRoute.Headset
        if (deviceFor(AudioRoute.Bluetooth) != null) routes += AudioRoute.Bluetooth
        return routes
    }

    fun start() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .build()
        audioManager.requestAudioFocus(request)
        focusRequest = request
        val available = availableRoutes()
        select(
            when {
                AudioRoute.Bluetooth in available -> AudioRoute.Bluetooth
                AudioRoute.Headset in available -> AudioRoute.Headset
                else -> AudioRoute.Speaker
            },
        )
    }

    fun select(target: AudioRoute) {
        route = target
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val device = deviceFor(target)
            if (device != null) audioManager.setCommunicationDevice(device) else audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            when (target) {
                AudioRoute.Speaker -> {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                    audioManager.isSpeakerphoneOn = true
                }
                AudioRoute.Bluetooth -> {
                    audioManager.isSpeakerphoneOn = false
                    audioManager.startBluetoothSco()
                    audioManager.isBluetoothScoOn = true
                }
                else -> {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                    audioManager.isSpeakerphoneOn = false
                }
            }
        }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            run {
                audioManager.stopBluetoothSco()
                audioManager.isBluetoothScoOn = false
                audioManager.isSpeakerphoneOn = false
            }
        }
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    private fun hasEarpiece(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }

    private fun legacyHeadsetConnected(): Boolean = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    private fun deviceFor(route: AudioRoute): AudioDeviceInfo? {
        val types = when (route) {
            AudioRoute.Speaker -> setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            AudioRoute.Earpiece -> setOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            AudioRoute.Headset -> setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
            AudioRoute.Bluetooth -> setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.availableCommunicationDevices
        } else {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }
        return candidates.firstOrNull { it.type in types }
    }
}
