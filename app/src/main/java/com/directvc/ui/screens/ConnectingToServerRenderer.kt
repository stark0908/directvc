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

        views.pbConnecting.visibility = View.VISIBLE
        views.tvWaitingText.text = views.string(R.string.connecting_to_server)
        views.tvWaitingSubtext.text = if (state.retryCount > 0) {
            views.string(R.string.server_unreachable_retrying_in_1_ss, state.retryCount)
        } else {
            views.string(R.string.authenticating_with_azure_signaling_server)
        }
    }
}
