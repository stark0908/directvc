package com.directvc.app

import com.directvc.net.PeerPresence
import com.directvc.call.CallModel
import com.directvc.call.CallPhase
import com.directvc.pairing.PeerKey
import com.directvc.ui.ScreenModel
import com.directvc.ui.UiState

data class StandbyPresentation(val title: String, val message: String, val presence: PeerPresence)

/** Outcomes are presentation memory for each phone, independent of connection and peer observations. */
class AppPresenter {
    private val outcomes = mutableMapOf<PeerKey, Pair<String, String>>()
    fun hasOutcome(peer: PeerKey): Boolean = peer in outcomes

    fun screen(state: UiState, call: CallModel): ScreenModel = ScreenModel(
        state = state,
        callAttemptId = call.attemptId,
        canCancelCall = (state is UiState.OutgoingCall && call.phase == CallPhase.OUTGOING) ||
            (state is UiState.Connecting && call.phase == CallPhase.SETUP)
    )

    fun recordOutcome(peer: PeerKey, title: String, message: String) {
        if (title in setOf("No Answer", "Missed Call", "Call Declined", "Call Cancelled")) outcomes[peer] = title to message
    }

    fun dismissOutcome(peer: PeerKey) { outcomes.remove(peer) }

    fun standby(peer: PeerKey, presence: PeerPresence, defaultTitle: String, defaultMessage: String,
        serverLost: Boolean = false): StandbyPresentation {
        val pending = outcomes[peer]
        val title = if (defaultTitle in setOf("User is Online", "Waiting for User…")) {
            when (presence) {
                PeerPresence.READY -> "User is Online"
                PeerPresence.BUSY -> "On another call"
                PeerPresence.OFFLINE -> if (serverLost) "Server unreachable" else "Waiting for User…"
            }
        } else defaultTitle
        val message = if (defaultMessage in setOf("Ready for a new direct call.", "DirectVC will notify when User opens the app.")) {
            when (presence) {
                PeerPresence.READY -> "Ready for a new direct call."
                PeerPresence.BUSY -> "Try again when the call is over."
                PeerPresence.OFFLINE -> if (serverLost) "Server unreachable, retrying" else "DirectVC will notify when User opens the app."
            }
        } else defaultMessage
        return StandbyPresentation(pending?.first ?: title, pending?.second ?: message, presence)
    }
}
