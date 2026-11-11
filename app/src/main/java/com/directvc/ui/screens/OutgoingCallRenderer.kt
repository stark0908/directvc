package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class OutgoingCallRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit, private val chrome: CallChromeRenderer) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.OutgoingCall
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.VISIBLE
        views.btnStateAction.visibility = View.GONE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE
        views.ivStatusIcon.visibility = View.GONE

        views.peerAvatarContainer.visibility = View.VISIBLE
        views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_green)

        views.tvWaitingText.text = views.string(R.string.calling_1_s, state.peerName)
        views.tvWaitingSubtext.text = views.string(R.string.waiting_for_1_s_to_accept, state.peerName)

        views.btnStartCall.visibility = View.GONE
        views.incomingCallActions.visibility = View.GONE
        chrome.renderActiveCallEndButton()
    }
}
