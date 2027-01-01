package com.directvc.pairing

import com.directvc.net.androidSignalingClient
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.net.MockWebSocket
import com.directvc.net.PeerPresence
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.net.TestSignalingListener
import com.directvc.ui.UiState
import org.junit.Assert.*
import org.junit.Test

class PairingConnectionControllerTest {
    private class Phone {
        val signer = SoftwareIdentitySigner()
        val storage = InMemoryAppStorage()
        val manager = PairingManager(signer, storage)
        val controller = PairingConnectionController(manager, storage)
        val screens = mutableListOf<UiState.Pairing>()
        val pairingEvents = mutableListOf<String>()

        fun connect(mode: String, postRunner: (() -> Unit) -> Unit = { it() }): Pair<SignalingClient, MockWebSocket> {
            val listener = object : SignalingListener by TestSignalingListener() {
                override fun onAuthOk() {
                    controller.onAuthenticated(mode)?.let { screens.add(it) }
                }
                override fun onAuthFailed(code: Int, reason: String) {
                    if (code == 4403 && mode == "pair") screens.add(UiState.Pairing.WindowClosed)
                }
                override fun onPairReady() {
                    pairingEvents.add("ready")
                    manager.startPairing()
                }
                override fun onPairDone() {
                    pairingEvents.add("done")
                    screens.add(controller.onPairingDone())
                }
                override fun onPairFailed(reason: String) {
                    pairingEvents.add("failed")
                    manager.abortPairing(reason)
                }
                override fun onPeers(rev: Long, peers: Map<PeerKey, PeerPresence>) {
                    controller.onPeersListed(peers.keys)?.let { screens.add(it) }
                }
                override fun onRelayMessageReceived(dataBase64: String, from: PeerKey?) {
                    pairingEvents.add("relay")
                }
            }
            val client = androidSignalingClient("wss://example.test/ws", signer, mode, listener,
                postRunner = postRunner)
            val socket = MockWebSocket()
            client.webSocketFactory = { _, _ -> socket }
            client.connect()
            return client to socket
        }
    }

    private fun prepareComparison(phone: Phone) {
        val peer = Phone()
        val localCommit = phone.manager.startPairing()
        val peerCommit = peer.manager.startPairing()
        val localReveal = phone.manager.onPeerCommitmentReceived(peerCommit)
        val peerReveal = peer.manager.onPeerCommitmentReceived(localCommit)
        val code = phone.manager.onPeerRevealReceived(peerReveal.first, peerReveal.second)
        assertEquals(code, peer.manager.onPeerRevealReceived(localReveal.first, localReveal.second))
    }

    private fun assertCancellationDiscardsCompletion(confirm: Boolean) {
        val phone = Phone()
        val callbacks = mutableListOf<Runnable>()
        val (client, socket) = phone.connect("pair") { callbacks.add(it) }
        prepareComparison(phone)
        if (confirm) phone.manager.userConfirmedMatch()
        client.wsListener.onMessage(socket, """{"v":1,"t":"pair_done"}""")
        assertEquals(1, callbacks.size)

        phone.controller.cancelPairing("Cancelled") {
            assertEquals(PairingState.FAILED, phone.manager.state)
            assertNull(phone.manager.peerPublicKey)
            assertNull(phone.manager.derivedCode)
            assertTrue(phone.manager.localNonce.isEmpty())
            client.disconnect()
        }
        callbacks.forEach { it.run() }

        assertTrue(socket.isClosed)
        assertTrue(phone.pairingEvents.isEmpty())
        assertTrue(phone.screens.isEmpty())
        assertNull(phone.storage.getPinnedPeerKey())
        assertFalse(phone.storage.isPairingLocked())
        assertFalse(phone.storage.isServerApproved())
        assertNull(phone.storage.getPendingApprovalCode())
    }

    @Test fun rejectBeforeMatchDiscardsLateCompletion() {
        assertCancellationDiscardsCompletion(confirm = false)
    }

    @Test fun backAfterMatchDiscardsLateCompletion() {
        assertCancellationDiscardsCompletion(confirm = true)
    }

    @Test fun cancelledConnectionCannotChangeReplacementAttempt() {
        val phone = Phone()
        val callbacks = mutableListOf<Runnable>()
        val (oldClient, oldSocket) = phone.connect("pair") { callbacks.add(it) }
        prepareComparison(phone)
        val oldNonce = phone.manager.localNonce.copyOf()
        for (type in listOf("pair_ready", "relay", "pair_done", "pair_failed")) {
            oldClient.wsListener.onMessage(oldSocket, """{"v":1,"t":"$type","data":"e30"}""")
        }
        assertEquals(4, callbacks.size)
        phone.controller.cancelPairing("Rejected") { oldClient.disconnect() }

        val (newClient, newSocket) = phone.connect("pair")
        prepareComparison(phone)
        phone.manager.userConfirmedMatch()
        assertFalse(oldNonce.contentEquals(phone.manager.localNonce))
        callbacks.forEach { it.run() }
        oldClient.wsListener.onMessage(oldSocket, """{"v":1,"t":"pair_done"}""")

        assertEquals(PairingState.CONFIRMING, phone.manager.state)
        assertTrue(phone.pairingEvents.isEmpty())
        assertNull(phone.storage.getPinnedPeerKey())
        newClient.wsListener.onMessage(newSocket, """{"v":1,"t":"pair_done"}""")
        assertEquals(listOf("done"), phone.pairingEvents)
        assertTrue(phone.manager.isPairedAndLocked())
    }

