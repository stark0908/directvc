package com.directvc.ui

import com.directvc.app.AppPresenter
import com.directvc.net.PeerPresence
import com.directvc.pairing.PeerKey
import com.directvc.testing.*
import kotlin.test.Test

private val PEER = PeerKey.of(byteArrayOf(1))

class AppPresenterTest {
    @Test fun anOutcomeAppearsOnlyOnItsOwnPhone() {
        val other = PeerKey.of(byteArrayOf(2))
        val presenter = AppPresenter()
        presenter.recordOutcome(PEER, "Missed Call", "Missed")
        assertEquals("User is Online", presenter.standby(other, PeerPresence.READY, "User is Online", "").title)
        presenter.dismissOutcome(other)
        assertTrue(presenter.hasOutcome(PEER))
        assertEquals("Missed Call", presenter.standby(PEER, PeerPresence.READY, "User is Online", "").title)
    }

    @Test fun outcomesRetainTheirTitlesAcrossPresenceAndConnectionChanges() {
        for (outcome in listOf("No Answer", "Missed Call", "Call Declined", "Call Cancelled")) {
            val presenter = AppPresenter()
            presenter.recordOutcome(PEER, outcome, "Outcome detail")
            for (presence in PeerPresence.entries) {
                val model = presenter.standby(PEER, presence, "User is Online", "Ready for a new direct call.")
                assertEquals(outcome, model.title)
                assertEquals("Outcome detail", model.message)
                assertEquals(presence, model.presence)
            }
        }
    }

    @Test fun dismissalOrNextCallRestoresPresentationFromCurrentConnectionFacts() {
        val presenter = AppPresenter()
        presenter.recordOutcome(PEER, "Missed Call", "Missed")
        presenter.recordOutcome(PEER, "User went offline", "Presence")
        assertEquals("Missed Call", presenter.standby(PEER, PeerPresence.OFFLINE, "User went offline", "Presence").title)
        presenter.dismissOutcome(PEER)
        val offline = presenter.standby(PEER, PeerPresence.OFFLINE, "User is Online", "Ready for a new direct call.")
        assertEquals("Waiting for User…", offline.title)
        assertEquals(PeerPresence.OFFLINE, offline.presence)
        val online = presenter.standby(PEER, PeerPresence.READY,
            "Waiting for User…", "DirectVC will notify when User opens the app.")
        assertEquals("User is Online", online.title)
        assertEquals(PeerPresence.READY, online.presence)
        val busy = presenter.standby(PEER, PeerPresence.BUSY, "User is Online", "Ready for a new direct call.")
        assertEquals("On another call", busy.title)
    }
}
