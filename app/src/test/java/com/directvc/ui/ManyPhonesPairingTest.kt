package com.directvc.ui

import com.directvc.app.DirectVcApplication
import com.directvc.call.CallPhase
import com.directvc.net.PeerPresence
import com.directvc.pairing.PeerBook
import com.directvc.pairing.PeerRecord
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pairing, naming and removing one phone must never change another. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class, shadows = [ShadowIdentitySigner::class])
class ManyPhonesPairingTest {
    private val b = OtherPhone("Bea")
    private val c = OtherPhone("Cal")
    private val recordB = PeerRecord(b.key, "Bea", true, null)
    private val PhoneRig.book: PeerBook get() = graph.pairingManager.book()!!

    @Test fun aSecondPhoneIsSavedNamedAndApprovedWithoutTouchingTheFirst() {
        val rig = PhoneRig(b)
        rig.login()
        rig.list(b to PeerPresence.READY)
        val callSocket = rig.sockets.last()
        rig.pair(c, finish = false)
        assertTrue("B sees this phone as offline while it pairs", callSocket.isClosed)
        assertTrue(rig.screen is UiState.Pairing.CompareCode)
        assertEquals(listOf(recordB), rig.book.peers)
        rig.graph.leavePairing()
        rig.pair(c)
        val code = rig.book.find(c.key)!!.pendingCode
        assertEquals("The code for the server comes first", code, (rig.screen as UiState.Pairing.AwaitingApproval).code)
        assertEquals("Saved before it is named", listOf(recordB.key, c.key), rig.book.peers.map { it.key })
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        assertEquals(code, (rig.screen as UiState.Pairing.AwaitingApproval).code)
        assertTrue("C is not on the server yet, but it was not removed", rig.unpairs().isEmpty())
        rig.graph.dispatchUiAction(UiAction.StartPairing)
        assertFalse("One waiting phone at a time", rig.graph.pairingController.state.running)
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertEquals(UiState.NamePhone(c.key, "Person 2"), rig.screen)
        rig.list(b to PeerPresence.READY, c to PeerPresence.BUSY)
        assertEquals("News must not interrupt typing", UiState.NamePhone(c.key, "Person 2"), rig.screen)
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        rig.graph.dispatchUiAction(UiAction.RenamePhone(c.key, "  Cal   at home "))
        assertEquals(listOf(recordB, PeerRecord(c.key, "Cal at home", true, null)), rig.book.peers)
        assertTrue(rig.screen is UiState.Standby)
    }

    @Test fun aRetriedSaveStillShowsTheNewPhone() {
        val rig = PhoneRig(b)
        rig.login()
        rig.pair(c)
        // The save is repeated exactly as "Retry saving" does after a failed one.
        val write = com.directvc.pairing.PairingWrite.Save(rig.book)
        rig.graph.storage.pairingWriteSession.persist(write) { false }
        assertTrue(rig.graph.showPairingProblem())
        assertEquals(UiState.Pairing.SaveFailed, rig.screen)
        rig.graph.retryPairingSave()
        assertEquals(rig.book.find(c.key)!!.pendingCode, (rig.screen as UiState.Pairing.AwaitingApproval).code)
    }

    @Test fun aRetriedSaveOfANameStillAsksForTheFirstPerson() {
        val rig = PhoneRig()
        rig.pair(b)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        rig.pair(c)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        val named = com.directvc.pairing.PairingWrite.Save(rig.book.renamed(c.key, "Cal")!!)
        rig.graph.storage.pairingWriteSession.persist(named) { false }
        assertTrue(rig.graph.showPairingProblem())
        rig.graph.retryPairingSave()
        assertEquals(UiState.NamePhone(b.key, "Person 1", isEarlier = true), rig.screen)
    }

    @Test fun theFirstPhoneIsNotAskedForAName() {
        val rig = PhoneRig()
        rig.pair(b)
        assertTrue(rig.screen is UiState.Pairing.AwaitingApproval)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        assertEquals("Person 1", rig.book.peers.single().name)
        assertTrue(rig.screen is UiState.Standby)
    }

