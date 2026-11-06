package com.directvc.call

import org.json.JSONObject
import org.webrtc.DataChannel
import java.nio.ByteBuffer

interface DataChannelListener {
    fun onEndCallReceived()
    fun onCameraStateChanged(isOn: Boolean)
    fun onPausedStateChanged(isPaused: Boolean)
    fun onVideoPausedStateChanged(isVideoPaused: Boolean)
    fun onReconnectRequested()
    fun onEncryptedMessageReceived(encJson: JSONObject)
    fun onKeyframeRequested()
}

class DataChannelController(
    private val listener: DataChannelListener
) : DataChannel.Observer {

    var dataChannel: DataChannel? = null
        set(value) {
            field = value
            value?.registerObserver(this)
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

    fun sendReconnect() {
        val json = JSONObject().apply { put("t", "reconnect") }
        sendMessage(json)
    }

    fun sendKeyframeRequest() {
        val json = JSONObject().apply { put("t", "request_keyframe") }
        sendMessage(json)
    }

    fun sendEncryptedPayload(encJson: JSONObject) {
        sendMessage(encJson)
    }

    private fun sendMessage(json: JSONObject) {
        val dc = dataChannel ?: return
        if (dc.state() != DataChannel.State.OPEN) return

        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        val buffer = DataChannel.Buffer(ByteBuffer.wrap(bytes), false)
        dc.send(buffer)
    }

    override fun onBufferedAmountChange(previousAmount: Long) {}

    override fun onStateChange() {}

    override fun onMessage(buffer: DataChannel.Buffer) {
        val bytes = ByteArray(buffer.data.remaining())
        buffer.data.get(bytes)
        val text = String(bytes, Charsets.UTF_8)

        try {
            val json = JSONObject(text)
            when (json.optString("t")) {
                "end_call" -> listener.onEndCallReceived()
                "camera" -> listener.onCameraStateChanged(json.optBoolean("on", true))
                "paused" -> listener.onPausedStateChanged(json.optBoolean("on", false))
                "video_paused" -> listener.onVideoPausedStateChanged(json.optBoolean("on", false))
                "reconnect" -> listener.onReconnectRequested()
                "request_keyframe" -> listener.onKeyframeRequested()
                "enc" -> listener.onEncryptedMessageReceived(json)
            }
        } catch (_: Exception) {}
    }

    fun close() {
        dataChannel?.unregisterObserver()
        dataChannel?.close()
        dataChannel = null
    }
}
