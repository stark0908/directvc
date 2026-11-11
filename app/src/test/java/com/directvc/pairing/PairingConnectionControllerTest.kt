package com.directvc.pairing

import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.net.MockWebSocket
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

        fun connect(mode: String, postRunner: (Runnable) -> Unit = { it.run() }): Pair<SignalingClient, MockWebSocket> {
            val listener = object : SignalingListener by TestSignalingListener() {
                override fun onAuthOk() {
                    controller.onAuthenticated(mode)?.let { screens.add(it) }
                }
                override fun onAuthFailed(code: Int, reason: String) {
                    if (code == 4403) controller.onForbidden(mode)?.let { screens.add(it) }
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
                override fun onRelayMessageReceived(dataBase64: String) {
                    pairingEvents.add("relay")
                }
            }
            val client = SignalingClient("wss://example.test/ws", signer, mode, listener,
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

    @Test fun callModeDenialOnlyPollsForCompletedUnapprovedPairing() {
        val phone = Phone()
        assertNull(phone.controller.onForbidden("call"))
        phone.storage.setPinnedPeerKey(SoftwareIdentitySigner().publicKeyDer)
        phone.storage.setPairingLocked(true)
        phone.storage.setPendingApprovalCode("12345678")
        assertEquals(UiState.Pairing.AwaitingApproval("12345678"), phone.controller.onForbidden("call"))
        val (client, socket) = phone.connect("call")
        client.wsListener.onMessage(socket, """{"v":1,"t":"auth_ok"}""")
        assertTrue(phone.storage.isServerApproved())
        assertNull(phone.storage.getPendingApprovalCode())
        assertNull(phone.controller.pendingApproval())
        assertEquals(UiState.Pairing.ServerRejected, phone.controller.onForbidden("call"))
    }
}
