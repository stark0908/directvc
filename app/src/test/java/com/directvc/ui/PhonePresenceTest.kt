package com.directvc.ui

import com.directvc.app.DirectVcApplication
import com.directvc.call.CallPhase
import com.directvc.net.PeerPresence
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class, shadows = [ShadowIdentitySigner::class])
class PhonePresenceTest {
    private val mum = OtherPhone("Mum")

    @Test fun idleScreenAndDotFollowEveryList() {
        val rig = PhoneRig(mum)
        rig.login()
        for (presence in listOf(PeerPresence.OFFLINE, PeerPresence.READY, PeerPresence.BUSY, PeerPresence.READY)) {
            rig.list(mum to presence)
            assertEquals(presence, (rig.screen as UiState.Standby).presence)
            assertEquals(true to presence, rig.graph.presence.value)
        }
        rig.client.wsListener.onFailure(rig.sockets.last(), java.io.IOException(), null)
        assertEquals(PeerPresence.OFFLINE, (rig.screen as UiState.Standby).presence)
        assertEquals(false to PeerPresence.OFFLINE, rig.graph.presence.value)
    }

    @Test fun aPhoneTheServerNoLongerListsIsKeptAndShownAsRejectedUntilListedAgain() {
        val rig = PhoneRig(mum)
        rig.login()
        rig.list(mum to PeerPresence.READY)
        val before = rig.graph.pairingManager.book()
        rig.close(4403)
        assertEquals(UiState.Pairing.ServerRejected(), rig.screen)
        assertEquals(before, rig.graph.pairingManager.book())
        rig.graph.dispatchUiAction(UiAction.Reconnect)
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(mum to PeerPresence.READY)
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun waitingPhoneStaysWaitingThroughRefusalsUntilTheServerListsIt() {
        val rig = PhoneRig(waiting = listOf(mum))
        rig.login()
        assertEquals(UiState.Pairing.AwaitingApproval("12345678"), rig.screen)
        rig.graph.dispatchUiAction(UiAction.CheckApproval)
        rig.close(4403)
        assertEquals(UiState.Pairing.AwaitingApproval("12345678"), rig.screen)
        rig.login()
        rig.list(mum to PeerPresence.READY)
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun ringingEndsWhenThePhoneLeavesButNotWhenOnlyTheConnectionRestarts() {
        val rig = PhoneRig(mum)
        rig.login()
        rig.list(mum to PeerPresence.READY)
        rig.graph.sendCallRequest()
        assertEquals(CallPhase.OUTGOING, rig.graph.callController.state.phase)
        assertEquals(listOf(false, true), rig.statuses())
        assertEquals(listOf(mum.key), rig.relays().map { it.first })
        // This phone reconnects before the other one does: nobody "left".
        rig.client.wsListener.onFailure(rig.sockets.last(), java.io.IOException(), null)
        rig.graph.signalingClient!!.connect()
        rig.receive(org.json.JSONObject().put("t", "auth_ok"))
        rig.list(mum to PeerPresence.OFFLINE)
        assertEquals("busy is repeated on the new connection", listOf(true), rig.statuses())
        assertEquals(CallPhase.OUTGOING, rig.graph.callController.state.phase)
        rig.list(mum to PeerPresence.READY)
        rig.list(mum to PeerPresence.OFFLINE)
        assertEquals(CallPhase.IDLE, rig.graph.callController.state.phase)
        assertEquals(listOf(true, false), rig.statuses())
        assertEquals("User went offline", (rig.screen as UiState.Standby).peerLabel)
        rig.list(mum to PeerPresence.READY)
        assertEquals("User is Online", (rig.screen as UiState.Standby).peerLabel)
    }

    @Test fun anInterruptedCallCanBeRejoinedWhileTheOtherPhoneIsStillInIt() {
        val rig = PhoneRig(mum)
        rig.graph.storage.setCallAttempt(com.directvc.call.CallAttempt(mum.key, "interrupted"))
        rig.login()
        rig.list(mum to PeerPresence.BUSY)
        val screen = rig.screen as UiState.Standby
        assertEquals("Rejoin" to true, screen.actionText to screen.canCall)
        rig.graph.dispatchUiAction(UiAction.StartCall)
        assertEquals(CallPhase.OUTGOING, rig.graph.callController.state.phase)
    }

    @Test fun aPhoneStillRecoveringTheLastCallCanBeCalledAgainUntilItIsFree() {
        val rig = PhoneRig(mum)
        rig.login()
        rig.list(mum to PeerPresence.READY)
        rig.graph.sendCallRequest()
        val id = rig.graph.callController.state.attemptId!!
        rig.graph.callController.dispatch(com.directvc.call.CallEvent.Accepted(id, mum.key))
        rig.graph.dispatchUiAction(UiAction.CancelCall(id))
        assertEquals(CallPhase.ENDED, rig.graph.callController.state.phase)
        rig.list(mum to PeerPresence.BUSY)
        rig.graph.dispatchUiAction(UiAction.CallAgain(id))
        val again = rig.graph.callController.state
        assertEquals(CallPhase.OUTGOING, again.phase)
        rig.graph.dispatchUiAction(UiAction.CancelCall(again.attemptId!!))
        rig.list(mum to PeerPresence.READY)
        rig.list(mum to PeerPresence.BUSY)
        assertFalse("It was free in between, so this is another call", (rig.screen as UiState.Standby).canCall)
    }

    @Test fun leavingAnErrorShowsTheCurrentStateNotAnOldScreen() {
        val rig = PhoneRig(mum)
        rig.login()
        rig.list(mum to PeerPresence.OFFLINE)
        val old = rig.screen
        rig.graph.showErrorState("Invalid Address", "", "Back", UiAction.RestoreScreen(old))
        rig.list(mum to PeerPresence.READY)
        rig.graph.dispatchUiAction(UiAction.RestoreScreen(old))
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun aBusyPhoneCannotBeCalled() {
        val rig = PhoneRig(mum)
        rig.login()
        rig.list(mum to PeerPresence.BUSY)
        rig.graph.sendCallRequest()
        assertEquals(CallPhase.IDLE, rig.graph.callController.state.phase)
        assertTrue(rig.relays().isEmpty())
    }
}
