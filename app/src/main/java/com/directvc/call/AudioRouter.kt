package com.directvc.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioFocusRequest
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

import com.directvc.ui.UiState.AudioDevice

interface AudioFocusListener {
    fun onAudioFocusLost(attemptId: String)
    fun onAudioFocusGained(attemptId: String)
    fun onAudioRouteChanged(attemptId: String, actual: AudioDevice?, available: Set<AudioDevice>, failed: Boolean)
}

class AudioRouter(
    private val context: Context,
    private val listener: AudioFocusListener
) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var proximityWakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var attemptId: String? = null
    private var generation = 0L
    private var deviceCallback: AudioDeviceCallback? = null
    private var routeCallback: AudioManager.OnCommunicationDeviceChangedListener? = null

    val currentRoute: AudioDevice? get() = routeOf(audioManager.communicationDevice)
    val availableRoutes: Set<AudioDevice>
        get() = audioManager.availableCommunicationDevices.mapNotNull(::routeOf).toSet()

    private fun routeOf(device: AudioDeviceInfo?): AudioDevice? = when (device?.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioDevice.SPEAKER
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioDevice.EARPIECE
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioDevice.BLUETOOTH
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET -> AudioDevice.WIRED
        else -> null
    }

    private fun reportRoute(failed: Boolean = false) {
        val id = attemptId ?: return
        val actual: AudioDevice?
        val available: Set<AudioDevice>
        try {
            actual = currentRoute
            available = availableRoutes
        } catch (e: Exception) {
            listener.onAudioRouteChanged(id, null, emptySet(), true)
            return
        }
        listener.onAudioRouteChanged(id, actual, available, failed)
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

    fun requestAudioFocus(id: String): Boolean {
        abandonAudioFocus()
        attemptId = id
        val token = ++generation
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
            if (generation == token && attemptId == id) {
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener.onAudioFocusLost(id)
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                        routeAudioAutomatically()
                        listener.onAudioFocusGained(id)
                    }
                }
            }
        }
        deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>?) {
                if (generation == token) routeAudioAutomatically()
            }
            override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>?) {
                if (generation == token) routeAudioAutomatically()
            }
        }.also { audioManager.registerAudioDeviceCallback(it, Handler(Looper.getMainLooper())) }
        routeCallback = AudioManager.OnCommunicationDeviceChangedListener {
            if (generation == token) reportRoute()
        }.also { audioManager.addOnCommunicationDeviceChangedListener(context.mainExecutor, it) }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
            .setWillPauseWhenDucked(true)
            .build()
        audioFocusRequest = request
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun abandonAudioFocus() {
        ++generation
        attemptId = null
        stopProximitySensor()
        deviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        deviceCallback = null
        routeCallback?.let { audioManager.removeOnCommunicationDeviceChangedListener(it) }
        routeCallback = null
        audioManager.clearCommunicationDevice()
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    fun selectNextAudioDevice() {
        val available = availableRoutes.toList()
        if (available.isNotEmpty()) setAudioDevice(available[(available.indexOf(currentRoute) + 1) % available.size])
    }

    fun setAudioDevice(device: AudioDevice) {
        if (attemptId == null) return
        val success = try {
            val target = audioManager.availableCommunicationDevices.firstOrNull { routeOf(it) == device }
            target != null && audioManager.setCommunicationDevice(target)
        }
        catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("AudioRoute", e.javaClass.simpleName)
            false
        }
        // A successful request can still precede the actual route change notification.
        reportRoute(failed = !success)
    }

    fun routeAudioAutomatically() {
        if (attemptId == null) return
        val available = availableRoutes
        val target = listOf(AudioDevice.BLUETOOTH, AudioDevice.WIRED, AudioDevice.SPEAKER)
            .firstOrNull { it in available }
        if (target != null) setAudioDevice(target) else reportRoute(failed = true)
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
