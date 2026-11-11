package com.directvc.ui

import com.directvc.app.AppPresenter
import com.directvc.net.ConnectionModel
import com.directvc.net.ConnectionStatus
import org.junit.Assert.*
import org.junit.Test

class AppPresenterTest {
    @Test fun outcomesRetainTheirTitlesAcrossPresenceAndConnectionChanges() {
        for (outcome in listOf("No Answer", "Missed Call", "Call Declined", "Call Cancelled")) {
            val presenter = AppPresenter()
            presenter.recordOutcome(outcome, "Outcome detail")
            for (connection in listOf(ConnectionModel(), ConnectionModel(status = ConnectionStatus.RETRYING),
                ConnectionModel(status = ConnectionStatus.AUTHORIZED),
                ConnectionModel(status = ConnectionStatus.AUTHORIZED, peerOnline = true))) {
                val model = presenter.standby(connection, "User is Online", "Ready for a new direct call.")
                assertEquals(outcome, model.title)
                assertEquals("Outcome detail", model.message)
                assertEquals(connection.authorized && connection.peerOnline, model.online)
            }
        }
    }

    @Test fun dismissalOrNextCallRestoresPresentationFromCurrentConnectionFacts() {
        val presenter = AppPresenter()
        presenter.recordOutcome("Missed Call", "Missed")
        presenter.recordOutcome("User went offline", "Presence")
        assertEquals("Missed Call", presenter.standby(ConnectionModel(), "User went offline", "Presence").title)
        presenter.dismissOutcome()
        val offline = presenter.standby(ConnectionModel(), "User is Online", "Ready for a new direct call.")
        assertEquals("Waiting for User…", offline.title)
        assertFalse(offline.online)
        val online = presenter.standby(ConnectionModel(status = ConnectionStatus.AUTHORIZED, peerOnline = true),
            "Waiting for User…", "DirectVC will notify when User opens the app.")
        assertEquals("User is Online", online.title)
        assertTrue(online.online)
    }
}
