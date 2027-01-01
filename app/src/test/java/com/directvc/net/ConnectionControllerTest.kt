package com.directvc.net

import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.pairing.PeerKey
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConnectionControllerTest {
    private val a = PeerKey.of(SoftwareIdentitySigner().publicKeyDer)
    private val b = PeerKey.of(SoftwareIdentitySigner().publicKeyDer)

    private class Rig {
        val listeners = mutableListOf<SignalingListener>()
        val sockets = mutableListOf<MockWebSocket>()
        val delegate = TestSignalingListener()
        val controller = ConnectionController({ listener ->
            listeners.add(listener)
            val socket = MockWebSocket()
            sockets.add(socket)
            androidSignalingClient("wss://example.test/ws", SoftwareIdentitySigner(), listener = listener,
                postRunner = { it() }).also { it.webSocketFactory = { _, _ -> socket } }
        }, delegate)
    }

    @Test fun callbacksUpdateFactsBeforeNotifyingDelegateAndDuplicateAuthIsIgnored() {
        val rig = Rig()
        rig.controller.connect()
        assertEquals(ConnectionStatus.CONNECTING, rig.controller.state.status)
        rig.listeners.last().onPeers(1, mapOf(a to PeerPresence.READY))
        assertNull(rig.controller.state.peers)
        rig.listeners.last().onAuthOk()
        rig.listeners.last().onPeers(1, mapOf(a to PeerPresence.READY))
        assertTrue(rig.controller.state.authorized)
        assertEquals(PeerPresence.READY, rig.controller.state.presence(a))
        rig.listeners.last().onAuthOk()
        assertEquals(1, rig.delegate.authOkCount)
        rig.listeners.last().onServerUnreachable("transient")
        assertEquals(ConnectionStatus.RETRYING, rig.controller.state.status)
        assertEquals(PeerPresence.OFFLINE, rig.controller.state.presence(a))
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
        rig.listeners.last().onPeers(1, mapOf(a to PeerPresence.READY))
        val current = rig.controller.state
        old.onPeers(2, emptyMap())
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
            androidSignalingClient("wss://example.test/ws", SoftwareIdentitySigner(), listener = listener,
                postRunner = { it() }).also { it.webSocketFactory = { _, _ -> MockWebSocket() } }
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
        assertEquals(state, reduceConnection(state, ConnectionEvent.Peers(5, 1, mapOf(a to PeerPresence.READY))))
        for (event in listOf(ConnectionEvent.Connect(4), ConnectionEvent.Authorized(4),
            ConnectionEvent.Peers(4, 1, mapOf(a to PeerPresence.READY)), ConnectionEvent.Disconnect(4))) {
            assertEquals(state, reduceConnection(state, event))
        }
        val authorized = reduceConnection(state, ConnectionEvent.Authorized(5))
        assertTrue(authorized.authorized)
        assertEquals(ConnectionStatus.REJECTED,
            reduceConnection(authorized, ConnectionEvent.Rejected(5, 4403)).status)
    }

    private fun reduce(vararg events: ConnectionEvent) =
        events.fold(ConnectionModel(1, ConnectionStatus.AUTHORIZED), ::reduceConnection)

    @Test fun olderListsAreIgnoredAndEachListSaysWhoLeft() {
        val online = ConnectionEvent.Peers(1, 5, mapOf(a to PeerPresence.READY, b to PeerPresence.BUSY))
        assertEquals(emptySet<PeerKey>(), reduce(online).peers!!.left)
        assertEquals(reduce(online), reduce(online, ConnectionEvent.Peers(1, 4, emptyMap()), online))
        val aLeft = reduce(online, ConnectionEvent.Peers(1, 6, mapOf(a to PeerPresence.OFFLINE, b to PeerPresence.READY)))
        assertEquals(setOf(a), aLeft.peers!!.left)
        assertEquals(PeerPresence.READY, aLeft.presence(b))
        // Removed from the list, then an unrelated change.
        val bRemoved = reduceConnection(aLeft, ConnectionEvent.Peers(1, 7, mapOf(a to PeerPresence.OFFLINE)))
        assertEquals(setOf(b), bRemoved.peers!!.left)
        assertTrue(bRemoved.rejects(b))
        assertFalse(bRemoved.rejects(a))
        assertEquals(emptySet<PeerKey>(), reduceConnection(bRemoved, ConnectionEvent.Peers(1, 8, mapOf(a to PeerPresence.READY))).peers!!.left)
    }

    @Test fun aNewConnectionStartsWithoutAListSoItsFirstListTakesNobodyOffline() {
        val before = reduce(ConnectionEvent.Peers(1, 50, mapOf(a to PeerPresence.READY)), ConnectionEvent.Lost(1))
        assertEquals(PeerPresence.OFFLINE, before.presence(a))
        assertFalse("Unknown is not rejected", before.rejects(a))
        // A restarted server counts from the beginning again.
        val after = listOf(ConnectionEvent.Authorized(1), ConnectionEvent.Peers(1, 1, mapOf(a to PeerPresence.OFFLINE)))
            .fold(before, ::reduceConnection)
        assertEquals(1L, after.peers!!.rev)
        assertEquals(emptySet<PeerKey>(), after.peers!!.left)
        assertTrue(reduceConnection(after, ConnectionEvent.Rejected(1, 4403)).rejects(a))
    }

    @Test fun busyIsSentWhenItChangesAndAgainAfterEveryLogin() {
        val rig = Rig()
        fun sent() = rig.sockets.last().sentMessages.map { JSONObject(it) }.filter { it.getString("t") == "status" }
            .map { it.getBoolean("busy") }
        rig.controller.connect()
        rig.controller.busy = true
        assertEquals(emptyList<Boolean>(), sent()) // not logged in yet
        rig.listeners.last().onAuthOk()
        assertEquals("A server before 2.2 would refuse it", emptyList<Boolean>(), sent())
        rig.listeners.last().onPeers(1, emptyMap())
        rig.listeners.last().onPeers(2, emptyMap())
        rig.controller.busy = true
        rig.controller.busy = false
        assertEquals(listOf(true, false), sent())
        rig.controller.busy = true
        rig.controller.disconnect()
        rig.controller.connect()
        rig.listeners.last().onAuthOk()
        rig.listeners.last().onPeers(1, emptyMap())
        assertEquals(listOf(true), sent())
    }
}
