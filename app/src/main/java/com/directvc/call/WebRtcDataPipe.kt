package com.directvc.call

import org.webrtc.DataChannel
import java.nio.ByteBuffer

class WebRtcDataPipe(private val dc: DataChannel) : DataPipe {
    override val isOpen: Boolean get() = dc.state() == DataChannel.State.OPEN
    override fun send(data: ByteArray): Boolean = dc.send(DataChannel.Buffer(ByteBuffer.wrap(data), false))
    override fun listen(onState: () -> Unit, onMessage: (ByteArray) -> Unit) = dc.registerObserver(object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {}
        override fun onStateChange() = onState()
        override fun onMessage(buffer: DataChannel.Buffer) = onMessage(ByteArray(buffer.data.remaining()).also { buffer.data.get(it) })
    })
    override fun stopListening() = dc.unregisterObserver()
    override fun close() = dc.close()
}
