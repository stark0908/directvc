package com.directvc.ui

import com.directvc.app.AppPresenter
import com.directvc.net.PeerPresence
import org.junit.Assert.*
import org.junit.Test

class AppPresenterTest {
    @Test fun outcomesRetainTheirTitlesAcrossPresenceAndConnectionChanges() {
        for (outcome in listOf("No Answer", "Missed Call", "Call Declined", "Call Cancelled")) {
            val presenter = AppPresenter()
            presenter.recordOutcome(outcome, "Outcome detail")
            for (presence in PeerPresence.entries) {
                val model = presenter.standby(presence, "User is Online", "Ready for a new direct call.")
                assertEquals(outcome, model.title)
                assertEquals("Outcome detail", model.message)
                assertEquals(presence, model.presence)
            }
        }
    }

    @Test fun dismissalOrNextCallRestoresPresentationFromCurrentConnectionFacts() {
        val presenter = AppPresenter()
        presenter.recordOutcome("Missed Call", "Missed")
        presenter.recordOutcome("User went offline", "Presence")
        assertEquals("Missed Call", presenter.standby(PeerPresence.OFFLINE, "User went offline", "Presence").title)
        presenter.dismissOutcome()
        val offline = presenter.standby(PeerPresence.OFFLINE, "User is Online", "Ready for a new direct call.")
        assertEquals("Waiting for User…", offline.title)
        assertEquals(PeerPresence.OFFLINE, offline.presence)
        val online = presenter.standby(PeerPresence.READY,
            "Waiting for User…", "DirectVC will notify when User opens the app.")
        assertEquals("User is Online", online.title)
        assertEquals(PeerPresence.READY, online.presence)
        val busy = presenter.standby(PeerPresence.BUSY, "User is Online", "Ready for a new direct call.")
        assertEquals("On another call", busy.title)
    }
}
