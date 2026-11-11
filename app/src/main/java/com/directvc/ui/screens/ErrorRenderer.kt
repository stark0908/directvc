package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class ErrorRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.Error
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.VISIBLE
        views.peerAvatarContainer.visibility = View.GONE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE
        views.btnStartCall.visibility = View.GONE
        views.incomingCallActions.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE

        views.ivStatusIcon.visibility = View.VISIBLE
        views.ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
        views.tvWaitingText.text = views.copy(state.title)
        views.tvWaitingSubtext.text = views.copy(state.message)

        views.btnStateAction.visibility = View.VISIBLE
        views.btnStateAction.text = views.copy(state.actionText)
        views.btnStateAction.setOnClickListener { dispatch(state.action) }
    }
}
