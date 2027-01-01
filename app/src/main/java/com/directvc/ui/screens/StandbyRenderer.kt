package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.net.PeerPresence
import com.directvc.ui.*

internal class StandbyRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.Standby
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.VISIBLE
        views.btnStateAction.visibility = View.GONE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE
        views.ivStatusIcon.visibility = View.GONE

        views.peerAvatarContainer.visibility = View.VISIBLE
        views.peerPresenceRing.setBackgroundResource(
            when (state.presence) {
                PeerPresence.READY -> R.drawable.bg_presence_badge_green
                PeerPresence.BUSY -> R.drawable.bg_presence_badge_amber
                PeerPresence.OFFLINE -> R.drawable.bg_presence_badge_red
            }
        )

        views.tvWaitingText.text = if (state.waitsForNamed) views.string(R.string.waiting_for_named, state.phoneName!!)
            else views.copy(state.peerLabel)
        views.tvWaitingSubtext.text = views.copy(state.substatus)
        views.tvWaitingText.setOnClickListener {
            dispatch(UiAction.DismissOutcome)
        }

        views.btnStartCall.visibility = if (state.canCall) View.VISIBLE else View.GONE
        views.btnStartCall.text = views.copy(state.actionText)
        views.btnStartCall.setOnClickListener { dispatch(UiAction.StartCall) }
        views.incomingCallActions.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE
    }
}
