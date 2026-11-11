package com.directvc.ui.screens

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import com.directvc.R
import com.directvc.app.UiLocalState
import com.directvc.ui.*

/** Shared defaults plus a screen renderer assign all owned properties on every render. */
class ScreenRenderer(
    private val views: ScreenViews,
    private val local: UiLocalState,
    private val chrome: CallChromeRenderer,
    dispatch: (UiAction) -> Unit
) {
    private val permission = PermissionRequiredRenderer(views, dispatch)
    private val pairing = PairingRenderer(views, dispatch)
    private val server = ConnectingToServerRenderer(views, dispatch)
    private val standby = StandbyRenderer(views, dispatch)
    private val outgoing = OutgoingCallRenderer(views, dispatch, chrome)
    private val incoming = IncomingCallRenderer(views, dispatch)
    private val connecting = ConnectingRenderer(views, dispatch, chrome)
    private val call = InCallRenderer(views, dispatch, local, chrome)
    private val ended = CallEndedRenderer(views, dispatch)
    private val error = ErrorRenderer(views, dispatch)

    fun render(model: ScreenModel) {
        chrome.bind(model)
        resetSharedViews(model.state)
        when (model.state) {
            is UiState.PermissionRequired -> permission.render(model)
            is UiState.Pairing -> pairing.render(model)
            is UiState.ConnectingToServer -> server.render(model)
            is UiState.Standby -> standby.render(model)
            is UiState.OutgoingCall -> outgoing.render(model)
            is UiState.IncomingCall -> incoming.render(model)
            is UiState.Connecting -> connecting.render(model)
            is UiState.InCall -> call.render(model)
            is UiState.CallEnded -> ended.render(model)
            is UiState.Error -> error.render(model)
        }
        with(views) {
            tvWaitingSubtext.visibility = if (tvWaitingSubtext.text.isEmpty() ||
                tvWaitingSubtext.text == tvWaitingText.text) View.GONE else View.VISIBLE
        }
    }

    private fun resetSharedViews(state: UiState) = with(views) {
        // Cancel callbacks that could overwrite a newer screen after its render.
        ++local.controlsAnimationGeneration
        controlsLayout.animate().cancel()
        btnServerSettings.animate().cancel()
        controlsLayout.alpha = 1f
        controlsLayout.translationY = 0f
        btnServerSettings.alpha = 1f
        val inCall = state as? UiState.InCall
        if (inCall == null) {
            chrome.detach()
            local.areInCallControlsVisible = true
            local.isLocalVideoExpanded = false
            chrome.applyRemoteOverlayLayout(false)
        }
        rootContainer.setBackgroundResource(if (inCall == null) R.color.canvas else R.color.call_surface)
        generateSequence(rootContainer.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window?.let { window ->
                val color = ContextCompat.getColor(rootContainer.context,
                    if (inCall == null) R.color.canvas else R.color.call_surface)
                window.statusBarColor = color
                window.navigationBarColor = color
                WindowCompat.getInsetsController(window, rootContainer).apply {
                    isAppearanceLightStatusBars = inCall == null
                    isAppearanceLightNavigationBars = inCall == null
                }
            }
        btnServerSettings.setColorFilter(if (inCall == null)
            ContextCompat.getColor(rootContainer.context, R.color.text_primary) else ContextCompat.getColor(rootContainer.context, R.color.on_color))
        llStatusIndicators.visibility = if (inCall?.isInPictureInPicture == true) View.GONE else View.VISIBLE
        btnServerSettings.visibility = View.VISIBLE
        waitingLayout.visibility = View.VISIBLE
        contentScroll.visibility = if (inCall == null) View.VISIBLE else View.GONE
        btnStateAction.setBackgroundResource(R.drawable.bg_primary_button)
        btnStateAction.setTextColor(ContextCompat.getColorStateList(rootContainer.context, R.color.button_on_color))
        tvWaitingSubtext.visibility = View.VISIBLE
        callStatusContainer.visibility = if (inCall == null) View.GONE else View.VISIBLE
        listOf(peerAvatarContainer, ivStatusIcon, pbConnecting, pairingContainer,
            btnStartPairing, tvPairingCode, tvPairingInstructions, pairingActions,
            terminalApprovalCard, tvAwaitingApproval, btnStateAction, btnStartCall,
            btnResetPairing, btnCancelOutgoingCall, incomingCallActions, controlsLayout,
            tvCallTimer, ivRemoteMuteIndicator, pbNetworkDrop, remoteVideoView, localVideoView,
            remoteVideoPausedOverlay, tvRemotePausedTitle, tvRemotePausedSubtext,
            tvReconnectingBanner, tvCallEndedDuration).forEach { it.visibility = View.GONE }
        listOf(btnStateAction, btnStartCall, btnMatchCode, btnRejectCode, btnAcceptCall,
            btnDeclineCall, btnCancelOutgoingCall, btnEndCall, tvWaitingText).forEach {
            it.setOnClickListener(null)
            it.isClickable = false
            it.isEnabled = true
        }
        ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
        btnMute.setImageResource(R.drawable.ic_mic_on)
        btnCameraToggle.setImageResource(R.drawable.ic_camera_on)
        btnScreenShare.setImageResource(R.drawable.ic_screen_share)
        listOf(btnMute, btnCameraToggle, btnScreenShare).forEach {
            it.setBackgroundResource(R.drawable.bg_call_button)
            it.setColorFilter(ContextCompat.getColor(rootContainer.context, R.color.text_primary))
        }
        tvWaitingText.text = ""
        tvWaitingSubtext.text = ""
        tvPairingCode.text = ""
        tvApprovalCommand.text = ""
        tvAwaitingApproval.text = ""
        tvCallEndedDuration.text = ""
        tvRemotePausedTitle.text = ""
        tvRemotePausedSubtext.text = ""
        btnStateAction.text = ""
        btnStartCall.text = ""
        peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_red)
        tvScreenShareIndicator.visibility = if (inCall?.isScreenSharing == true && !inCall.isInPictureInPicture)
            View.VISIBLE else View.GONE
        val restrictions = inCall?.mediaRestrictions.orEmpty()
        tvMediaRestrictions.text = restrictions.joinToString("\n")
        tvMediaRestrictions.visibility = if (inCall != null && !inCall.isInPictureInPicture && restrictions.isNotEmpty())
            View.VISIBLE else View.GONE
    }
}
