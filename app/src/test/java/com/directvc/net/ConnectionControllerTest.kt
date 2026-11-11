package com.directvc.net

import com.directvc.crypto.SoftwareIdentitySigner
import org.junit.Assert.*
import org.junit.Test

class ConnectionControllerTest {
    private class Rig {
        val listeners = mutableListOf<SignalingListener>()
        val sockets = mutableListOf<MockWebSocket>()
        val delegate = TestSignalingListener()
        val controller = ConnectionController({ listener ->
            listeners.add(listener)
            val socket = MockWebSocket()
            sockets.add(socket)
            SignalingClient("wss://example.test/ws", SoftwareIdentitySigner(), listener = listener,
                postRunner = { it.run() }).also { it.webSocketFactory = { _, _ -> socket } }
        }, delegate)
    }

    @Test fun callbacksUpdateFactsBeforeNotifyingDelegateAndDuplicateAuthIsIgnored() {
        val rig = Rig()
        rig.controller.connect()
        assertEquals(ConnectionStatus.CONNECTING, rig.controller.state.status)
        rig.listeners.last().onPeerPresent()
        assertFalse(rig.controller.state.peerOnline)
        rig.listeners.last().onAuthOk()
        rig.listeners.last().onPeerPresent()
        assertTrue(rig.controller.state.authorized)
        assertTrue(rig.controller.state.peerOnline)
        rig.listeners.last().onAuthOk()
        assertEquals(1, rig.delegate.authOkCount)
        rig.listeners.last().onServerUnreachable("transient")
        assertEquals(ConnectionStatus.RETRYING, rig.controller.state.status)
        assertFalse(rig.controller.state.peerOnline)
        assertFalse(rig.controller.isAuthenticated)
        rig.listeners.last().onAuthOk()
        assertEquals(2, rig.delegate.authOkCount)
    }

    @Test fun disconnectInvalidatesOldPresenceAuthAndErrorsAcrossReconnect() {
        val rig = Rig()
        rig.controller.connect()
        val old = rig.listeners.last()
        rig.controller.disconnect()
        assertTrue(rig.sockets.first().isClosed)
        rig.controller.connect()
        rig.listeners.last().onAuthOk()
        rig.listeners.last().onPeerPresent()
        val current = rig.controller.state
        old.onPeerLeft()
        old.onServerUnreachable("old")
        old.onAuthFailed(4403, "old")
        old.onAuthOk()
        assertEquals(current, rig.controller.state)
        assertEquals(1, rig.delegate.authOkCount)
        assertEquals(0, rig.delegate.serverUnreachableCount)
        assertNull(rig.delegate.authFailedCode)
    }

    @Test fun observerCanCancelConnectionBeforeResourcesAreCreated() {
        val rig = Rig()
        val stop = rig.controller.observe { if (it.status == ConnectionStatus.CONNECTING) rig.controller.disconnect() }
        rig.controller.connect()
        assertTrue(rig.sockets.isEmpty())
        assertEquals(ConnectionStatus.DISCONNECTED, rig.controller.state.status)
        stop()
        rig.controller.connect()
        assertEquals(1, rig.sockets.size)
    }

    @Test fun connectionFailuresBecomeEventsAndExplicitRetryCanRecover() {
        var fail = true
        val delegate = TestSignalingListener()
        val controller = ConnectionController({ listener ->
            if (fail) throw IllegalStateException("Sensitive payload")
            SignalingClient("wss://example.test/ws", SoftwareIdentitySigner(), listener = listener,
                postRunner = { it.run() }).also { it.webSocketFactory = { _, _ -> MockWebSocket() } }
        }, delegate)
        controller.connect()
        assertEquals(ConnectionStatus.RETRYING, controller.state.status)
        assertEquals(1, delegate.serverUnreachableCount)
        fail = false
        controller.connect()
        assertEquals(ConnectionStatus.CONNECTING, controller.state.status)
    }

    @Test fun reducerIgnoresStaleGenerationsAndPresenceBeforeAuthorization() {
        val state = ConnectionModel(5, ConnectionStatus.CONNECTING)
        assertEquals(state, reduceConnection(state, ConnectionEvent.Presence(5, true)))
        for (event in listOf(ConnectionEvent.Connect(4), ConnectionEvent.Authorized(4),
            ConnectionEvent.Presence(4, true), ConnectionEvent.Disconnect(4))) {
            assertEquals(state, reduceConnection(state, event))
        }
        val authorized = reduceConnection(state, ConnectionEvent.Authorized(5))
        assertTrue(authorized.authorized)
        assertEquals(ConnectionStatus.REJECTED,
            reduceConnection(authorized, ConnectionEvent.Rejected(5, 4403)).status)
    }
}
