package com.directvc.call

import com.directvc.media.VideoQualityMode
import com.directvc.session.TestDataChannelWrapper
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.DataChannel
import java.nio.ByteBuffer

class DataChannelScopeTest {
    private class Channel : IDataChannelWrapper {
        lateinit var observer: DataChannel.Observer
        override fun state() = DataChannel.State.OPEN
        override fun send(buffer: DataChannel.Buffer) = true
        override fun registerObserver(observer: DataChannel.Observer) { this.observer = observer }
        override fun unregisterObserver() {}
        override fun close() {}
    }
    private class Listener : DataChannelListener {
        var ended = 0
        var opened = 0
        val qualityPreferences = mutableListOf<VideoQualityMode>()
        override fun onEndCallReceived() { ended++ }
        override fun onDataChannelOpen() { opened++ }
        override fun onCameraStateChanged(isOn: Boolean) {}
        override fun onPausedStateChanged(isPaused: Boolean) {}
        override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {}
        override fun onReconnectRequested() {}
        override fun onEncryptedMessageReceived(encJson: JSONObject) {}
        override fun onKeyframeRequested() {}
        override fun onQualityPreferenceReceived(mode: VideoQualityMode) { qualityPreferences += mode }
    }
    private fun end(id: String) = DataChannel.Buffer(ByteBuffer.wrap(
        JSONObject().put("t", "end_call").put("call_id", id).toString().toByteArray()), false)

    @Test fun queuedAndLateCallbacksFromOldChannelAreIgnoredEvenWithSameCallId() {
        val queue = ArrayDeque<() -> Unit>()
        val listener = Listener()
        val controller = DataChannelController(listener, { queue.addLast(it) }) { "a" }
        val old = Channel()
        controller.channelWrapper = old
        old.observer.onMessage(end("a"))
        val current = Channel()
        controller.channelWrapper = current
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(0, listener.ended)
        assertEquals(1, listener.opened)
        old.observer.onMessage(end("a"))
        current.observer.onMessage(end("a"))
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, listener.ended)
        current.observer.onMessage(end("a"))
        controller.close()
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, listener.ended)
    }

    @Test fun attemptIsCheckedAgainWhenQueuedMessageIsConsumed() {
        var id = "old"
        val queue = ArrayDeque<() -> Unit>()
        val listener = Listener()
        val controller = DataChannelController(listener, { queue.addLast(it) }) { id }
        controller.onMessage(end("old"))
        id = "new"
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(0, listener.ended)
        controller.onMessage(end("new"))
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, listener.ended)
    }

    @Test fun qualityPreferencesRoundTripAndUnsupportedValuesFallBackToHd() {
        val listener = Listener()
        val controller = DataChannelController(listener, callIdProvider = { "call" })
        val channel = TestDataChannelWrapper(DataChannel.State.OPEN)
        controller.channelWrapper = channel

        val modes = listOf(VideoQualityMode.SD, VideoQualityMode.HD, VideoQualityMode.FHD)
        modes.forEach { assertTrue(controller.sendQualityPreference(it)) }
        assertEquals(listOf("540p", "720p", "1080p"), channel.sentJsons.map { it.getString("pref") })
        channel.sentJsons.forEach(channel::deliver)
        channel.deliver(JSONObject().put("t", "quality_pref").put("call_id", "call").put("pref", "future"))
        channel.deliver(JSONObject().put("t", "quality_pref").put("call_id", "call"))
        assertEquals(modes + listOf(VideoQualityMode.HD, VideoQualityMode.HD), listener.qualityPreferences)
    }
}
