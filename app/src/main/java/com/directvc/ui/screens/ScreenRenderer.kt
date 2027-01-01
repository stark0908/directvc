package com.directvc.ui.screens

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import android.transition.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
    private val phones = PhoneListRenderer(views, dispatch)
    private val naming = NamePhoneRenderer(views, dispatch)
    private val server = ConnectingToServerRenderer(views, dispatch)
    private val standby = StandbyRenderer(views, dispatch)
    private val outgoing = OutgoingCallRenderer(views, dispatch, chrome)
    private val incoming = IncomingCallRenderer(views, dispatch)
    private val connecting = ConnectingRenderer(views, dispatch, chrome)
    private val call = InCallRenderer(views, dispatch, local, chrome)
    private val ended = CallEndedRenderer(views, dispatch)
    private val error = ErrorRenderer(views, dispatch)

    private var previousState: UiState? = null
    private var statusBarHidden = false

    fun render(model: ScreenModel) {
        TransitionManager.endTransitions(views.rootContainer)
        // In-call updates (mute, camera, status) change in place; a screen transition there makes the video blink.
        if (previousState != null && previousState != model.state && views.rootContainer.motionEnabled() &&
            !(previousState is UiState.InCall && model.state is UiState.InCall) &&
            (model.state as? UiState.InCall)?.isInPictureInPicture != true &&
            (previousState as? UiState.InCall)?.isInPictureInPicture != true) {
            val transition = TransitionSet().addTransition(Fade().setDuration(180L)).addTransition(ChangeBounds().setDuration(220L))
            listOf(views.remoteVideoView, views.localPreview, views.remoteVideoPausedOverlay,
                views.controlsLayout, views.peerAvatarContainer, views.llStatusIndicators, views.btnServerSettings).forEach { transition.excludeTarget(it, true) }
            TransitionManager.beginDelayedTransition(views.rootContainer, transition)
        }
        if (views.rootContainer.motionEnabled()) {
            if (previousState is UiState.PhoneList && model.state.isOnePhone) chrome.slideScreenIn(fromRight = true)
            if (previousState?.isOnePhone == true && model.state is UiState.PhoneList) chrome.slideScreenIn(fromRight = false)
        }
        val enteringCall = previousState != null && model.state is UiState.InCall && previousState !is UiState.InCall
        previousState = model.state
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
            is UiState.NamePhone -> naming.render(model)
            is UiState.PhoneList -> phones.render(model)
            is UiState.Error -> error.render(model)
        }
        if (enteringCall && views.rootContainer.isLaidOut && !(model.state as UiState.InCall).isInPictureInPicture && views.rootContainer.motionEnabled()) {
            views.controlsLayout.alpha = 0f
            views.controlsLayout.animate().alpha(1f).setDuration(350L).start()
        }
        with(views) {
            tvPhoneName.text = model.state.shownPhoneName.orEmpty()
            tvPhoneName.visibility = if (tvPhoneName.text.isEmpty()) View.GONE else View.VISIBLE
            tvWaitingSubtext.visibility = if (tvWaitingSubtext.text.isEmpty() ||
                tvWaitingSubtext.text == tvWaitingText.text) View.GONE else View.VISIBLE
        }
    }

    private val UiState.isOnePhone get() = this is UiState.Standby || this is UiState.Pairing.AwaitingApproval ||
        this is UiState.Pairing.ServerRejected

    private fun resetSharedViews(state: UiState) = with(views) {
        // Cancel callbacks that could overwrite a newer screen after its render.
        ++local.controlsAnimationGeneration
        controlsLayout.animate().cancel()
        btnServerSettings.animate().cancel()
        controlsLayout.alpha = 1f
        controlsLayout.translationY = 0f
        btnServerSettings.alpha = 1f
        val inCall = state as? UiState.InCall
        if (inCall?.isInPictureInPicture == true) chrome.restPreview()
        if (inCall == null) {
            // Hiding the full-screen SurfaceView recreates its surface.
            remoteVideoView.visibility = View.GONE
            localPreview.visibility = View.GONE
            chrome.endCallMotion()
            local.areInCallControlsVisible = true
            local.isLocalVideoExpanded = false
            chrome.applyRemoteOverlayLayout(false)
            chrome.freezeRemoteFrame(false)
            callStatusContainer.setBackgroundResource(R.drawable.bg_call_status)
            val pillPadding = (14 * rootContainer.resources.displayMetrics.density).toInt()
            callStatusContainer.setPadding(pillPadding, 0, pillPadding, 0)
        }
        rootContainer.setBackgroundResource(R.color.call_surface)
        generateSequence(rootContainer.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window?.let { window ->
                // In a call the bars are transparent so the video shows edge to edge.
                val color = if (inCall == null) ContextCompat.getColor(rootContainer.context, R.color.canvas)
                    else android.graphics.Color.TRANSPARENT
                window.statusBarColor = color
                window.navigationBarColor = color
                WindowCompat.getInsetsController(window, rootContainer).apply {
                    isAppearanceLightStatusBars = inCall == null
                    isAppearanceLightNavigationBars = inCall == null
                    // Immersive call: no clock/battery over the video; a swipe from the top shows them briefly.
                    if ((inCall != null) != statusBarHidden) {
                        statusBarHidden = inCall != null
                        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        if (statusBarHidden) hide(WindowInsetsCompat.Type.statusBars()) else show(WindowInsetsCompat.Type.statusBars())
                    }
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
        // pbConnecting is set by each screen: hiding and re-showing it here restarted its spin on every render.
        listOf(peerAvatarContainer, ivStatusIcon, pairingContainer,
            btnStartPairing, inputPhoneName, tvPairingCode, tvPairingInstructions, pairingActions,
            terminalApprovalCard, tvAwaitingApproval, btnStateAction, btnStartCall,
            btnResetPairing, btnCancelOutgoingCall, incomingCallActions, controlsLayout,
            tvCallTimer, ivRemoteMuteIndicator, pbNetworkDrop,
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
        if (state !is UiState.NamePhone) {
            inputPhoneName.tag = null
            inputPhoneName.setText("")
        }
        if (state !is UiState.PhoneList) phoneList.removeAllViews()
        phoneList.visibility = if (state is UiState.PhoneList) View.VISIBLE else View.GONE
        // Each row has its own dot, so the single one at the top says nothing here.
        viewDotPeer.visibility = if (state is UiState.PhoneList) View.GONE else View.VISIBLE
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