    @Test fun leavingApprovalScreenPreservesCompletedPairing() {
        val phone = Phone()
        prepareComparison(phone)
        phone.manager.userConfirmedMatch()
        val approval = phone.controller.onPairingDone()
        val pinnedKey = phone.storage.getPinnedPeerKey()!!.copyOf()
        val (client, socket) = phone.connect("call")

        phone.controller.cancelPairing("Back") { client.disconnect() }

        assertTrue(socket.isClosed)
        assertArrayEquals(pinnedKey, phone.storage.getPinnedPeerKey())
        assertTrue(phone.manager.isPairedAndLocked())
        assertEquals(approval, phone.controller.pendingApproval())
    }

    @Test fun closedPairingWindowDoesNotClaimCodeMatchOrApproval() {
        val phone = Phone()
        val (client, socket) = phone.connect("pair")
        client.wsListener.onClosed(socket, 4403, "pairing window closed")
        assertEquals(listOf(UiState.Pairing.WindowClosed), phone.screens)
        assertFalse(phone.storage.isServerApproved())
        assertNull(phone.storage.getPinnedPeerKey())
        assertNull(phone.controller.pendingApproval())
    }

    @Test fun loneAuthenticatedPhoneWaitsForPeerWithoutApprovingPairing() {
        val phone = Phone()
        val (client, socket) = phone.connect("pair")
        client.wsListener.onMessage(socket, """{"v":1,"t":"auth_ok"}""")
        assertEquals(listOf(UiState.Pairing.WaitingForPeer), phone.screens)
        assertFalse(phone.storage.isServerApproved())
        assertFalse(phone.manager.isPairedAndLocked())
        assertNull(phone.manager.derivedCode)
    }

    @Test fun pairRoomAuthenticationDoesNotEraseExistingPendingApproval() {
        val phone = Phone()
        phone.storage.setPendingApprovalCode("12345678")
        phone.controller.onAuthenticated("pair")
        assertEquals("12345678", phone.storage.getPendingApprovalCode())
        assertFalse(phone.storage.isServerApproved())
    }

    @Test fun localMatchWaitsForPeerBeforeApprovalScreen() {
        val a = Phone()
        val b = Phone()
        val commitA = a.manager.startPairing()
        val commitB = b.manager.startPairing()
        val revealA = a.manager.onPeerCommitmentReceived(commitB)
        val revealB = b.manager.onPeerCommitmentReceived(commitA)
        val code = a.manager.onPeerRevealReceived(revealB.first, revealB.second)
        assertEquals(code, b.manager.onPeerRevealReceived(revealA.first, revealA.second))
        a.manager.userConfirmedMatch()
        assertEquals(UiState.Pairing.Confirming, a.controller.onLocalMatchConfirmed())
        assertNull(a.controller.pendingApproval())
        assertFalse(a.manager.isPairedAndLocked())
        b.manager.userConfirmedMatch()
        // The daemon sends pair_done only after verifying both confirmations.
        assertEquals(UiState.Pairing.AwaitingApproval(code), a.controller.onPairingDone())
        assertEquals(UiState.Pairing.AwaitingApproval(code), b.controller.onPairingDone())
        assertTrue(a.manager.isPairedAndLocked())
        assertFalse(a.storage.isServerApproved())
    }

    @Test fun unsolicitedPairingDoneCannotProduceMatchedScreen() {
        val phone = Phone()
        assertThrows(IllegalStateException::class.java) { phone.controller.onPairingDone() }
        assertNull(phone.controller.pendingApproval())
        assertFalse(phone.manager.isPairedAndLocked())
    }

    @Test fun loginAloneNeverApprovesAndOnlyListedPhonesAreApproved() {
        val phone = Phone()
        val keys = List(3) { PeerKey.of(SoftwareIdentitySigner().publicKeyDer) }
        phone.storage.writePeerBook(PeerBook().paired(keys[0], "12345678").paired(keys[1], "87654321").renamed(keys[1], "Mum")!!)
        assertEquals(UiState.Pairing.AwaitingApproval("12345678"), phone.controller.pendingApproval())
        val (client, socket) = phone.connect("call")
        fun list(rev: Int, listed: List<PeerKey>) = client.wsListener.onMessage(socket, """{"v":1,"t":"peers","rev":$rev,"peers":[${
            listed.joinToString { """{"key":"${it.encoded}","state":"offline"}""" }}]}""")
        client.wsListener.onMessage(socket, """{"v":1,"t":"auth_ok"}""")
        assertTrue(phone.manager.book()!!.peers.none { it.approved })
        list(1, listOf(keys[1], keys[2])) // the third is unknown here and must not be added
        assertEquals(listOf(PeerRecord(keys[0], "Person 1", false, "12345678"), PeerRecord(keys[1], "Mum", true, null)),
            phone.manager.book()!!.peers)
        assertNull("Another phone can be used, so waiting does not block the app", phone.controller.pendingApproval())
        assertTrue(phone.controller.hasWaitingPhone())
        list(2, listOf(keys[0], keys[1]))
        assertFalse(phone.controller.hasWaitingPhone())
        // The server dropping a phone never deletes or changes its record.
        list(3, emptyList())
        assertTrue(phone.manager.book()!!.peers.all { it.approved })
        assertTrue(phone.screens.isEmpty())
    }
}