    @Test fun theFirstPhoneIsNamedOnceThereIsASecond() {
        val rig = PhoneRig()
        rig.pair(b)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        rig.pair(c)
        assertTrue(rig.screen is UiState.Pairing.AwaitingApproval)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertEquals(UiState.NamePhone(c.key, "Person 2"), rig.screen)
        rig.graph.dispatchUiAction(UiAction.RenamePhone(c.key, "Cal"))
        assertEquals(UiState.NamePhone(b.key, "Person 1", isEarlier = true), rig.screen)
        rig.graph.dispatchUiAction(UiAction.RenamePhone(b.key, "Bea"))
        assertEquals(listOf("Bea", "Cal"), rig.book.peers.map { it.name })
        assertEquals("Cal", (rig.screen as UiState.Standby).phoneName)
    }

    @Test fun aCallIsNotInterruptedToAskForAName() {
        val rig = PhoneRig(b)
        rig.login()
        rig.pair(c)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        rig.graph.backToPhoneList()
        rig.graph.dispatchUiAction(UiAction.OpenPhone(b.key))
        rig.graph.dispatchUiAction(UiAction.StartCall)
        assertTrue(rig.screen is UiState.OutgoingCall)
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertTrue(rig.screen is UiState.OutgoingCall)
        assertTrue(rig.book.find(c.key)!!.approved)
        rig.graph.dispatchUiAction(UiAction.CancelCall((rig.screen as UiState.OutgoingCall).attemptId))
        (rig.screen as? UiState.CallEnded)?.let { rig.graph.dispatchUiAction(UiAction.ReturnToStandby(it.attemptId)) }
        rig.login()
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertEquals("Asked once the call is over", UiState.NamePhone(c.key, "Person 2"), rig.screen)
        rig.graph.dispatchUiAction(UiAction.ShowIdle)
        rig.list(b to PeerPresence.READY, c to PeerPresence.BUSY)
        assertFalse("Skipping is for good", rig.screen is UiState.NamePhone)
    }

    @Test fun theFirstPersonIsAskedForEvenIfTheNewOneHasANameAlready() {
        val rig = PhoneRig()
        rig.pair(b)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        rig.pair(c)
        rig.graph.dispatchUiAction(UiAction.EditPhoneName(c.key))
        rig.graph.dispatchUiAction(UiAction.RenamePhone(c.key, "Cal"))
        assertTrue(rig.screen is UiState.Pairing.AwaitingApproval)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertEquals(UiState.NamePhone(b.key, "Person 1", isEarlier = true), rig.screen)
    }

    @Test fun aLostServerIsNotBlamedOnTheOtherPerson() {
        val rig = PhoneRig(b)
        rig.login()
        rig.list(b to PeerPresence.READY)
        rig.client.wsListener.onFailure(rig.sockets.last(), java.io.IOException("lost"))
        assertEquals("Server unreachable", (rig.screen as UiState.Standby).peerLabel)
        rig.login()
        rig.list(b to PeerPresence.OFFLINE)
        assertEquals("Waiting for User…", (rig.screen as UiState.Standby).peerLabel)
    }

