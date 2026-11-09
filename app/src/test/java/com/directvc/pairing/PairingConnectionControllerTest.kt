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

        fun connect(mode: String): Pair<SignalingClient, MockWebSocket> {
            val listener = object : SignalingListener by TestSignalingListener() {
                override fun onAuthOk() {
                    controller.onAuthenticated(mode)?.let { screens.add(it) }
                }
                override fun onAuthFailed(code: Int, reason: String) {
                    if (code == 4403) controller.onForbidden(mode)?.let { screens.add(it) }
                }
            }
            val client = SignalingClient("wss://example.test/ws", signer, mode, listener,
                postRunner = { it.run() })
            val socket = MockWebSocket()
            client.webSocketFactory = { _, _ -> socket }
            client.connect()
            return client to socket
        }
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
        assertNull(phone.controller.onForbidden("call"))
    }
}
