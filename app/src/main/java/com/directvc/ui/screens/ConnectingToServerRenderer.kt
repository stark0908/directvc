package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class ConnectingToServerRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.ConnectingToServer
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.VISIBLE
        views.btnStateAction.visibility = View.GONE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.btnStartCall.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE
        views.incomingCallActions.visibility = View.GONE
        views.ivStatusIcon.visibility = View.GONE

        views.peerAvatarContainer.visibility = View.VISIBLE
        views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)
        views.tvPeerAvatarInitial.text = "U"

        views.pbConnecting.visibility = View.VISIBLE
        views.tvWaitingText.text = "Connecting to Server…"
        views.tvWaitingSubtext.text = if (state.retryCount > 0) {
            "Server unreachable. Retrying in ${state.retryCount}s…"
        } else {
            "Authenticating with Azure signaling server…"
        }
    }
}