    @Test fun everyFailedOrLeftPairingKeepsTheFirstPhoneAndReconnects() {
        val rig = PhoneRig(b)
        rig.login()
        rig.pair(c, finish = false)
        rig.graph.dispatchUiAction(UiAction.RejectCode(rig.graph.pairingController.state.attemptId!!))
        assertTrue(rig.screen is UiState.Pairing.Failed)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        assertTrue("Reachable again, with the reason still on screen", rig.screen is UiState.Pairing.Failed)
        val before = rig.sockets.size
        rig.graph.leavePairing()
        assertEquals(before + 1, rig.sockets.size)
        assertEquals(listOf(recordB), rig.book.peers)
        // Leaving the app during pairing shows the saved phone again, not the setup screen.
        rig.pair(c, finish = false)
        rig.graph.setForeground(false)
        assertTrue(rig.screen is UiState.Standby)
        rig.graph.setForeground(true)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun pairingCannotStartDuringACall() {
        val rig = PhoneRig(b)
        rig.login()
        rig.list(b to PeerPresence.READY)
        rig.graph.sendCallRequest()
        rig.graph.dispatchUiAction(UiAction.StartPairing)
        rig.graph.removePhone(b.key)
        assertEquals(CallPhase.OUTGOING, rig.graph.callController.state.phase)
        assertFalse(rig.graph.pairingController.state.running)
        assertEquals(listOf(recordB), rig.book.peers)
    }

    @Test fun removingOnePhoneTellsTheServerAndKeepsTheOther() {
        val rig = PhoneRig(b, c)
        rig.login()
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        rig.graph.navigation.open(c.key)
        rig.graph.removePhone(c.key)
        assertEquals(listOf(c.key), rig.unpairs())
        assertEquals(listOf(recordB), rig.book.peers)
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun removingAWaitingPhoneWhileReconnectingStillReachesTheServer() {
        val rig = PhoneRig(b, waiting = listOf(c))
        rig.login() // back from the screen lock, before the first list
        rig.graph.removePhone(c.key)
        rig.list(b to PeerPresence.READY)
        assertEquals(listOf(c.key), rig.unpairs())
        // Pairing it again before the server heard of the removal must not undo the new pair.
        rig.graph.signalingClient!!.disconnect()
        rig.pair(c)
        rig.graph.removePhone(c.key)
        rig.pair(c)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY)
        assertTrue(rig.unpairs().isEmpty())
    }

    @Test fun aLostConnectionKeepsTheApprovalCodeOnScreen() {
        val rig = PhoneRig(b, waiting = listOf(c))
        rig.login()
        rig.list(b to PeerPresence.READY)
        rig.graph.navigation.open(c.key)
        rig.graph.dispatchUiAction(UiAction.ShowIdle)
        val code = rig.screen
        assertTrue(code is UiState.Pairing.AwaitingApproval)
        rig.client.wsListener.onFailure(rig.sockets.last(), java.io.IOException("lost"))
        assertEquals(code, rig.screen)
        // Approval that arrives behind an error is not hidden by the old screen.
        rig.login()
        rig.graph.showErrorState("Screen Lock Required", "", "Back", UiAction.RestoreScreen(code))
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        rig.graph.dispatchUiAction(UiAction.RestoreScreen(code))
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun aRemovalMadeOfflineReachesTheServerAtTheNextConnection() {
        val rig = PhoneRig(b, c)
        rig.graph.removePhone(c.key)
        rig.login()
        assertTrue(rig.unpairs().isEmpty())
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertEquals(listOf(c.key), rig.unpairs())
        rig.list(b to PeerPresence.READY)
        assertEquals(listOf(c.key), rig.unpairs())
    }

    @Test fun removingTheOnlyPhoneReturnsToSetupAndStillReachesTheServer() {
        val rig = PhoneRig(b)
        rig.login() // the screen lock covers the app, so the list arrives after the removal
        rig.graph.removePhone(b.key)
        assertEquals(UiState.Pairing.EnterAddress, rig.screen)
        rig.list(b to PeerPresence.READY)
        assertEquals(listOf(b.key), rig.unpairs())
        rig.close(4403)
        assertEquals(UiState.Pairing.EnterAddress, rig.screen)
    }

    @Test fun removalNeedsAConfirmedRequestAndHappensOnce() {
        val rig = PhoneRig(b, c)
        val pairing = rig.graph.pairingConnectionController
        assertFalse(pairing.beginRemove(OtherPhone("Stranger").key))
        assertTrue(pairing.beginRemove(c.key))
        assertFalse("One question at a time", pairing.beginReset())
        assertNull(pairing.completeRemove(confirmed = false))
        assertNull(pairing.completeRemove(confirmed = true))
        assertTrue(pairing.beginRemove(c.key))
        assertEquals(c.key, pairing.completeRemove(confirmed = true))
    }
}
