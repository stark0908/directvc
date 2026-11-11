package com.directvc.ui.screens

import android.view.View
import com.directvc.R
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
            if (state.isPeerOnline) R.drawable.bg_presence_badge_green else R.drawable.bg_presence_badge_red
        )
        views.tvPeerAvatarInitial.text = state.peerLabel.firstOrNull()?.uppercase() ?: "U"

        views.tvWaitingText.text = state.peerLabel
        views.tvWaitingSubtext.text = state.substatus
        views.tvWaitingText.setOnClickListener {
            dispatch(UiAction.DismissOutcome)
        }

        views.btnStartCall.visibility = if (state.isPeerOnline) View.VISIBLE else View.GONE
        views.btnStartCall.text = state.actionText
        views.btnStartCall.setOnClickListener { dispatch(UiAction.StartCall) }
        views.incomingCallActions.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE
    }
}
