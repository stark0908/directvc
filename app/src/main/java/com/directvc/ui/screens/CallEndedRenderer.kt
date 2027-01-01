package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class CallEndedRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.CallEnded
        views.waitingLayout.visibility = View.VISIBLE
        views.btnServerSettings.visibility = View.VISIBLE
        views.pairingContainer.visibility = View.GONE
        views.terminalApprovalCard.visibility = View.GONE
        views.pbConnecting.visibility = View.GONE
        views.btnStartCall.visibility = View.GONE
        views.incomingCallActions.visibility = View.GONE
        views.btnCancelOutgoingCall.visibility = View.GONE
        views.ivStatusIcon.visibility = View.GONE

        views.peerAvatarContainer.visibility = View.VISIBLE
        views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_red)

        views.tvWaitingText.text = views.copy(state.title)
        views.tvWaitingSubtext.text = views.copy(state.substatus)

        val duration = state.durationText
        if (duration != null) {
            views.tvCallEndedDuration.visibility = View.VISIBLE
            views.tvCallEndedDuration.text = views.string(R.string.call_duration, duration)
        } else {
            views.tvCallEndedDuration.visibility = View.GONE
        }

        views.btnStateAction.setBackgroundResource(R.drawable.bg_secondary_button)
        views.btnStateAction.setTextColor(androidx.core.content.ContextCompat.getColorStateList(views.rootContainer.context, R.color.button_text))
        views.btnStateAction.visibility = View.VISIBLE
        views.btnStateAction.text = views.string(R.string.done)
        views.btnStateAction.setOnClickListener { dispatch(UiAction.ReturnToStandby(state.attemptId)) }
        views.btnStartCall.visibility = View.VISIBLE
        views.btnStartCall.text = views.string(R.string.call_again)
        views.btnStartCall.setOnClickListener { dispatch(UiAction.CallAgain(state.attemptId)) }
    }
}
