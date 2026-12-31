package com.directvc.ui

import com.directvc.app.DirectVcApplication
import com.directvc.call.CallEvent
import com.directvc.call.CallPhase
import com.directvc.net.PeerPresence
import com.directvc.pairing.PeerKey
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The number of saved phones decides between the setup screen, one phone's screen and the list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class, shadows = [ShadowIdentitySigner::class])
class ManyPhonesNavigationTest {
    private val b = OtherPhone("Bea")
    private val c = OtherPhone("Cal")

    private fun PhoneRig.rows(): Map<String, PhoneStatus> =
        (screen as UiState.PhoneList).phones.associate { it.name to it.status }

    @Test fun onePhoneNeverShowsAListOrAName() {
        val rig = PhoneRig(b)
        rig.login()
        rig.list(b to PeerPresence.READY)
        assertNull((rig.screen as UiState.Standby).phoneName)
        assertFalse("Back leaves the app as before", rig.graph.backToPhoneList())
        rig.graph.sendCallRequest()
        assertNull((rig.screen as UiState.OutgoingCall).peerName)
    }

    @Test fun severalPhonesOpenOnTheListAndBackReturnsToIt() {
        val waiting = OtherPhone("New")
        val rig = PhoneRig(b, c, waiting = listOf(waiting))
        rig.login()
        rig.list(b to PeerPresence.READY, c to PeerPresence.BUSY)
        assertEquals(mapOf("Bea" to PhoneStatus.READY, "Cal" to PhoneStatus.BUSY, "New" to PhoneStatus.WAITING), rig.rows())
        assertFalse(rig.graph.backToPhoneList())
        rig.graph.dispatchUiAction(UiAction.OpenPhone(b.key))
        assertEquals("Bea", (rig.screen as UiState.Standby).phoneName)
        assertEquals(PeerPresence.READY, rig.graph.presence.value.second)
        assertTrue(rig.graph.backToPhoneList())
        rig.graph.dispatchUiAction(UiAction.OpenPhone(waiting.key))
        assertEquals("New", (rig.screen as UiState.Pairing.AwaitingApproval).phoneName)
        assertTrue(rig.graph.backToPhoneList())
        rig.list(b to PeerPresence.OFFLINE, waiting to PeerPresence.READY)
        assertEquals(mapOf("Bea" to PhoneStatus.OFFLINE, "Cal" to PhoneStatus.OFFLINE, "New" to PhoneStatus.READY), rig.rows())
        rig.graph.dispatchUiAction(UiAction.OpenPhone(c.key))
        assertEquals("The server dropped only this pair", UiState.Pairing.ServerRejected("Cal"), rig.screen)
        assertTrue(rig.graph.backToPhoneList())
        rig.client.wsListener.onFailure(rig.sockets.last(), java.io.IOException("lost"), null)
        assertEquals(PhoneStatus.OFFLINE, rig.rows()["New"])
    }

    @Test fun anIncomingCallShowsTheCallerAndAfterwardsItsScreen() {
        val rig = PhoneRig(b, c)
        rig.login()
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        rig.receive(org.json.JSONObject().put("t", "relay").put("from", c.key.encoded).put("data",
            com.directvc.crypto.CryptoUtils.toBase64Url(com.directvc.call.InvitationProtocol.message(
                com.directvc.call.InvitationKind.REQUEST, PeerKey.of(rig.graph.identitySigner.publicKeyDer), "call",
                System.currentTimeMillis(), c.signer).toString().toByteArray())))
        assertEquals(UiState.IncomingCall("Cal", "call"), rig.screen)
        assertFalse("A call is never left for the list", rig.graph.backToPhoneList())
        rig.graph.pairingManager.removePhone(b.key) // even if only one phone is left meanwhile
        assertEquals(CallPhase.INCOMING, rig.graph.callController.state.phase)
        rig.graph.callController.dispatch(CallEvent.Timeout("call"))
        assertEquals("Missed Call", (rig.screen as UiState.Standby).peerLabel)
        assertNull((rig.screen as UiState.Standby).phoneName)
    }

    @Test fun removingBackToOnePhoneDropsTheListAndRemovingAllShowsSetup() {
        val rig = PhoneRig(b, c)
        rig.login()
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        assertTrue(rig.screen is UiState.PhoneList)
        rig.graph.removePhone(c.key)
        assertNull((rig.screen as UiState.Standby).phoneName)
        rig.graph.removePhone(b.key)
        assertEquals(UiState.Pairing.EnterAddress, rig.screen)
    }

    @Test fun renamingReturnsToWhereItStarted() {
        val rig = PhoneRig(b, c)
        rig.login()
        rig.list(b to PeerPresence.READY, c to PeerPresence.READY)
        rig.graph.dispatchUiAction(UiAction.EditPhoneName(c.key))
        assertEquals(UiState.NamePhone(c.key, "Cal"), rig.screen)
        rig.graph.dispatchUiAction(UiAction.RenamePhone(c.key, "Work"))
        assertEquals(setOf("Bea", "Work"), rig.rows().keys)
    }
}
