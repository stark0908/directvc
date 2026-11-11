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
        views.tvWaitingText.text = views.string(R.string.permissions_required)
        views.tvWaitingSubtext.text = if (state.isPermanentlyDenied) {
            views.string(R.string.camera_and_microphone_permissions_were_permanently_denied_plea)
        } else {
            views.string(R.string.directvc_requires_camera_and_microphone_permissions_for_direct)
        }

        views.btnStateAction.visibility = View.VISIBLE
        views.btnStateAction.text = if (state.isPermanentlyDenied) views.string(R.string.open_settings) else views.string(R.string.grant_permissions)
        views.btnStateAction.setOnClickListener { dispatch(UiAction.RequestPermissions(state.isPermanentlyDenied)) }
    }
}
