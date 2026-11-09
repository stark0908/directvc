package com.directvc.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioFocusRequest
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

import com.directvc.ui.UiState.AudioDevice

interface AudioFocusListener {
    fun onAudioFocusLost()
    fun onAudioFocusGained()
}

class AudioRouter(
    private val context: Context,
    private val listener: AudioFocusListener
) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var proximityWakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var isDeviceCallbackRegistered = false

    var currentRoute: AudioDevice = AudioDevice.SPEAKER
        private set

    private val audioDeviceCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                routeAudioAutomatically()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                routeAudioAutomatically()
            }
        }
    } else null

    private val afChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                listener.onAudioFocusLost()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                routeAudioAutomatically()
                listener.onAudioFocusGained()
            }
        }
    }

    /**
     * Section 6.5: Call-Scoped Proximity Sensor.
     * Active ONLY during active calls to prevent cheek touches.
     */
    fun startProximitySensor() {
        try {
            if (proximityWakeLock == null && powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                proximityWakeLock = powerManager.newWakeLock(
                    PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                    "directvc:proximity_lock"
                )
            }
            if (proximityWakeLock?.isHeld == false) {
                proximityWakeLock?.acquire()
            }
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("ProximitySensor", t.javaClass.simpleName)
        }
    }

    /**
     * Released immediately when leaving InCall state.
     */
    fun stopProximitySensor() {
        try {
            if (proximityWakeLock?.isHeld == true) {
                proximityWakeLock?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("ProximitySensor", t.javaClass.simpleName)
        }
    }

    fun requestAudioFocus(): Boolean {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION

        if (!isDeviceCallbackRegistered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioDeviceCallback != null) {
            try {
                audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
                isDeviceCallbackRegistered = true
            } catch (_: Throwable) {}
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val playbackAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(playbackAttributes)
                .setOnAudioFocusChangeListener(afChangeListener)
                .build()

            audioFocusRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                afChangeListener,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.AUDIOFOCUS_GAIN
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    fun abandonAudioFocus() {
        stopProximitySensor()
        if (isDeviceCallbackRegistered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioDeviceCallback != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
            } catch (_: Throwable) {}
            isDeviceCallbackRegistered = false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                audioManager.clearCommunicationDevice()
            } catch (_: Throwable) {}
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(afChangeListener)
        }
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    /**
     * Cycles through available devices: Speaker -> Earpiece -> Bluetooth (if connected).
     */
    fun selectNextAudioDevice(): AudioDevice {
        val available = getAvailableDevices()
        val nextIndex = (available.indexOf(currentRoute) + 1) % available.size
        val target = available[nextIndex]
        setAudioDevice(target)
        return target
    }

    fun setAudioDevice(device: AudioDevice) {
        currentRoute = device
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = audioManager.availableCommunicationDevices
            val targetInfo = when (device) {
                AudioDevice.SPEAKER -> commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                AudioDevice.EARPIECE -> commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                AudioDevice.BLUETOOTH -> commDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            }
            if (targetInfo != null) {
                audioManager.setCommunicationDevice(targetInfo)
            }
        } else {
            @Suppress("DEPRECATION")
            when (device) {
                AudioDevice.SPEAKER -> {
                    audioManager.isSpeakerphoneOn = true
                    audioManager.isBluetoothScoOn = false
                }
                AudioDevice.EARPIECE -> {
                    audioManager.isSpeakerphoneOn = false
                    audioManager.isBluetoothScoOn = false
                }
                AudioDevice.BLUETOOTH -> {
                    audioManager.isSpeakerphoneOn = false
                    audioManager.isBluetoothScoOn = true
                }
            }
        }
    }

    fun isBluetoothConnected(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return audioManager.availableCommunicationDevices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        }
        @Suppress("DEPRECATION")
        return audioManager.isBluetoothScoOn
    }

    private fun getAvailableDevices(): List<AudioDevice> {
        val list = mutableListOf(AudioDevice.SPEAKER, AudioDevice.EARPIECE)
        if (isBluetoothConnected()) {
            list.add(AudioDevice.BLUETOOTH)
        }
        return list
    }

    /**
     * Section 2.4 & 6.4: Bluetooth or wired headset connects -> audio moves to it automatically.
     * Earbuds disconnect -> audio moves to built-in Loudspeaker immediately (avoiding silent earpiece trap).
     */
    fun routeAudioAutomatically() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val availableDevices = audioManager.availableCommunicationDevices

            // Prefer Bluetooth SCO or BLE_HEADSET (exclude A2DP from communication routing, as A2DP lacks mic)
            val bluetoothDevice = availableDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            // Next prefer wired headset/headphones
            val wiredDevice = availableDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            // Fallback to built-in speakerphone
            val speakerDevice = availableDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }

            val targetDevice = bluetoothDevice ?: wiredDevice ?: speakerDevice
            if (targetDevice != null) {
                audioManager.setCommunicationDevice(targetDevice)
                currentRoute = when (targetDevice.type) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioDevice.SPEAKER
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioDevice.EARPIECE
                    else -> AudioDevice.BLUETOOTH
                }
            }
        } else {
            @Suppress("DEPRECATION")
            if (audioManager.isBluetoothScoOn || audioManager.isWiredHeadsetOn) {
                audioManager.isSpeakerphoneOn = false
                currentRoute = AudioDevice.BLUETOOTH
            } else {
                audioManager.isSpeakerphoneOn = true
                currentRoute = AudioDevice.SPEAKER
            }
        }
    }

    /**
     * Section 2.4: Play a short sound when call connects so nobody is connected without noticing.
     */
    fun playConnectChime() {
        try {
            val toneGen = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80)
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 150)
            Handler(Looper.getMainLooper()).postDelayed({
                toneGen.release()
            }, 200)
        } catch (_: Exception) {}
    }
}
