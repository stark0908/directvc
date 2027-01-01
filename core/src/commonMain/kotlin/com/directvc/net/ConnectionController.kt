package com.directvc.net

import com.directvc.common.Observable
import com.directvc.common.typeName
import com.directvc.log.DeviceLog
import com.directvc.pairing.PeerKey

enum class ConnectionStatus { DISCONNECTED, CONNECTING, OPEN, AUTHORIZED, RETRYING, REJECTED }

data class ConnectionModel(
    val generation: Long = 0,
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val peers: PeerList? = null,
    val rejectionCode: Int? = null
) {
    val authorized: Boolean get() = status == ConnectionStatus.AUTHORIZED
    /** The server answered, and it no longer pairs this phone with [key]. */
    fun rejects(key: PeerKey): Boolean = rejectionCode == 4403 || peers != null && key !in peers.states
    fun presence(key: PeerKey?): PeerPresence = peers?.states?.get(key) ?: PeerPresence.OFFLINE
}

/** The server's latest list on this connection. [left] are the phones this list took offline. */
data class PeerList(val rev: Long, val states: Map<PeerKey, PeerPresence>, val left: Set<PeerKey> = emptySet()) {
    override fun toString(): String = "PeerList(rev=$rev, size=${states.size})"
}

sealed class ConnectionEvent(open val generation: Long) {
    data class Connect(override val generation: Long) : ConnectionEvent(generation)
    data class Opened(override val generation: Long) : ConnectionEvent(generation)
    data class Authorized(override val generation: Long) : ConnectionEvent(generation)
    data class Peers(override val generation: Long, val rev: Long, val states: Map<PeerKey, PeerPresence>) : ConnectionEvent(generation)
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
        is ConnectionEvent.Authorized -> state.copy(status = ConnectionStatus.AUTHORIZED, peers = null, rejectionCode = null)
        // Lists can arrive out of order, so an older one is ignored.
        is ConnectionEvent.Peers -> if (state.authorized && event.rev > (state.peers?.rev ?: -1L)) {
            val left = state.peers?.states.orEmpty().filter { (key, presence) ->
                presence != PeerPresence.OFFLINE && (event.states[key] ?: PeerPresence.OFFLINE) == PeerPresence.OFFLINE
            }.keys
            state.copy(peers = PeerList(event.rev, event.states, left))
        } else state
        is ConnectionEvent.Lost -> state.copy(status = ConnectionStatus.RETRYING, peers = null)
        is ConnectionEvent.Rejected -> state.copy(status = ConnectionStatus.REJECTED, peers = null, rejectionCode = event.code)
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

    /** Whether this phone is on a call. Kept across reconnects. */
    var busy = false
        set(value) {
            if (field == value) return
            field = value
            client?.let {
                it.busy = value
                if (state.peers != null) it.sendStatus()
            }
        }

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
                created.busy = busy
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
            DeviceLog.logError("ConnectionCleanup", e.typeName)
        }
    }

    fun sendRelay(to: PeerKey, data: String) = send { it.sendRelay(data, to) }

    /** Only once the server has sent its list: servers before 2.2 refuse this message. */
    fun sendUnpair(key: PeerKey) { if (state.peers != null) send { it.sendUnpair(key) } }

    private fun send(message: (SignalingClient) -> Unit) {
        val expected = generation
        try {
            client?.let(message)
        } catch (e: Exception) {
            failed(expected, e)
        }
    }

    private fun failed(expected: Long, error: Exception) {
        DeviceLog.logError("ConnectionEffect", error.typeName)
        if (generation != expected) return
        accept(ConnectionEvent.Lost(expected))
        if (generation == expected) delegate.onServerUnreachable("Unable to connect to server.")
    }

    private fun accept(event: ConnectionEvent) {
        val previous = state
        val next = reduceConnection(previous, event)
        DeviceLog.logTransition("CONNECTION", previous.status.name, event.typeName,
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
        override fun onPeers(rev: Long, peers: Map<PeerKey, PeerPresence>) = current {
            val previous = state
            deliver(ConnectionEvent.Peers(expected, rev, peers)) {
                // It may have changed since login. Servers before 2.2 send no list and refuse this message.
                if (previous.peers == null) client?.sendStatus()
                if (state != previous) delegate.onPeers(rev, peers)
            }
        }
        override fun onServerUnreachable(error: String) = deliver(ConnectionEvent.Lost(expected)) { delegate.onServerUnreachable(error) }
        override fun onAuthFailed(code: Int, reason: String) = deliver(ConnectionEvent.Rejected(expected, code)) { delegate.onAuthFailed(code, reason) }
        override fun onConnectionReplaced() = deliver(ConnectionEvent.Rejected(expected, 4409)) { delegate.onConnectionReplaced() }
        override fun onInvalidServerAddress(error: String) = deliver(ConnectionEvent.Rejected(expected, 0)) { delegate.onInvalidServerAddress(error) }
        override fun onRelayMessageReceived(dataBase64: String, from: PeerKey?) = current {
            if (state.authorized) delegate.onRelayMessageReceived(dataBase64, from)
        }
        // A call-mode connection cannot advance a pairing exchange.
        override fun onPairReady() = Unit
        override fun onPairDone() = Unit
        override fun onPairFailed(reason: String) = Unit
    }
}
