package com.directvc.call

import org.json.JSONObject
import org.webrtc.DataChannel
import java.nio.ByteBuffer

interface DataChannelListener {
    fun onEndCallReceived()
    fun onCameraStateChanged(isOn: Boolean)
    fun onRemoteMuteStateChanged(isMuted: Boolean) {}
    fun onPausedStateChanged(isPaused: Boolean)
    fun onVideoPausedStateChanged(isVideoPaused: Boolean)
    fun onReconnectRequested()
    fun onEncryptedMessageReceived(encJson: JSONObject)
    fun onKeyframeRequested()
    fun onQualityPreferenceReceived(is1080p: Boolean) {}
    fun onDataChannelOpen() {}
}

interface IDataChannelWrapper {
    fun state(): DataChannel.State
    fun send(buffer: DataChannel.Buffer): Boolean
    fun registerObserver(observer: DataChannel.Observer)
    fun unregisterObserver()
    fun close()
}

class RealDataChannelWrapper(private val dc: DataChannel) : IDataChannelWrapper {
    override fun state(): DataChannel.State = dc.state()
    override fun send(buffer: DataChannel.Buffer): Boolean = dc.send(buffer)
    override fun registerObserver(observer: DataChannel.Observer) = dc.registerObserver(observer)
    override fun unregisterObserver() = dc.unregisterObserver()
    override fun close() = dc.close()
}

class DataChannelController(
    private val listener: DataChannelListener,
    private val callIdProvider: () -> String? = { null }
) : DataChannel.Observer {

    var channelWrapper: IDataChannelWrapper? = null
        set(value) {
            if (field != value) {
                try {
                    field?.unregisterObserver()
                } catch (_: Throwable) {}
                field = value
                value?.registerObserver(this)
                if (value?.state() == DataChannel.State.OPEN) {
                    listener.onDataChannelOpen()
                }
            }
        }

    var dataChannel: DataChannel?
        get() = null
        set(value) {
            channelWrapper = if (value != null) RealDataChannelWrapper(value) else null
        }

    fun isDataChannelOpen(): Boolean {
        return channelWrapper?.state() == DataChannel.State.OPEN
    }

    fun sendEndCall() {
        val json = JSONObject().apply { put("t", "end_call") }
        sendMessage(json)
    }

    fun sendCameraState(isOn: Boolean) {
        val json = JSONObject().apply {
            put("t", "camera")
            put("on", isOn)
        }
        sendMessage(json)
    }

    fun sendMuteState(isMuted: Boolean) {
        val json = JSONObject().apply {
            put("t", "mute")
            put("on", isMuted)
        }
        sendMessage(json)
    }

    fun sendPausedState(isPaused: Boolean) {
        val json = JSONObject().apply {
            put("t", "paused")
            put("on", isPaused)
        }
        sendMessage(json)
    }

    fun sendVideoPausedState(isVideoPaused: Boolean) {
        val json = JSONObject().apply {
            put("t", "video_paused")
            put("on", isVideoPaused)
        }
        sendMessage(json)
    }

    fun sendReconnect(): Boolean {
        val json = JSONObject().apply { put("t", "reconnect") }
        return sendMessage(json)
    }

    fun sendKeyframeRequest() {
        val json = JSONObject().apply { put("t", "request_keyframe") }
        sendMessage(json)
    }

    fun sendQualityPreference(is1080p: Boolean): Boolean {
        val json = JSONObject().apply {
            put("t", "quality_pref")
            put("pref", if (is1080p) "1080p" else "720p")
            put("ts", System.currentTimeMillis())
        }
        return sendMessage(json)
    }

    fun sendEncryptedPayload(encJson: JSONObject): Boolean {
        return sendMessage(encJson)
    }

    private fun sendMessage(json: JSONObject): Boolean {
        val dc = channelWrapper ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false

        val callId = callIdProvider()
        val message = if (callId.isNullOrBlank()) json else CallAttemptCorrelation.tag(json, callId)
        val bytes = message.toString().toByteArray(Charsets.UTF_8)
        val buffer = DataChannel.Buffer(ByteBuffer.wrap(bytes), false)
        return dc.send(buffer)
    }

    override fun onBufferedAmountChange(previousAmount: Long) {}

    override fun onStateChange() {
        if (channelWrapper?.state() == DataChannel.State.OPEN) {
            listener.onDataChannelOpen()
        }
    }

    override fun onMessage(buffer: DataChannel.Buffer) {
        val bytes = ByteArray(buffer.data.remaining())
        buffer.data.get(bytes)
        val text = String(bytes, Charsets.UTF_8)

        try {
            val json = JSONObject(text)
            val callId = callIdProvider()
            if (!callId.isNullOrBlank()) {
                if (!CallAttemptCorrelation.matches(json, callId)) return
                json.remove(CallAttemptCorrelation.FIELD)
            }
            when (json.optString("t")) {
                "end_call" -> listener.onEndCallReceived()
                "camera" -> listener.onCameraStateChanged(json.optBoolean("on", true))
                "mute" -> listener.onRemoteMuteStateChanged(json.optBoolean("on", false))
                "paused" -> listener.onPausedStateChanged(json.optBoolean("on", false))
                "video_paused" -> listener.onVideoPausedStateChanged(json.optBoolean("on", false))
                "reconnect" -> listener.onReconnectRequested()
                "request_keyframe" -> listener.onKeyframeRequested()
                "quality_pref" -> {
                    val is1080p = json.optString("pref", "720p").equals("1080p", ignoreCase = true)
                    listener.onQualityPreferenceReceived(is1080p)
                }
                "enc" -> listener.onEncryptedMessageReceived(json)
            }
        } catch (_: Exception) {}
    }

    fun close() {
        try {
            channelWrapper?.unregisterObserver()
            channelWrapper?.close()
        } catch (_: Throwable) {}
        channelWrapper = null
    }
}
