package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class PermissionRequiredRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.PermissionRequired
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.GONE
        views.peerAvatarContainer.visibility = View.GONE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE
        views.btnStartCall.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE
        views.incomingCallActions.visibility = View.GONE

        views.ivStatusIcon.visibility = View.VISIBLE
        views.ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
        views.tvWaitingText.text = "Permissions Required"
        views.tvWaitingSubtext.text = if (state.isPermanentlyDenied) {
            "Camera and Microphone permissions were permanently denied. Please grant them in System Settings to make calls."
        } else {
            "DirectVC requires camera and microphone permissions for direct hardware-accelerated video calls."
        }

        views.btnStateAction.visibility = View.VISIBLE
        views.btnStateAction.text = if (state.isPermanentlyDenied) "Open Settings" else "Grant Permissions"
        views.btnStateAction.setOnClickListener { dispatch(UiAction.RequestPermissions(state.isPermanentlyDenied)) }
    }
}
