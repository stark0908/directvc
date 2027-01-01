package com.directvc.call

import com.directvc.media.VideoQualityMode
import com.directvc.session.TestDataPipe
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DataChannelScopeTest {
    private class Channel : DataPipe {
        lateinit var receive: (ByteArray) -> Unit
        override val isOpen = true
        override fun send(data: ByteArray) = true
        override fun listen(onState: () -> Unit, onMessage: (ByteArray) -> Unit) { receive = onMessage }
        override fun stopListening() {}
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
    private fun end(id: String) = JSONObject().put("t", "end_call").put("call_id", id)

    @Test fun queuedAndLateCallbacksFromOldChannelAreIgnoredEvenWithSameCallId() {
        val queue = ArrayDeque<() -> Unit>()
        val listener = Listener()
        val controller = DataChannelController(listener, { queue.addLast(it) }) { "a" }
        val old = Channel()
        controller.channel = old
        old.receive(end("a").toString().toByteArray())
        val current = Channel()
        controller.channel = current
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(0, listener.ended)
        assertEquals(1, listener.opened)
        old.receive(end("a").toString().toByteArray())
        current.receive(end("a").toString().toByteArray())
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, listener.ended)
        current.receive(end("a").toString().toByteArray())
        controller.close()
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, listener.ended)
    }

    @Test fun attemptIsCheckedAgainWhenQueuedMessageIsConsumed() {
        var id = "old"
        val queue = ArrayDeque<() -> Unit>()
        val listener = Listener()
        val controller = DataChannelController(listener, { queue.addLast(it) }) { id }
        val channel = TestDataPipe(isOpen = true)
        controller.channel = channel
        channel.deliver(end("old"))
        id = "new"
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(0, listener.ended)
        channel.deliver(end("new"))
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, listener.ended)
    }

    @Test fun qualityPreferencesRoundTripAndUnsupportedValuesFallBackToHd() {
        val listener = Listener()
        val controller = DataChannelController(listener, callIdProvider = { "call" })
        val channel = TestDataPipe(isOpen = true)
        controller.channel = channel

        val modes = listOf(VideoQualityMode.SD, VideoQualityMode.HD, VideoQualityMode.FHD)
        modes.forEach { assertTrue(controller.sendQualityPreference(it)) }
        assertEquals(listOf("540p", "720p", "1080p"), channel.sentJsons.map { it.getString("pref") })
        channel.sentJsons.forEach(channel::deliver)
        channel.deliver(JSONObject().put("t", "quality_pref").put("call_id", "call").put("pref", "future"))
        channel.deliver(JSONObject().put("t", "quality_pref").put("call_id", "call"))
        assertEquals(modes + listOf(VideoQualityMode.HD, VideoQualityMode.HD), listener.qualityPreferences)
    }
}
