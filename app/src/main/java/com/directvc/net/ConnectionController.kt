package com.directvc.net

import com.directvc.common.Observable
import com.directvc.log.DeviceLog

enum class ConnectionStatus { DISCONNECTED, CONNECTING, OPEN, AUTHORIZED, RETRYING, REJECTED }

data class ConnectionModel(
    val generation: Long = 0,
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val peerOnline: Boolean = false,
    val rejectionCode: Int? = null
) {
    val authorized: Boolean get() = status == ConnectionStatus.AUTHORIZED
}

sealed class ConnectionEvent(open val generation: Long) {
    data class Connect(override val generation: Long) : ConnectionEvent(generation)
    data class Opened(override val generation: Long) : ConnectionEvent(generation)
    data class Authorized(override val generation: Long) : ConnectionEvent(generation)
    data class Presence(override val generation: Long, val online: Boolean) : ConnectionEvent(generation)
    data class Lost(override val generation: Long) : ConnectionEvent(generation)
    data class Rejected(override val generation: Long, val code: Int) : ConnectionEvent(generation)
    data class Disconnect(override val generation: Long) : ConnectionEvent(generation)
}

fun reduceConnection(state: ConnectionModel, event: ConnectionEvent): ConnectionModel {
    if (event is ConnectionEvent.Connect && event.generation >= state.generation) {
        return ConnectionModel(event.generation, ConnectionStatus.CONNECTING)
    }
    if (event is ConnectionEvent.Disconnect && event.generation > state.generation) return ConnectionModel(event.generation)
    if (event.generation != state.generation || state.status == ConnectionStatus.DISCONNECTED) return state
    return when (event) {
        is ConnectionEvent.Opened -> if (state.authorized) state else state.copy(status = ConnectionStatus.OPEN)
        is ConnectionEvent.Authorized -> state.copy(status = ConnectionStatus.AUTHORIZED, rejectionCode = null)
        is ConnectionEvent.Presence -> if (state.authorized) state.copy(peerOnline = event.online) else state
        is ConnectionEvent.Lost -> state.copy(status = ConnectionStatus.RETRYING, peerOnline = false)
        is ConnectionEvent.Rejected -> state.copy(status = ConnectionStatus.REJECTED, peerOnline = false, rejectionCode = event.code)
        is ConnectionEvent.Connect, is ConnectionEvent.Disconnect -> state
    }
}

/** Owns transport lifetime; SignalingClient retains its existing retry/backoff policy. */
class ConnectionController(
    private val factory: (SignalingListener) -> SignalingClient,
    private val delegate: SignalingListener,
    val mode: String = "call"
) {
    private val model = Observable(ConnectionModel())
    val state: ConnectionModel get() = model.value
    val isAuthenticated: Boolean get() = state.authorized
    private var generation = 0L
    private var client: SignalingClient? = null

    fun observe(observer: (ConnectionModel) -> Unit): () -> Unit = model.observe(observer)

    fun connect() {
        if (client?.socketState in setOf(SignalingClient.SocketState.CONNECTING, SignalingClient.SocketState.OPEN)) return
        if (client == null) generation++
        val expected = generation
        accept(ConnectionEvent.Connect(expected))
        if (expected != generation) return
        try {
            if (client == null) {
                val created = factory(listener(expected))
                if (expected != generation) {
                    created.disconnect()
                    return
                }
                client = created
            }
            client?.connect()
        } catch (e: Exception) {
            failed(expected, e)
        }
    }

    fun disconnect() {
        val captured = client
        client = null
        generation++
        accept(ConnectionEvent.Disconnect(generation))
        try {
            captured?.disconnect()
        } catch (e: Exception) {
            DeviceLog.logError("ConnectionCleanup", e.javaClass.simpleName)
        }
    }

    fun sendRelay(data: String) {
        val expected = generation
        try {
            client?.sendRelay(data)
        } catch (e: Exception) {
            failed(expected, e)
        }
    }

    private fun failed(expected: Long, error: Exception) {
        DeviceLog.logError("ConnectionEffect", error.javaClass.simpleName)
        if (generation != expected) return
        accept(ConnectionEvent.Lost(expected))
        if (generation == expected) delegate.onServerUnreachable("Unable to connect to server.")
    }

    private fun accept(event: ConnectionEvent) {
        val previous = state
        val next = reduceConnection(previous, event)
        DeviceLog.logTransition("CONNECTION", previous.status.name, event.javaClass.simpleName,
            next.status.name, "generation_${event.generation}", emptyList())
        model.set(next)
    }

    private fun listener(expected: Long) = object : SignalingListener {
        private fun current(action: () -> Unit) { if (expected == generation) action() }
        private fun deliver(event: ConnectionEvent, action: () -> Unit) = current {
            accept(event)
            current(action)
        }
        override fun onConnectedToServer() = deliver(ConnectionEvent.Opened(expected)) { delegate.onConnectedToServer() }
        override fun onAuthOk() = current {
            if (!state.authorized) deliver(ConnectionEvent.Authorized(expected)) { delegate.onAuthOk() }
        }
        override fun onPeerPresent() = current {
            if (state.authorized) deliver(ConnectionEvent.Presence(expected, true)) { delegate.onPeerPresent() }
        }
        override fun onPeerLeft() = current {
            if (state.authorized) deliver(ConnectionEvent.Presence(expected, false)) { delegate.onPeerLeft() }
        }
        override fun onServerUnreachable(error: String) = deliver(ConnectionEvent.Lost(expected)) { delegate.onServerUnreachable(error) }
        override fun onAuthFailed(code: Int, reason: String) = deliver(ConnectionEvent.Rejected(expected, code)) { delegate.onAuthFailed(code, reason) }
        override fun onConnectionReplaced() = deliver(ConnectionEvent.Rejected(expected, 4409)) { delegate.onConnectionReplaced() }
        override fun onInvalidServerAddress(error: String) = deliver(ConnectionEvent.Rejected(expected, 0)) { delegate.onInvalidServerAddress(error) }
        override fun onRelayMessageReceived(dataBase64: String) = current {
            if (state.authorized) delegate.onRelayMessageReceived(dataBase64)
        }
        // A call-mode connection cannot advance a pairing exchange.
        override fun onPairReady() = Unit
        override fun onPairDone() = Unit
        override fun onPairFailed(reason: String) = Unit
    }
}
