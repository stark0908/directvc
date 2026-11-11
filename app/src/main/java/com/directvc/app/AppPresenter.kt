package com.directvc.app

import com.directvc.net.ConnectionModel
import com.directvc.call.CallModel
import com.directvc.call.CallPhase
import com.directvc.ui.ScreenModel
import com.directvc.ui.UiState

data class StandbyPresentation(val title: String, val message: String, val online: Boolean)

/** Outcome is presentation memory, independent of connection and peer observations. */
class AppPresenter {
    private var outcome: Pair<String, String>? = null

    fun screen(state: UiState, call: CallModel): ScreenModel = ScreenModel(
        state = state,
        callAttemptId = call.attemptId,
        canCancelCall = (state is UiState.OutgoingCall && call.phase == CallPhase.OUTGOING) ||
            (state is UiState.Connecting && call.phase == CallPhase.SETUP)
    )

    fun recordOutcome(title: String, message: String) {
        if (title in setOf("No Answer", "Missed Call", "Call Declined", "Call Cancelled")) outcome = title to message
    }

    fun dismissOutcome() { outcome = null }

    fun standby(connection: ConnectionModel, defaultTitle: String, defaultMessage: String): StandbyPresentation {
        val online = connection.authorized && connection.peerOnline
        val pending = outcome
        val title = if (defaultTitle in setOf("User is Online", "Waiting for User…")) {
            if (online) "User is Online" else "Waiting for User…"
        } else defaultTitle
        val message = if (defaultMessage in setOf("Ready for a new direct call.", "DirectVC will notify when User opens the app.")) {
            if (online) "Ready for a new direct call." else "DirectVC will notify when User opens the app."
        } else defaultMessage
        return StandbyPresentation(pending?.first ?: title, pending?.second ?: message, online)
    }
}
