package com.directvc.pairing

import com.directvc.net.androidSignalingClient
import com.directvc.log.DeviceLogFiles
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.log.DeviceLog
import com.directvc.net.MockWebSocket
import com.directvc.net.SignalingListener
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PairingWorkflowTest {
    private class Rig(debug: Boolean = false, val storage: AppStorage = InMemoryAppStorage()) {
        val manager = PairingManager(SoftwareIdentitySigner(), storage)
        val sockets = mutableListOf<MockWebSocket>()
        val listeners = mutableListOf<SignalingListener>()
        val controller = PairingController(manager, { address, listener ->
            val socket = MockWebSocket()
            sockets.add(socket)
            listeners.add(listener)
            androidSignalingClient(address, manager.identitySigner, "pair", listener, postRunner = { it() }).also {
                it.webSocketFactory = { _, _ -> socket }
            }
        }, debug)

        fun start(id: String = "attempt-a") {
            assertTrue(controller.start(id, "wss://example.test/ws"))
            listeners.last().onAuthOk()
            listeners.last().onPairReady()
        }

        fun compare(beforeReveal: () -> Unit = {}) {
            val peer = PairingManager(SoftwareIdentitySigner(), InMemoryAppStorage())
            val commit = peer.startPairing()
            val reveal = peer.onPeerCommitmentReceived(manager.localCommitment)
            relay(JSONObject().put("t", "commit").put("c", CryptoUtils.toBase64Url(commit)))
            beforeReveal()
            relay(JSONObject().put("t", "reveal").put("key", CryptoUtils.toBase64Url(reveal.first))
                .put("nonce", CryptoUtils.toBase64Url(reveal.second)))
        }

        fun relay(json: JSONObject) = listeners.last().onRelayMessageReceived(
            CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8)))
    }

    @Test fun controllerCompletesVerifiedPairingAndIgnoresDuplicates() {
        val rig = Rig()
        rig.start()
        val nonce = rig.manager.localNonce.copyOf()
        rig.listeners.last().onPairReady()
        assertArrayEquals(nonce, rig.manager.localNonce)
        rig.compare()
        val code = rig.controller.state.code
        rig.controller.dispatch(PairingEvent.Match("attempt-a"))
        assertEquals(PairingPhase.CONFIRMING, rig.controller.state.phase)
        val sent = rig.sockets.last().sentMessages.size
        rig.controller.dispatch(PairingEvent.Match("attempt-a"))
        assertEquals(sent, rig.sockets.last().sentMessages.size)
        rig.listeners.last().onPairDone()
        assertEquals(PairingPhase.APPROVAL, rig.controller.state.phase)
        assertTrue(rig.manager.isPairedAndLocked())
        assertEquals(code, rig.storage.getPendingApprovalCode())
        assertTrue(rig.sockets.last().isClosed)
        rig.listeners.last().onPairDone()
        assertEquals(PairingPhase.APPROVAL, rig.controller.state.phase)
    }

    @Test fun cancelledAndRejectedAttemptsCannotBeRevivedOrAffectReplacement() {
        for (match in listOf(false, true)) {
            val rig = Rig()
            rig.start()
            rig.compare()
            if (match) rig.controller.dispatch(PairingEvent.Match("attempt-a"))
            val oldListener = rig.listeners.last()
            rig.controller.cancel(mismatch = !match)
            assertNull(rig.storage.getPinnedPeerKey())
            assertNull(rig.manager.derivedCode)
            assertTrue(rig.sockets.first().isClosed)
            rig.start("attempt-b")
            rig.compare()
            val model = rig.controller.state
            oldListener.onPairDone()
            oldListener.onPairReady()
            oldListener.onPairFailed("late failure")
            rig.controller.dispatch(PairingEvent.Match("attempt-a"))
            assertEquals(model, rig.controller.state)
            assertNull(rig.storage.getPinnedPeerKey())
        }
    }

    @Test fun transientFailureRetriesFreshRendezvousWithoutPairingDeadline() {
        val rig = Rig()
        rig.start()
        rig.compare()
        repeat(100) {
            val nonce = rig.manager.localNonce.copyOf()
            rig.listeners.last().onServerUnreachable("transient")
            assertTrue(rig.controller.state.retrying)
            rig.listeners.last().onAuthOk()
            // The server discarded the old room on disconnect. The peer's Try Again
            // creates a fresh rendezvous, followed by a new commitment and reveal.
            rig.listeners.last().onPairReady()
            assertEquals("Fresh rendezvous must restart the exchange", PairingPhase.COMMIT, rig.controller.state.phase)
            assertEquals("attempt-a", rig.controller.state.attemptId)
            assertFalse(nonce.contentEquals(rig.manager.localNonce))
            rig.compare()
            assertEquals(PairingPhase.COMPARE, rig.controller.state.phase)
            assertFalse(rig.sockets.last().isClosed)
        }
        rig.controller.dispatch(PairingEvent.Match("attempt-a"))
        rig.listeners.last().onPairDone()
        assertEquals(PairingPhase.APPROVAL, rig.controller.state.phase)
        assertTrue(rig.manager.isPairedAndLocked())
        assertTrue(rig.sockets.last().isClosed)
    }

    @Test fun closedPairingWindowStopsTransientRetry() {
        val rig = Rig()
        rig.start()
        rig.listeners.last().onServerUnreachable("transient")
        rig.listeners.last().onAuthFailed(4403, "closed")
        assertEquals(PairingPhase.CLOSED, rig.controller.state.phase)
        assertTrue(rig.sockets.last().isClosed)
    }

    @Test fun badVerificationAndUnsolicitedCompletionCannotSavePairing() {
        val rig = Rig()
        rig.start()
        rig.listeners.last().onPairDone()
        assertEquals(PairingPhase.COMMIT, rig.controller.state.phase)
        rig.relay(JSONObject().put("t", "commit").put("c", "bad-base64!"))
        assertEquals(PairingPhase.FAILED, rig.controller.state.phase)
        assertNull(rig.storage.getPinnedPeerKey())
        assertTrue(rig.sockets.last().isClosed)
    }

    @Test fun invariantFailureCleansUpBeforePublishingAndDebugFailsWithOnlySafeCode() {
        for (debug in listOf(false, true)) {
            val rig = Rig(debug)
            val observed = mutableListOf<PairingPhase>()
            rig.controller.observe { model ->
                observed.add(model.phase)
                if (model.phase == PairingPhase.CHECKING_REVEAL) {
                    rig.controller.dispatch(PairingEvent.Code("attempt-a", "SECRET_PAYLOAD"))
                }
                if (model.phase == PairingPhase.INTERNAL_ERROR) {
                    assertTrue(rig.sockets.last().isClosed)
                    assertNull(rig.manager.peerPublicKey)
                }
            }
            rig.start()
            if (debug) {
                val error = assertThrows(AssertionError::class.java) { rig.compare() }
                assertEquals("P_CODE", error.message)
            } else rig.compare()
            assertEquals(PairingPhase.INTERNAL_ERROR, rig.controller.state.phase)
            assertFalse(observed.contains(PairingPhase.COMPARE))
            assertNull(rig.storage.getPinnedPeerKey())
            assertFalse(DeviceLog.transitionHistory().joinToString().contains("SECRET_PAYLOAD"))
        }
    }

    @Test fun invariantCleanupPreservesFailedSaveCandidateAndFence() {
        val underlying = InMemoryAppStorage()
        var succeeds = false
        val storage = object : AppStorage by underlying {
            override fun writePeerBook(book: PeerBook): Boolean =
                if (succeeds) underlying.writePeerBook(book) else false
        }
        val rig = Rig(storage = storage)
        rig.start()
        rig.compare()
        val code = rig.controller.state.code
        rig.controller.dispatch(PairingEvent.Match("attempt-a"))
        rig.controller.observe { model ->
            if (model.phase == PairingPhase.SAVING) rig.controller.dispatch(PairingEvent.Saved("attempt-a", true))
        }
        rig.listeners.last().onPairDone()
        assertEquals(PairingPhase.INTERNAL_ERROR, rig.controller.state.phase)
        assertTrue(rig.manager.hasSaveFailure())
        assertTrue(rig.sockets.last().isClosed)
        assertFalse(rig.controller.start("attempt-b", "wss://example.test/ws"))
        succeeds = true
        assertTrue(rig.manager.retrySave() is PairingWrite.Save)
        assertEquals(code, storage.getPendingApprovalCode())
    }

    @Test fun logsAreBoundedAndContainOnlySafeTransitionSummaries() {
        DeviceLogFiles.reset()
        val rig = Rig()
        rig.start()
        rig.compare()
        val code = rig.controller.state.code!!
        val key = CryptoUtils.toBase64Url(rig.manager.peerPublicKey!!)
        repeat(210) { rig.controller.dispatch(PairingEvent.Unreachable("attempt-a")); rig.listeners.last().onAuthOk() }
        val lines = DeviceLog.transitionHistory()
        assertEquals(200, lines.size)
        assertFalse(lines.joinToString().contains(code))
        assertFalse(lines.joinToString().contains(key))
        assertTrue(lines.all { it.contains("PAIRING") && it.contains("attempt-a") })
    }

    @Test fun pureReducerRejectsOldIdsAndKeepsEffectsOutOfState() {
        val state = PairingModel("current", PairingPhase.CONFIRMING, "12345678")
        for (event in listOf(PairingEvent.Done("old"), PairingEvent.Cancel("old"), PairingEvent.Failure("old", "late"))) {
            assertEquals(PairingTransition(state), reducePairing(state, event))
        }
        assertEquals(listOf(PairingEffect.Save), reducePairing(state, PairingEvent.Done("current")).effects)
        assertEquals("P_CODE", pairingInvariant(state.copy(code = "bad")))
    }
}
