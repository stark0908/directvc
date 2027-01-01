package com.directvc.ui.screens

import android.view.View
import androidx.core.content.ContextCompat
import com.directvc.R
import com.directvc.ui.*
import com.directvc.app.UiLocalState

internal class InCallRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit, private val local: UiLocalState, private val chrome: CallChromeRenderer) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.InCall
        if (state.isCameraOff) local.isLocalVideoExpanded = false
        val attemptId = model.callAttemptId
        views.btnEndCall.setOnClickListener { attemptId?.let { dispatch(UiAction.CancelCall(it)) } }
        views.waitingLayout.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE

        views.btnMute.isSelected = state.isMicMuted
        views.btnCameraToggle.isSelected = state.isCameraOff
        views.btnMute.contentDescription = views.string(if (state.isMicMuted) R.string.unmute_audio else R.string.mute_audio)
        views.btnCameraToggle.contentDescription = views.string(if (state.isCameraOff) R.string.turn_on_camera else R.string.toggle_video)
        if (state.isMicMuted) {
            views.btnMute.setImageResource(R.drawable.ic_mic_off)
            views.btnMute.setBackgroundResource(R.drawable.bg_call_button)
            views.btnMute.setColorFilter(ContextCompat.getColor(views.rootContainer.context, R.color.on_color))
        } else {
            views.btnMute.setImageResource(R.drawable.ic_mic_on)
            views.btnMute.setBackgroundResource(R.drawable.bg_call_button)
            views.btnMute.setColorFilter(ContextCompat.getColor(views.rootContainer.context, R.color.text_primary))
        }

        if (state.isCameraOff) {
            views.btnCameraToggle.setImageResource(R.drawable.ic_camera_off)
            views.btnCameraToggle.setBackgroundResource(R.drawable.bg_call_button)
            views.btnCameraToggle.setColorFilter(ContextCompat.getColor(views.rootContainer.context, R.color.on_color))
        } else {
            views.btnCameraToggle.setImageResource(R.drawable.ic_camera_on)
            views.btnCameraToggle.setBackgroundResource(R.drawable.bg_call_button)
            views.btnCameraToggle.setColorFilter(ContextCompat.getColor(views.rootContainer.context, R.color.text_primary))
        }

        if (state.isScreenSharing) {
            views.btnScreenShare.setImageResource(R.drawable.ic_screen_share)
            views.btnScreenShare.setBackgroundResource(R.drawable.bg_circle_button_green)
            views.btnScreenShare.setColorFilter(ContextCompat.getColor(views.rootContainer.context, R.color.on_color))
        } else {
            views.btnScreenShare.setImageResource(R.drawable.ic_screen_share)
            views.btnScreenShare.setBackgroundResource(R.drawable.bg_call_button)
            views.btnScreenShare.setColorFilter(ContextCompat.getColor(views.rootContainer.context, R.color.text_primary))
        }

        if (state.isInPictureInPicture) {
            local.isLocalVideoExpanded = false
            chrome.applyVideoFocusLayout()
            chrome.cancelControlsAutoHide()
            views.controlsLayout.visibility = View.GONE
            chrome.renderActiveCallEndButton()
            views.localPreview.visibility = View.GONE
            views.tvReconnectingBanner.visibility = if (state.isReconnecting) View.VISIBLE else View.GONE
            views.pbNetworkDrop.visibility = View.GONE
            views.tvCallTimer.visibility = View.GONE
            views.llStatusIndicators.visibility = View.GONE
            views.btnServerSettings.visibility = View.GONE
            views.remoteVideoView.visibility = View.VISIBLE
            chrome.renderRemoteVideoOverlay(state)
            chrome.renderInCallChromeVisibility()
            if (state.isReconnecting) views.tvRemotePausedTitle.visibility = View.GONE
            return
        }

        chrome.renderInCallChromeVisibility()
        views.pbNetworkDrop.visibility = if (state.isReconnecting) View.VISIBLE else View.GONE
        views.tvReconnectingBanner.visibility = if (state.isReconnecting) View.VISIBLE else View.GONE

        views.remoteVideoView.visibility = if (state.isVideo) View.VISIBLE else View.GONE
        views.localPreview.visibility = if (state.isVideo && !state.isCameraOff) View.VISIBLE else View.GONE
        chrome.applyVideoFocusLayout()

        chrome.renderRemoteVideoOverlay(state)

        if (!local.areInCallControlsVisible) {
            views.controlsLayout.visibility = View.GONE
            views.btnServerSettings.visibility = View.GONE
        } else {
            views.controlsLayout.visibility = View.VISIBLE
            views.controlsLayout.alpha = 1f
            views.btnServerSettings.visibility = View.VISIBLE
            views.btnServerSettings.alpha = 1f
        }
        chrome.renderActiveCallEndButton()

    }
}
