package com.directvc.ui

import com.directvc.app.DirectVcApplication
import com.directvc.call.*
import com.directvc.crypto.CryptoUtils
import com.directvc.net.PeerPresence
import com.directvc.pairing.PeerKey
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One real phone, with two others calling, answering and interfering. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class, shadows = [ShadowIdentitySigner::class])
class ManyPhonesCallTest {
    private val b = OtherPhone("Bea")
    private val c = OtherPhone("Cal")

    private fun rig() = PhoneRig(b, c).apply {
        login()
        list(b to PeerPresence.READY, c to PeerPresence.READY)
        graph.navigation.open(b.key)
    }
    private val PhoneRig.call get() = graph.callController.state
    private fun PhoneRig.invite(kind: InvitationKind, from: OtherPhone, id: String, routedAs: OtherPhone = from) =
        relay(routedAs, InvitationProtocol.message(kind, PeerKey.of(graph.identitySigner.publicKeyDer), id,
            System.currentTimeMillis(), from.signer))
    private fun PhoneRig.relay(from: OtherPhone, json: JSONObject) = receive(JSONObject().put("t", "relay")
        .put("from", from.key.encoded).put("data", CryptoUtils.toBase64Url(json.toString().toByteArray())))
    private fun PhoneRig.sent(to: OtherPhone) = relays().filter { it.first == to.key }.map { it.second.getString("t") }

    @Test fun everyMessageOfACallGoesToTheCallPhoneWhateverIsOpened() {
        val rig = rig()
        rig.graph.sendCallRequest()
        val id = rig.call.attemptId!!
        rig.graph.navigation.open(c.key)
        rig.invite(InvitationKind.ACCEPT, b, id)
        assertEquals(CallPhase.SETUP, rig.call.phase)
        assertEquals(b.key, rig.call.peer)
        assertEquals(CallAttempt(b.key, id), rig.graph.storage.getCallAttempt())
        rig.graph.dispatchUiAction(UiAction.CancelCall(id))
        assertTrue(rig.sent(b).containsAll(listOf("call_request", "hello", "call_cancelled")))
        assertEquals(emptyList<String>(), rig.sent(c))
    }

    @Test fun thePersonInThisCallIsNotShownAsBusy() {
        val rig = rig()
        rig.invite(InvitationKind.REQUEST, b, "from-b")
        rig.list(b to PeerPresence.BUSY, c to PeerPresence.READY)
        rig.graph.callController.dispatch(CallEvent.Accept("from-b"))
        assertEquals(PeerPresence.READY, rig.graph.presence.value.second)
        rig.list(b to PeerPresence.BUSY, c to PeerPresence.BUSY)
        assertEquals(PeerPresence.READY, rig.graph.presence.value.second)
        rig.list(b to PeerPresence.OFFLINE, c to PeerPresence.READY)
        assertEquals("Lost is still shown", PeerPresence.OFFLINE, rig.graph.presence.value.second)
    }

    @Test fun aSecondCallerGetsBusyAndCannotDisturbTheCall() {
        val rig = rig()
        rig.graph.sendCallRequest()
        val id = rig.call.attemptId!!
        rig.invite(InvitationKind.ACCEPT, b, id)
        val before = rig.call
        val screen = rig.screen
        rig.invite(InvitationKind.REQUEST, c, "from-c")
        assertEquals(listOf("call_busy"), rig.sent(c))
        for (kind in listOf(InvitationKind.CANCEL, InvitationKind.DECLINE, InvitationKind.BUSY, InvitationKind.ACCEPT))
            rig.invite(kind, c, id)
        // The server lying about the sender does not help either: the signature decides.
        rig.invite(InvitationKind.CANCEL, c, id, routedAs = b)
        rig.relay(c, JSONObject().put("t", "enc").put("call_id", id))
        rig.list(b to PeerPresence.READY, c to PeerPresence.OFFLINE)
        rig.list(b to PeerPresence.READY)
        assertEquals(before, rig.call)
        assertEquals(screen, rig.screen)
        rig.invite(InvitationKind.CANCEL, b, id)
        assertEquals(CallPhase.ENDED, rig.call.phase)
    }

