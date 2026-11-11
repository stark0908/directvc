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
        // The timer pill keeps the same share of the screen on every phone: sized for a 411dp-wide screen and
        // scaled by the phone's width (e.g. 0.88 on a 360dp S24), around the centre of its timer row.
        val metrics = views.rootContainer.resources.displayMetrics
        val pillScale = (minOf(metrics.widthPixels, metrics.heightPixels) / metrics.density / 411f).coerceIn(0.8f, 1.25f)
        views.callStatusContainer.scaleX = pillScale
        views.callStatusContainer.scaleY = pillScale
        views.callStatusContainer.addOnLayoutChangeListener { pill, _, _, _, _, _, _, _, _ ->
            pill.pivotX = pill.width / 2f
            pill.pivotY = 18 * metrics.density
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
        val generation = ++local.controlsAnimationGeneration
        val motion = views.rootContainer.motionEnabled()
        if (motion) {
            // Fade the top chrome (timer, dots, status) together with the dock below.
            TransitionManager.beginDelayedTransition(views.rootContainer, Fade().setDuration(220L)
                .addTarget(views.llStatusIndicators).addTarget(views.callStatusContainer).addTarget(views.tvCallTimer))
        }
        // Dock and settings: a plain opacity fade (a framework Fade transition clipped the dock's top half mid-fade).
        listOf(views.controlsLayout, views.btnServerSettings).forEach { view ->
            view.animate().cancel()
            when {
                !motion -> { view.alpha = 1f; view.visibility = if (show) View.VISIBLE else View.GONE }
                show -> {
                    if (view.visibility != View.VISIBLE) { view.alpha = 0f; view.visibility = View.VISIBLE }
                    view.animate().alpha(1f).setDuration(220L).start()
                }
                // Hidden only when the fade ends and no newer show/hide or render happened meanwhile.
                else -> view.animate().alpha(0f).setDuration(220L).withEndAction {
                    if (generation == local.controlsAnimationGeneration) { view.visibility = View.GONE; view.alpha = 1f }
                }.start()
            }
        }
        renderInCallChromeVisibility()
    }

    /** Drag the settings sheet down by its handle/header; past 25% of its height or a fast flick closes it. */
    fun bindSettingsSheetSwipe(dismiss: () -> Unit) {
        val sheet = views.settingsModalSheet
        val density = sheet.resources.displayMetrics.density
        var startY = 0f
        var tracker: VelocityTracker? = null
        fun track(event: MotionEvent) = MotionEvent.obtain(event).let {
            it.setLocation(event.rawX, event.rawY); tracker?.addMovement(it); it.recycle()
        }
        sheet.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (event.y > views.settingsSheetHeader.bottom) return@setOnTouchListener false
                    sheet.animate().cancel()
                    startY = event.rawY - sheet.translationY
                    tracker = VelocityTracker.obtain().also { track(event) }
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> tracker?.let {
                    track(event)
                    sheet.translationY = (event.rawY - startY).coerceAtLeast(0f)
                    true
                } ?: false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracker?.let {
                    track(event)
                    it.computeCurrentVelocity(1000)
                    val close = event.actionMasked == MotionEvent.ACTION_UP &&
                        (sheet.translationY > sheet.height * 0.25f || it.yVelocity > 1000 * density)
                    it.recycle(); tracker = null
                    if (close) sheet.animate().translationY(sheet.height.toFloat()).setDuration(200L).withEndAction(dismiss).start()
                    else sheet.animate().translationY(0f).setDuration(200L).start()
                    true
                } ?: false
                else -> false
            }
        }
    }

    fun animateSettingsSheet(show: Boolean) {
        views.settingsModalSheet.animate().cancel()
        TransitionManager.endTransitions(views.rootContainer)
        val animate = views.rootContainer.motionEnabled()
        if (animate) TransitionManager.beginDelayedTransition(views.rootContainer,
            Fade().setDuration(300L).addTarget(views.settingsModalBackdrop))
        views.settingsModalBackdrop.visibility = if (show) View.VISIBLE else View.GONE
        // Closing leaves the sheet where it is (e.g. swiped off-screen) while the backdrop fades; opening sets its start.
        if (show) views.settingsModalSheet.translationY = if (animate) 32 * views.rootContainer.resources.displayMetrics.density else 0f
        if (show && animate) views.settingsModalSheet.animate().translationY(0f).setDuration(300L).start()
    }

    fun renderInCallChromeVisibility() {
        val state = currentUiState as? UiState.InCall
        val metadataVisible = state != null && !state.isInPictureInPicture && local.areInCallControlsVisible
        val metadataVisibility = if (metadataVisible) View.VISIBLE else View.GONE
        views.llStatusIndicators.visibility = metadataVisibility
        views.tvCallTimer.visibility = metadataVisibility
        // The gap before the mute icon only separates it from the timer; alone, it would push the icon off-centre.
        (views.ivRemoteMuteIndicator.layoutParams as ViewGroup.MarginLayoutParams).let {
            val gap = if (metadataVisible) (8 * views.rootContainer.resources.displayMetrics.density).toInt() else 0
            if (it.marginStart != gap) { it.marginStart = gap; views.ivRemoteMuteIndicator.layoutParams = it }
        }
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
        margins.marginStart = 0
        margins.marginEnd = 0
        // 6dp centres the 36dp pill on the 48dp dots/settings row at the safe-area top.
        margins.topMargin = ((if (state?.isInPictureInPicture == true) 4 else 6) * density).toInt()
        views.callStatusContainer.layoutParams = margins
        // Content-sized pill: timer (+ mute icon) on one row, messages below. With controls hidden and only the
        // mute icon left, show the bare icon with no pill.
        val hasMessages = state != null && (state.isReconnecting || state.mediaRestrictions.isNotEmpty() || state.isScreenSharing)
        if (state == null || metadataVisible || hasMessages) {
            views.callStatusContainer.setBackgroundResource(R.drawable.bg_call_status)
            views.callStatusContainer.setPadding((14 * density).toInt(), 0, (14 * density).toInt(), if (hasMessages) (8 * density).toInt() else 0)
        } else {
            views.callStatusContainer.background = null
            views.callStatusContainer.setPadding(0, 0, 0, 0)
        }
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
                local.previewStartLeft = loc[0] - rootLoc[0] - views.rootContainer.paddingLeft
                local.previewStartTop = loc[1] - rootLoc[1] - views.rootContainer.paddingTop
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
        params.leftMargin = left.coerceIn(-views.localVideoView.width * 4 / 5, (contentWidth - views.localVideoView.width / 5).coerceAtLeast(0))
        params.topMargin = top.coerceIn(0, (contentHeight - views.localVideoView.height).coerceAtLeast(0))
        views.localVideoView.layoutParams = params
    }

    fun snapLocalPreview() {
        if (views.rootContainer.width == 0 || views.localVideoView.width == 0) return
        val density = views.rootContainer.resources.displayMetrics.density
        val x = (views.localVideoView.layoutParams as FrameLayout.LayoutParams).leftMargin
        val y = (views.localVideoView.layoutParams as FrameLayout.LayoutParams).topMargin
        val maxX = (contentWidth - views.localVideoView.width - 16 * density).toInt().coerceAtLeast(0)
        val maxY = localPreviewBottomY()
        val topY = localPreviewTopY()
        if (x <= -views.localVideoView.width / 2) {
            local.previewStashedSide = -1
            setPreviewVerticalAnchor(y, topY, maxY)
            moveLocalPreview(-views.localVideoView.width * 4 / 5, y.coerceIn(topY, maxY))
            return
        }
        if (x > contentWidth - views.localVideoView.width / 2) {
            local.previewStashedSide = 1
            setPreviewVerticalAnchor(y, topY, maxY)
            moveLocalPreview(contentWidth - views.localVideoView.width / 5, y.coerceIn(topY, maxY))
            return
        }
        // Snap to the nearer long edge; stay where dropped vertically unless within 10% of the top/bottom corner.
        val left = (16 * density).toInt()
        val side = if (x - left <= maxX - x) left else maxX
        val clampedY = y.coerceIn(topY, maxY)
        val cornerZone = (maxY - topY) / 10
        local.previewTopAnchored = clampedY - topY <= cornerZone
        local.previewBottomAnchored = !local.previewTopAnchored && maxY - clampedY <= cornerZone
        moveLocalPreview(side, when {
            local.previewTopAnchored -> topY
            local.previewBottomAnchored -> maxY
            else -> clampedY
        })
    }

    fun setPreviewVerticalAnchor(y: Int, topY: Int, bottomY: Int) {
        local.previewBottomAnchored = y - topY >= bottomY - y
        local.previewTopAnchored = !local.previewBottomAnchored
    }

    fun areInCallOverlaysVisible(): Boolean =
        (currentUiState as? UiState.InCall)?.let { !it.isInPictureInPicture && local.areInCallControlsVisible } == true

    // Preview area inside the safe area (root padding = system bars and cutout).
    private val contentWidth get() = views.rootContainer.width - views.rootContainer.paddingLeft - views.rootContainer.paddingRight
    private val contentHeight get() = views.rootContainer.height - views.rootContainer.paddingTop - views.rootContainer.paddingBottom

    /** Safe-area top (the cutout inset is already the margin), or 12dp below the visible top chrome. */
    fun localPreviewTopY(): Int {
        val density = views.rootContainer.resources.displayMetrics.density
        val edge = 0
        // Settings/dots by the intended state: while fading out they are still VISIBLE but already "hidden".
        val topChrome = (if (areInCallOverlaysVisible()) listOf(views.btnServerSettings, views.llStatusIndicators) else emptyList())
            .plus(views.callStatusContainer)
            .filter { it.visibility == View.VISIBLE }
            .maxOfOrNull { if (it.bottom > 0) it.bottom - views.rootContainer.paddingTop else (64 * density).toInt() }
        return if (topChrome == null) edge else maxOf(edge, topChrome + (12 * density).toInt())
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
        return (contentHeight - views.localVideoView.height - bottomClearance).coerceAtLeast(safeTop)
    }

    fun updateAnchoredPreviewPosition() {
        if (views.rootContainer.width == 0) return
        val params = views.localVideoView.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetTop = when {
            local.previewBottomAnchored -> localPreviewBottomY()
            local.previewTopAnchored -> localPreviewTopY()
            // Free on an edge: only move if the chrome now overlaps it.
            else -> params.topMargin.coerceIn(localPreviewTopY(), localPreviewBottomY())
        }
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
        val maxX = (contentWidth - views.localVideoView.width - 16 * density).toInt().coerceAtLeast(0)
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
            params.width = views.rootContainer.resources.getDimensionPixelSize(R.dimen.preview_width)
            params.height = views.rootContainer.resources.getDimensionPixelSize(R.dimen.preview_height)
            params.gravity = Gravity.TOP or Gravity.END
            params.setMargins(0, (84 * density).toInt(), (16 * density).toInt(), 0)
            views.remoteVideoPausedOverlay.setPadding(0, 0, 0, 0)
        } else {
            params.width = FrameLayout.LayoutParams.MATCH_PARENT
            params.height = FrameLayout.LayoutParams.MATCH_PARENT
            // Full screen like the video behind it; content stays inside the safe area. TOP|START, not CENTER:
            // centring with unequal negative margins shifts the cover and leaves an untinted strip at the bottom.
            params.gravity = Gravity.TOP or Gravity.START
            val bleed = views.callBleed
            params.setMargins(-bleed.left, -bleed.top, -bleed.right, -bleed.bottom)
            val padding = (32 * density).toInt()
            views.remoteVideoPausedOverlay.setPadding(padding + bleed.left, padding + bleed.top,
                padding + bleed.right, padding + bleed.bottom)
        }
        views.remoteVideoPausedOverlay.layoutParams = params
    }

    private var frozen = false

    /**
     * Camera off / video paused: stop drawing the other person's video so its last frame stays (WebRTC sends black
     * frames once their camera is off) and tint it under the cover. Unfreezing resumes rendering.
     */
    fun freezeRemoteFrame(freeze: Boolean) {
        if (freeze == frozen) return
        frozen = freeze
        if (freeze) {
            (if (local.isLocalVideoExpanded) views.localVideoView else views.remoteVideoView).pauseVideo()
            views.remoteVideoPausedOverlay.setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(
                views.rootContainer.context.getColor(R.color.call_surface), 0x8C))
        } else {
            views.remoteVideoView.disableFpsReduction()
            views.localVideoView.disableFpsReduction()
            views.remoteVideoPausedOverlay.setBackgroundResource(R.color.call_surface)
        }
    }

    fun renderRemoteVideoOverlay(state: UiState.InCall) {
        val message = when {
            state.isRemoteOnHold -> views.string(R.string.call_on_hold)
            state.isRemoteCameraOff -> views.string(R.string.camera_off)
            state.isRemoteVideoPaused -> views.string(R.string.peer_s_video_paused)
            else -> null
        }
        freezeRemoteFrame(message != null && !state.isRemoteOnHold)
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
