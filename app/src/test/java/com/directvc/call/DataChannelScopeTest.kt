package com.directvc.call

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
        override fun onEndCallReceived() { ended++ }
        override fun onDataChannelOpen() { opened++ }
        override fun onCameraStateChanged(isOn: Boolean) {}
        override fun onPausedStateChanged(isPaused: Boolean) {}
        override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {}
        override fun onReconnectRequested() {}
        override fun onEncryptedMessageReceived(encJson: JSONObject) {}
        override fun onKeyframeRequested() {}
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
}
