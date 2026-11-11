package com.directvc.ui.screens

import android.animation.*
import android.os.Handler
import android.view.*
import android.provider.Settings
import android.transition.Fade
import android.transition.TransitionManager
import android.widget.FrameLayout
import com.directvc.R
import com.directvc.ui.*
import com.directvc.app.UiLocalState

/** Preview gestures, chrome and animations live and end with the views. */
class CallChromeRenderer(
    private val views: ScreenViews,
    private val local: UiLocalState,
    private val mainHandler: Handler,
    private val dispatch: (UiAction) -> Unit
) {
    private var model = ScreenModel(UiState.Pairing.EnterAddress)
    internal fun bind(model: ScreenModel) { this.model = model }

    private val currentUiState get() = model.state
    init {
        views.callStatusContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (currentUiState is UiState.InCall) updateAnchoredPreviewPosition()
        }
    }

    private var controlsAutoHideRunnable: Runnable? = null

    fun detach(cancelTransition: Boolean = true) {
        cancelControlsAutoHide()
        views.localVideoView.animate().cancel()
        views.localVideoView.translationY = 0f
        views.controlsLayout.animate().cancel()
        views.btnServerSettings.animate().cancel()
        views.settingsModalSheet.animate().cancel()
        views.settingsModalSheet.translationY = 0f
        if (cancelTransition) TransitionManager.endTransitions(views.rootContainer)
    }

    fun scheduleControlsAutoHide() {
        cancelControlsAutoHide()
        controlsAutoHideRunnable = Runnable {
            if (currentUiState is UiState.InCall) {
                local.areInCallControlsVisible = false
                animateControlsDock(show = false)
            }
        }
        mainHandler.postDelayed(controlsAutoHideRunnable!!, 5000L)
    }

    fun cancelControlsAutoHide() {
        controlsAutoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        controlsAutoHideRunnable = null
    }

    fun toggleInCallControls() {
        if (currentUiState !is UiState.InCall) return
        local.areInCallControlsVisible = !local.areInCallControlsVisible
        animateControlsDock(local.areInCallControlsVisible)
        if (local.areInCallControlsVisible) scheduleControlsAutoHide() else cancelControlsAutoHide()
    }

    fun animateControlsDock(show: Boolean) {
        TransitionManager.endTransitions(views.rootContainer)
        views.controlsLayout.animate().cancel()
        views.btnServerSettings.animate().cancel()
        if (views.rootContainer.motionEnabled()) {
            TransitionManager.beginDelayedTransition(views.rootContainer, Fade().setDuration(220L)
                .addTarget(views.controlsLayout).addTarget(views.btnServerSettings))
        }
        views.controlsLayout.visibility = if (show) View.VISIBLE else View.GONE
        views.btnServerSettings.visibility = if (show) View.VISIBLE else View.GONE
        renderInCallChromeVisibility()
    }

    fun animateSettingsSheet(show: Boolean) {
        views.settingsModalSheet.animate().cancel()
        TransitionManager.endTransitions(views.rootContainer)
        val animate = views.rootContainer.motionEnabled()
        if (animate) TransitionManager.beginDelayedTransition(views.rootContainer,
            Fade().setDuration(300L).addTarget(views.settingsModalBackdrop))
        views.settingsModalBackdrop.visibility = if (show) View.VISIBLE else View.GONE
        views.settingsModalSheet.translationY = if (show && animate) 32 * views.rootContainer.resources.displayMetrics.density else 0f
        if (show && animate) views.settingsModalSheet.animate().translationY(0f).setDuration(300L).start()
    }

    fun renderInCallChromeVisibility() {
        val state = currentUiState as? UiState.InCall
        val metadataVisible = state != null && !state.isInPictureInPicture && local.areInCallControlsVisible
        val metadataVisibility = if (metadataVisible) View.VISIBLE else View.GONE
        views.llStatusIndicators.visibility = metadataVisibility
        views.tvCallTimer.visibility = metadataVisibility
        views.ivRemoteMuteIndicator.visibility = if (state != null && state.isRemoteMicMuted && !state.isInPictureInPicture) {
            View.VISIBLE
        } else {
            View.GONE
        }
        views.callStatusContainer.visibility = if (state != null &&
            (if (state.isInPictureInPicture) state.isReconnecting else metadataVisible || state.isReconnecting ||
                state.mediaRestrictions.isNotEmpty() || state.isScreenSharing || state.isRemoteMicMuted)) View.VISIBLE else View.GONE
        val density = views.rootContainer.resources.displayMetrics.density
        val margins = views.callStatusContainer.layoutParams as FrameLayout.LayoutParams
        margins.marginStart = ((if (state?.isInPictureInPicture == true) 8 else 64) * density).toInt()
        margins.marginEnd = ((if (state?.isInPictureInPicture == true) 8 else 72) * density).toInt()
        margins.topMargin = ((if (state?.isInPictureInPicture == true) 4 else 16) * density).toInt()
        views.callStatusContainer.layoutParams = margins
        renderActiveCallEndButton()
        updateAnchoredPreviewPosition()
    }

    fun renderActiveCallEndButton() {
        val state = currentUiState
        val active = model.canCancelCall
        views.btnCancelOutgoingCall.visibility = if (active) View.VISIBLE else View.GONE
        val attemptId = (state as? UiState.OutgoingCall)?.attemptId ?: model.callAttemptId
        if (active) {
            views.btnCancelOutgoingCall.setOnClickListener { attemptId?.let { dispatch(UiAction.CancelCall(it)) } }
        } else {
            views.btnCancelOutgoingCall.setOnClickListener(null)
            views.btnCancelOutgoingCall.isClickable = false
        }
        views.btnCancelOutgoingCall.contentDescription = views.string(R.string.end_call)
    }

    fun handleLocalPreviewTouch(view: View, event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(views.rootContainer.context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                views.localVideoView.animate().cancel()
                views.localVideoView.translationY = 0f
                local.previewDragStartX = event.rawX
                local.previewDragStartY = event.rawY
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val rootLoc = IntArray(2)
                views.rootContainer.getLocationOnScreen(rootLoc)
                local.previewStartLeft = loc[0] - rootLoc[0]
                local.previewStartTop = loc[1] - rootLoc[1]
                local.previewDidDrag = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - local.previewDragStartX).toInt()
                val dy = (event.rawY - local.previewDragStartY).toInt()
                if (local.previewDidDrag || kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) {
                    local.previewDidDrag = true
                    local.previewStashedSide = 0
                    local.previewTopAnchored = false
                    local.previewBottomAnchored = false
                    moveLocalPreview(local.previewStartLeft + dx, local.previewStartTop + dy)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (local.previewDidDrag) snapLocalPreview() else if (local.previewStashedSide != 0) restoreLocalPreview() else view.performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return false
    }

    fun moveLocalPreview(left: Int, top: Int) {
        val params = views.localVideoView.layoutParams as? FrameLayout.LayoutParams ?: return
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.leftMargin = left.coerceIn(-views.localVideoView.width * 4 / 5, (views.rootContainer.width - views.localVideoView.width / 5).coerceAtLeast(0))
        params.topMargin = top.coerceIn(0, (views.rootContainer.height - views.localVideoView.height).coerceAtLeast(0))
        views.localVideoView.layoutParams = params
    }

    fun snapLocalPreview() {
        if (views.rootContainer.width == 0 || views.localVideoView.width == 0) return
        val density = views.rootContainer.resources.displayMetrics.density
        val x = (views.localVideoView.layoutParams as FrameLayout.LayoutParams).leftMargin
        val y = (views.localVideoView.layoutParams as FrameLayout.LayoutParams).topMargin
        val maxX = (views.rootContainer.width - views.localVideoView.width - 16 * density).toInt().coerceAtLeast(0)
        val maxY = localPreviewBottomY()
        val topY = localPreviewTopY()
        if (x <= -views.localVideoView.width / 2) {
            local.previewStashedSide = -1
            setPreviewVerticalAnchor(y, topY, maxY)
            moveLocalPreview(-views.localVideoView.width * 4 / 5, y.coerceIn(topY, maxY))
            return
        }
        if (x > views.rootContainer.width - views.localVideoView.width / 2) {
            local.previewStashedSide = 1
            setPreviewVerticalAnchor(y, topY, maxY)
            moveLocalPreview(views.rootContainer.width - views.localVideoView.width / 5, y.coerceIn(topY, maxY))
            return
        }
        val left = (16 * density).toInt()
        val corners = listOf(left to topY, maxX to topY, left to maxY, maxX to maxY)
        val nearest = corners.minByOrNull { (cx, cy) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) } ?: return
        local.previewBottomAnchored = nearest.second == maxY
        local.previewTopAnchored = nearest.second == topY && !local.previewBottomAnchored
        moveLocalPreview(nearest.first, nearest.second)
    }

    fun setPreviewVerticalAnchor(y: Int, topY: Int, bottomY: Int) {
        local.previewBottomAnchored = y - topY >= bottomY - y
        local.previewTopAnchored = !local.previewBottomAnchored
    }

    fun areInCallOverlaysVisible(): Boolean =
        (currentUiState as? UiState.InCall)?.let { !it.isInPictureInPicture && local.areInCallControlsVisible } == true

    fun localPreviewTopY(): Int {
        val density = views.rootContainer.resources.displayMetrics.density
        val baseline = ((if (areInCallOverlaysVisible()) 96 else 44) * density).toInt()
        return if (views.callStatusContainer.visibility == View.VISIBLE)
            maxOf(baseline, views.callStatusContainer.bottom + (12 * density).toInt()) else baseline
    }

    fun localPreviewBottomY(): Int {
        if (views.rootContainer.height == 0 || views.localVideoView.height == 0) return 0
        val density = views.rootContainer.resources.displayMetrics.density
        val safeTop = localPreviewTopY()
        val dockVisible = areInCallOverlaysVisible()
        val bottomClearance = if (dockVisible) {
            val dockParams = views.controlsLayout.layoutParams as? FrameLayout.LayoutParams
            val dockHeight = views.controlsLayout.height.takeIf { it > 0 } ?: (50 * density).toInt()
            val dockBottomMargin = dockParams?.bottomMargin ?: (36 * density).toInt()
            dockBottomMargin + dockHeight + (12 * density).toInt()
        } else {
            (16 * density).toInt()
        }
        return (views.rootContainer.height - views.localVideoView.height - bottomClearance).coerceAtLeast(safeTop)
    }

    fun updateAnchoredPreviewPosition() {
        if ((!local.previewTopAnchored && !local.previewBottomAnchored) || views.rootContainer.width == 0) return
        val params = views.localVideoView.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetTop = if (local.previewBottomAnchored) localPreviewBottomY() else localPreviewTopY()
        animateLocalPreviewTop(params.topMargin, targetTop)
    }

    fun animateLocalPreviewTop(currentTop: Int, targetTop: Int) {
        if (currentTop == targetTop) return
        val preview = views.localVideoView
        val visualTop = currentTop + preview.translationY
        preview.animate().cancel()
        preview.layoutParams = (preview.layoutParams as FrameLayout.LayoutParams).apply { topMargin = targetTop }
        preview.offsetTopAndBottom(targetTop - preview.top)
        preview.translationY = if (views.rootContainer.motionEnabled()) visualTop - targetTop else 0f
        if (views.rootContainer.motionEnabled()) preview.animate().translationY(0f).setDuration(220L).start()
    }

    fun restoreLocalPreview() {
        val density = views.rootContainer.resources.displayMetrics.density
        val maxX = (views.rootContainer.width - views.localVideoView.width - 16 * density).toInt().coerceAtLeast(0)
        moveLocalPreview(if (local.previewStashedSide < 0) (16 * density).toInt() else maxX, localPreviewTopY())
        local.previewStashedSide = 0
        local.previewTopAnchored = true
        local.previewBottomAnchored = false
    }

    fun toggleVideoFocus() {
        val state = currentUiState as? UiState.InCall ?: return
        if (!state.isVideo || state.isCameraOff) return
        local.isLocalVideoExpanded = !local.isLocalVideoExpanded
        applyVideoFocusLayout()
    }

    fun applyVideoFocusLayout() {
        // Keep both SurfaceView surfaces at their original sizes and stack order.
        // Resizing SurfaceViewRenderer while also changing media-overlay z-order can
        // leave stale/black compositor regions on some devices. Swap which track each
        // fixed surface renders instead.
        if (views.remoteVideoPausedOverlay.visibility == View.VISIBLE) {
            applyRemoteOverlayLayout(local.isLocalVideoExpanded)
            views.remoteVideoPausedOverlay.bringToFront()
        }
        views.llStatusIndicators.bringToFront()
        views.callStatusContainer.bringToFront()
        views.controlsLayout.bringToFront()
        views.btnServerSettings.bringToFront()
    }

    fun applyRemoteOverlayLayout(isMini: Boolean) {
        val params = views.remoteVideoPausedOverlay.layoutParams as FrameLayout.LayoutParams
        val density = views.rootContainer.resources.displayMetrics.density
        if (isMini) {
            params.width = (110 * density).toInt()
            params.height = (165 * density).toInt()
            params.gravity = Gravity.TOP or Gravity.END
            params.setMargins(0, (84 * density).toInt(), (16 * density).toInt(), 0)
            views.remoteVideoPausedOverlay.setPadding(0, 0, 0, 0)
        } else {
            params.width = FrameLayout.LayoutParams.MATCH_PARENT
            params.height = FrameLayout.LayoutParams.MATCH_PARENT
            params.gravity = Gravity.CENTER
            params.setMargins(0, 0, 0, 0)
            val padding = (32 * density).toInt()
            views.remoteVideoPausedOverlay.setPadding(padding, padding, padding, padding)
        }
        views.remoteVideoPausedOverlay.layoutParams = params
    }

    fun renderRemoteVideoOverlay(state: UiState.InCall) {
        val message = when {
            state.isRemoteOnHold -> views.string(R.string.call_on_hold)
            state.isRemoteCameraOff -> views.string(R.string.camera_off)
            state.isRemoteVideoPaused -> views.string(R.string.peer_s_video_paused)
            else -> null
        }
        if (message == null) {
            views.remoteVideoPausedOverlay.visibility = View.GONE
            views.tvRemotePausedTitle.visibility = View.GONE
            views.tvRemotePausedSubtext.visibility = View.GONE
            return
        }

        views.remoteVideoPausedOverlay.visibility = View.VISIBLE
        val pip = state.isInPictureInPicture
        val density = views.rootContainer.resources.displayMetrics.density
        (views.tvPausedAvatarInitial.parent as View).layoutParams =
            (views.tvPausedAvatarInitial.parent as View).layoutParams.apply {
                width = ((if (pip) 64 else 104) * density).toInt(); height = width
            }
        views.tvRemotePausedTitle.setTextAppearance(if (pip) com.directvc.R.style.TextAppearance_DirectVC_Caption
            else com.directvc.R.style.TextAppearance_DirectVC_Title)
        views.tvRemotePausedTitle.setTextColor(views.rootContainer.context.getColor(com.directvc.R.color.on_color))
        (views.tvRemotePausedTitle.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
            topMargin = ((if (pip) 8 else 16) * density).toInt()
            views.tvRemotePausedTitle.layoutParams = this
        }
        views.tvRemotePausedTitle.text = message
        views.tvRemotePausedTitle.visibility = View.VISIBLE
        views.tvRemotePausedSubtext.visibility = View.GONE
        applyRemoteOverlayLayout(local.isLocalVideoExpanded)
        if (pip) {
            val padding = (8 * density).toInt()
            views.remoteVideoPausedOverlay.setPadding(padding, padding, padding, padding)
        }
    }

}

internal fun View.motionEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled() &&
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
