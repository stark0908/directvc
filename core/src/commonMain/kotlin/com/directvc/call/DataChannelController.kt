package com.directvc.call

import com.directvc.common.currentTimeMillis
import com.directvc.json.JSONObject
import com.directvc.media.VideoQualityMode

interface DataChannelListener {
    fun onEndCallReceived()
    fun onCameraStateChanged(isOn: Boolean)
    fun onRemoteMuteStateChanged(isMuted: Boolean) {}
    fun onPausedStateChanged(isPaused: Boolean)
    fun onVideoPausedStateChanged(isVideoPaused: Boolean)
    fun onReconnectRequested()
    fun onEncryptedMessageReceived(encJson: JSONObject)
    fun onKeyframeRequested()
    fun onQualityPreferenceReceived(mode: VideoQualityMode) {}
    fun onDataChannelOpen() {}
}

class DataChannelController(
    private val listener: DataChannelListener,
    private val dispatch: (() -> Unit) -> Unit = { it() },
    private val callIdProvider: () -> String? = { null }
) {
    private var channelToken = Any()

    var channel: DataPipe? = null
        set(value) {
            if (field != value) {
                try {
                    field?.stopListening()
                } catch (_: Throwable) {}
                channelToken = Any()
                field = value
                val token = channelToken
                value?.listen({ notifyOpen(token) }) { receive(it, token) }
                notifyOpen(token)
            }
        }

    fun isDataChannelOpen(): Boolean {
        return channel?.isOpen == true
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

    fun sendQualityPreference(mode: VideoQualityMode): Boolean {
        val json = JSONObject().apply {
            put("t", "quality_pref")
            put("pref", mode.wireValue)
            put("ts", currentTimeMillis())
        }
        return sendMessage(json)
    }

    fun sendEncryptedPayload(encJson: JSONObject): Boolean {
        return sendMessage(encJson)
    }

    private fun sendMessage(json: JSONObject): Boolean {
        val dc = channel ?: return false
        if (!dc.isOpen) return false

        val callId = callIdProvider()
        val message = if (callId.isNullOrBlank()) json else CallAttemptCorrelation.tag(json, callId)
        return dc.send(message.toString().encodeToByteArray())
    }

    private fun notifyOpen(token: Any) {
        dispatch {
            if (channelToken === token && channel?.isOpen == true) listener.onDataChannelOpen()
        }
    }

    private fun receive(data: ByteArray, token: Any) {
        val text = data.decodeToString()
        val expectedId = callIdProvider()
        dispatch {
            if (channelToken === token && expectedId == callIdProvider()) handleMessage(text, expectedId)
        }
    }

    private fun handleMessage(text: String, callId: String?) {
        try {
            val json = JSONObject(text)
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
                    listener.onQualityPreferenceReceived(VideoQualityMode.fromWire(json.optString("pref")))
                }
                "enc" -> listener.onEncryptedMessageReceived(json)
            }
        } catch (_: Exception) {}
    }

    fun close() {
        channelToken = Any()
        try {
            channel?.stopListening()
            channel?.close()
        } catch (_: Throwable) {}
        channel = null
    }
}