    @Test fun reconnectingFromTheCallEndedScreenStillFollowsTheServersList() {
        val rig = PhoneRig(b).apply { login(); list(b to PeerPresence.READY) }
        rig.graph.sendCallRequest()
        val id = rig.call.attemptId!!
        rig.invite(InvitationKind.ACCEPT, b, id)
        rig.invite(InvitationKind.CANCEL, b, id)
        assertTrue(rig.screen is UiState.CallEnded)
        rig.list(b to PeerPresence.OFFLINE)
        assertTrue("the ended screen stays until it is closed", rig.screen is UiState.CallEnded)
        rig.login() // what saving the server address does
        rig.list(b to PeerPresence.READY)
        assertEquals(PeerPresence.READY, (rig.screen as UiState.Standby).presence)
    }

    @Test fun beingToldBusyIsShownOnThatPhoneOnlyAndIsNotRemembered() {
        val rig = rig()
        rig.graph.sendCallRequest()
        rig.invite(InvitationKind.BUSY, b, rig.call.attemptId!!)
        assertEquals("On another call", (rig.screen as UiState.Standby).peerLabel)
        assertNull(rig.graph.storage.getCallAttempt())
        assertEquals("On another call", (rig.screen as UiState.Standby).peerLabel)
        rig.list(b to PeerPresence.BUSY, c to PeerPresence.READY)
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertEquals("User is Online", (rig.screen as UiState.Standby).peerLabel)
    }

    @Test fun aMissedCallOpensTheCallersScreenAndStaysThere() {
        val rig = rig()
        rig.list(b to PeerPresence.OFFLINE, c to PeerPresence.BUSY)
        rig.invite(InvitationKind.REQUEST, c, "from-c")
        assertEquals(UiState.IncomingCall::class, rig.screen::class)
        assertEquals("The dot follows the caller, who is busy only with us", PeerPresence.READY, rig.graph.presence.value.second)
        assertEquals(b.key, rig.graph.navigation.viewed!!.key)
        rig.graph.callController.dispatch(CallEvent.Timeout("from-c"))
        assertEquals(c.key, rig.graph.navigation.viewed!!.key)
        assertEquals("Missed Call", (rig.screen as UiState.Standby).peerLabel)
        rig.graph.navigation.open(b.key)
        assertEquals("Waiting for User…", (rig.graph.idleState() as UiState.Standby).peerLabel)
    }

    @Test fun rejoinIsOfferedOnlyForTheInterruptedPhone() {
        val rig = rig()
        rig.graph.storage.setCallAttempt(CallAttempt(c.key, "interrupted"))
        assertEquals("Start Call", (rig.graph.idleState() as UiState.Standby).actionText)
        rig.graph.navigation.open(c.key)
        assertEquals("Rejoin", (rig.graph.idleState() as UiState.Standby).actionText)
        // Calling someone else replaces nothing until that call starts; ending it clears only its own hint.
        rig.graph.navigation.open(b.key)
        rig.invite(InvitationKind.REQUEST, b, "from-b")
        rig.graph.dispatchUiAction(UiAction.DeclineCall("from-b"))
        assertEquals(CallAttempt(c.key, "interrupted"), rig.graph.storage.getCallAttempt())
        rig.graph.navigation.open(c.key)
        assertEquals("Rejoin", (rig.graph.idleState() as UiState.Standby).actionText)
    }

    @Test fun aShortConnectionLossKeepsTheRingingScreen() {
        val rig = rig()
        rig.invite(InvitationKind.REQUEST, c, "from-c")
        val ringing = rig.screen
        rig.client.wsListener.onFailure(rig.sockets.last(), java.io.IOException("lost"))
        assertEquals(ringing, rig.screen)
        rig.client.connect()
        rig.receive(JSONObject().put("t", "auth_ok"))
        rig.list(b to PeerPresence.READY, c to PeerPresence.BUSY)
        assertEquals(ringing, rig.screen)
        assertEquals(CallPhase.INCOMING, rig.call.phase)
    }

    @Test fun waitingUnknownAndUnnamedPhonesCannotRing() {
        val waiting = OtherPhone("New")
        val rig = PhoneRig(b, waiting = listOf(waiting))
        rig.login()
        rig.list(b to PeerPresence.READY)
        rig.invite(InvitationKind.REQUEST, waiting, "one")
        rig.invite(InvitationKind.REQUEST, OtherPhone("Stranger"), "two")
        rig.receive(JSONObject().put("t", "relay").put("data", "e30"))
        assertEquals(CallPhase.IDLE, rig.call.phase)
        assertTrue(rig.relays().isEmpty())
        rig.list(b to PeerPresence.READY, waiting to PeerPresence.READY)
        rig.invite(InvitationKind.REQUEST, waiting, "one")
        assertEquals(waiting.key, rig.call.peer)
    }
}
