package com.directvc.call

/** The direct connection's message channel, as either app's WebRTC library provides it. */
interface DataPipe {
    val isOpen: Boolean
    fun send(data: ByteArray): Boolean
    /** Both are called on any thread, until [stopListening]. */
    fun listen(onState: () -> Unit, onMessage: (ByteArray) -> Unit)
    fun stopListening()
    fun close()
}
