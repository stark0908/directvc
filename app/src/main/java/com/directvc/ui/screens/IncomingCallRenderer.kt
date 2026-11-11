package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class IncomingCallRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.IncomingCall
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.VISIBLE
        views.btnStateAction.visibility = View.GONE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE
        views.ivStatusIcon.visibility = View.GONE

        views.peerAvatarContainer.visibility = View.VISIBLE
        views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_green)
        views.tvPeerAvatarInitial.text = state.peerName.firstOrNull()?.uppercase() ?: "U"

        views.tvWaitingText.text = "${state.peerName} is Calling"
        views.tvWaitingSubtext.text = "Incoming encrypted 1080p video call"

        views.btnStartCall.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE
        views.incomingCallActions.visibility = View.VISIBLE
        views.btnAcceptCall.setOnClickListener { dispatch(UiAction.AcceptCall(state.attemptId)) }
        views.btnDeclineCall.setOnClickListener { dispatch(UiAction.DeclineCall(state.attemptId)) }
    }
}
