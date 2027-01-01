package com.directvc.ui.screens

import android.animation.*
import android.os.Handler
import android.view.*
import android.provider.Settings
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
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

    /** The views are going away: everything that moves ends where it was heading. */
    fun detach() {
        endCallMotion()
        if (local.settingsOpen) { sheetSpring.rest(); moveSheet(0f) } else if (sheetSpring.isRunning) hideSheet()
        views.waitingLayout.animate().cancel()
        views.waitingLayout.translationX = 0f
        TransitionManager.endTransitions(views.settingsModalSheet.parent as ViewGroup)
        TransitionManager.endTransitions(views.rootContainer)
    }

    fun endCallMotion() {
        cancelControlsAutoHide()
        restPreview()
        views.controlsLayout.animate().cancel()
        views.btnServerSettings.animate().cancel()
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

    private val sheetSpring = Spring(::moveSheet)

    /** The dimming behind the sheet follows its position, whether a finger or the spring moves it. */
    private fun moveSheet(position: Float) {
        val sheet = views.settingsModalSheet
        val y = position.coerceAtLeast(0f) // an upward flick never lifts it off the bottom edge
        sheet.translationY = y
        val shown = if (sheet.height == 0) 1f else 1f - (y / sheet.height).coerceIn(0f, 1f)
        views.settingsModalBackdrop.background?.mutate()?.alpha = (255 * shown).toInt()
    }

    /** Drag the settings sheet down by its handle/header; past 25% of its height or a fast flick closes it. */
    fun bindSettingsSheetSwipe(dismiss: () -> Unit) {
        val sheet = views.settingsModalSheet
        val density = sheet.resources.displayMetrics.density
        var startY = 0f
        var tracker: VelocityTracker? = null
        sheet.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!local.settingsOpen || event.y > views.settingsSheetHeader.bottom) return@setOnTouchListener false
                    sheetSpring.rest()
                    startY = event.rawY - sheet.translationY
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addRaw(event) }
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> tracker?.let {
                    it.addRaw(event)
                    moveSheet((event.rawY - startY).coerceAtLeast(0f))
                    true
                } ?: false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracker?.let {
                    it.addRaw(event)
                    it.computeCurrentVelocity(1000)
                    val speed = it.yVelocity
                    it.recycle(); tracker = null
                    val close = event.actionMasked == MotionEvent.ACTION_UP &&
                        (sheet.translationY > sheet.height * 0.25f || speed > 1000 * density)
                    settleSheet(open = !close && local.settingsOpen, speed)
                    if (close) dismiss()
                    true
                } ?: false
                else -> false
            }
        }
    }

    private fun settleSheet(open: Boolean, velocity: Float = sheetSpring.velocity) {
        val sheet = views.settingsModalSheet
        val target = if (open) 0f else sheet.height.toFloat()
        val end = { if (!open) hideSheet() }
        views.settingsModalBackdrop.isClosing = !open
        if (views.rootContainer.motionEnabled()) sheetSpring.start(sheet.translationY, target, velocity, onEnd = end)
        else { sheetSpring.rest(); moveSheet(target); end() }
    }

    private fun hideSheet() {
        sheetSpring.rest()
        views.settingsModalBackdrop.visibility = View.GONE
        views.settingsModalBackdrop.isClosing = false
        moveSheet(0f)
    }

    fun animateSettingsSheet(show: Boolean) {
        val backdrop = views.settingsModalBackdrop
        if (!show) {
            if (!backdrop.isLaidOut) hideSheet() else settleSheet(open = false)
            return
        }
        if (backdrop.visibility == View.VISIBLE) return settleSheet(open = true) // it was still closing
        backdrop.isClosing = false
        backdrop.visibility = View.VISIBLE
        moveSheet(0f)
        if (!views.rootContainer.motionEnabled()) return
        // Its height is known only after layout. Until then nothing is drawn.
        androidx.core.view.OneShotPreDrawListener.add(views.settingsModalSheet) {
            if (!local.settingsOpen) return@add
            moveSheet(views.settingsModalSheet.height.toFloat())
            settleSheet(open = true)
        }
    }

    /** Opens or closes the video quality choices; the sheet grows with them. */
    fun showQualityChoices(show: Boolean) {
        val scene = views.settingsModalSheet.parent as ViewGroup
        TransitionManager.endTransitions(scene)
        if (views.rootContainer.motionEnabled()) TransitionManager.beginDelayedTransition(scene, TransitionSet()
            .addTransition(ChangeBounds()).addTransition(Fade()).setDuration(if (show) 200L else 150L).setInterpolator(SOFT_LANDING))
        views.drawerSheetVideoQuality.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** One person's screen comes in from the right, and the list comes back from the left. */
    fun slideScreenIn(fromRight: Boolean) {
        val screen = views.waitingLayout
        screen.animate().cancel()
        screen.translationX = (if (fromRight) 24 else -24) * screen.resources.displayMetrics.density
        screen.animate().translationX(0f).setDuration(220L).setInterpolator(SOFT_LANDING).start()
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

    private val previewX = Spring { views.localPreview.translationX = it }
    private val previewY = Spring { views.localPreview.translationY = it }
    private var previewTracker: VelocityTracker? = null

    fun restPreview() {
        previewX.rest()
        previewY.rest()
        views.localPreview.translationX = 0f
        views.localPreview.translationY = 0f
    }

    /** The preview's margins are its place; the springs take it there from where it is seen now. */
    private fun settlePreview(vx: Float = previewX.velocity, vy: Float = previewY.velocity, damping: Float = 1f) {
        if (!views.rootContainer.motionEnabled()) return restPreview()
        previewX.start(views.localPreview.translationX, 0f, vx, damping)
        previewY.start(views.localPreview.translationY, 0f, vy, damping)
    }

    fun handleLocalPreviewTouch(view: View, event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(views.rootContainer.context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A touch catches it mid-way, where it is seen.
                previewX.stop()
                previewY.stop()
                previewTracker?.recycle()
                previewTracker = VelocityTracker.obtain().also { it.addRaw(event) }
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
                previewTracker?.addRaw(event)
                val dx = (event.rawX - local.previewDragStartX).toInt()
                val dy = (event.rawY - local.previewDragStartY).toInt()
                if (local.previewDidDrag || kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) {
                    if (!local.previewDidDrag) restPreview()
                    local.previewDidDrag = true
                    local.previewStashedSide = 0
                    local.previewTopAnchored = false
                    local.previewBottomAnchored = false
                    moveLocalPreview(local.previewStartLeft + dx, local.previewStartTop + dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tracker = previewTracker?.apply { addRaw(event); computeCurrentVelocity(1000) }
                previewTracker = null
                val lifted = event.actionMasked == MotionEvent.ACTION_UP
                when {
                    local.previewDidDrag -> if (lifted && tracker != null) snapLocalPreview(tracker.xVelocity, tracker.yVelocity)
                        else snapLocalPreview()
                    lifted && local.previewStashedSide != 0 -> restoreLocalPreview()
                    else -> {
                        settlePreview()
                        if (lifted) view.performClick()
                    }
                }
                tracker?.recycle()
                return true
            }
        }
        return false
    }

    fun moveLocalPreview(left: Int, top: Int) {
        val params = views.localPreview.layoutParams as? FrameLayout.LayoutParams ?: return
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.leftMargin = left.coerceIn(-views.localPreview.width * 4 / 5, (contentWidth - views.localPreview.width / 5).coerceAtLeast(0))
        params.topMargin = top.coerceIn(0, (contentHeight - views.localPreview.height).coerceAtLeast(0))
        views.localPreview.layoutParams = params
    }

    /** Gives the preview a new place and lets it glide there. */
    private fun glideLocalPreview(left: Int, top: Int, vx: Float = 0f, vy: Float = 0f) {
        val preview = views.localPreview
        val before = preview.layoutParams as FrameLayout.LayoutParams
        val x = before.leftMargin + preview.translationX
        val y = before.topMargin + preview.translationY
        moveLocalPreview(left, top)
        val after = preview.layoutParams as FrameLayout.LayoutParams
        preview.translationX = x - after.leftMargin
        preview.translationY = y - after.topMargin
        // Only a throw may overshoot a little.
        val flick = kotlin.math.hypot(vx, vy) > 1000 * preview.resources.displayMetrics.density
        settlePreview(vx, vy, if (flick) 0.8f else 1f)
    }

    fun snapLocalPreview(vx: Float = 0f, vy: Float = 0f) {
        if (views.rootContainer.width == 0 || views.localPreview.width == 0) return
        val density = views.rootContainer.resources.displayMetrics.density
        val x = (views.localPreview.layoutParams as FrameLayout.LayoutParams).leftMargin
        val y = (views.localPreview.layoutParams as FrameLayout.LayoutParams).topMargin
        val maxX = (contentWidth - views.localPreview.width - 16 * density).toInt().coerceAtLeast(0)
        val maxY = localPreviewBottomY()
        val topY = localPreviewTopY()
        if (x <= -views.localPreview.width / 2) {
            local.previewStashedSide = -1
            setPreviewVerticalAnchor(y, topY, maxY)
            glideLocalPreview(-views.localPreview.width * 4 / 5, y.coerceIn(topY, maxY), vx, vy)
            return
        }
        if (x > contentWidth - views.localPreview.width / 2) {
            local.previewStashedSide = 1
            setPreviewVerticalAnchor(y, topY, maxY)
            glideLocalPreview(contentWidth - views.localPreview.width / 5, y.coerceIn(topY, maxY), vx, vy)
            return
        }
        // Snap to the long edge it is heading for; stay there vertically unless within 10% of the top/bottom corner.
        val left = (16 * density).toInt()
        val headingX = x + vx * THROW_SECONDS
        val side = if (headingX - left <= maxX - headingX) left else maxX
        val clampedY = (y + vy * THROW_SECONDS).toInt().coerceIn(topY, maxY)
        val cornerZone = (maxY - topY) / 10
        local.previewTopAnchored = clampedY - topY <= cornerZone
        local.previewBottomAnchored = !local.previewTopAnchored && maxY - clampedY <= cornerZone
        glideLocalPreview(side, when {
            local.previewTopAnchored -> topY
            local.previewBottomAnchored -> maxY
            else -> clampedY
        }, vx, vy)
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
        if (views.rootContainer.height == 0 || views.localPreview.height == 0) return 0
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
        return (contentHeight - views.localPreview.height - bottomClearance).coerceAtLeast(safeTop)
    }

    fun updateAnchoredPreviewPosition() {
        if (views.rootContainer.width == 0) return
        val params = views.localPreview.layoutParams as? FrameLayout.LayoutParams ?: return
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
        val preview = views.localPreview
        val visualTop = currentTop + preview.translationY
        preview.layoutParams = (preview.layoutParams as FrameLayout.LayoutParams).apply { topMargin = targetTop }
        preview.offsetTopAndBottom(targetTop - preview.top)
        preview.translationY = visualTop - targetTop
        settlePreview()
    }

    fun restoreLocalPreview() {
        val density = views.rootContainer.resources.displayMetrics.density
        val maxX = (contentWidth - views.localPreview.width - 16 * density).toInt().coerceAtLeast(0)
        glideLocalPreview(if (local.previewStashedSide < 0) (16 * density).toInt() else maxX, localPreviewTopY())
        local.previewStashedSide = 0
        local.previewTopAnchored = true
        local.previewBottomAnchored = false
    }

    fun toggleVideoFocus() {
        val state = currentUiState as? UiState.InCall ?: return
        if (!state.isVideo || state.isCameraOff) return
        local.isLocalVideoExpanded = !local.isLocalVideoExpanded
        applyVideoFocusLayout()
        renderRemoteVideoOverlay(state)
    }

    fun applyVideoFocusLayout() {
        // Keep both views in place and swap which track feeds each one.
        if (views.remoteVideoPausedOverlay.visibility == View.VISIBLE) {
            applyRemoteOverlayLayout(local.isLocalVideoExpanded)
        }
        views.llStatusIndicators.bringToFront()
        views.callStatusContainer.bringToFront()
        views.controlsLayout.bringToFront()
        views.btnServerSettings.bringToFront()
    }

    fun applyRemoteOverlayLayout(isMini: Boolean) {
        val overlay = views.remoteVideoPausedOverlay
        val parent = if (isMini) views.localPreview else views.rootContainer
        if (overlay.parent !== parent) {
            (overlay.parent as ViewGroup).removeView(overlay)
            if (isMini) parent.addView(overlay)
            else parent.addView(overlay, parent.indexOfChild(views.remoteVideoView) + 1)
        }
        val params = overlay.layoutParams as FrameLayout.LayoutParams
        val density = views.rootContainer.resources.displayMetrics.density
        params.width = FrameLayout.LayoutParams.MATCH_PARENT
        params.height = FrameLayout.LayoutParams.MATCH_PARENT
        params.gravity = Gravity.TOP or Gravity.START
        if (isMini) {
            params.setMargins(0, 0, 0, 0)
            val padding = (8 * density).toInt()
            overlay.setPadding(padding, padding, padding, padding)
        } else {
            // Cover the full video while keeping the overlay content inside the safe area.
            val bleed = views.callBleed
            params.setMargins(-bleed.left, -bleed.top, -bleed.right, -bleed.bottom)
            val padding = (32 * density).toInt()
            overlay.setPadding(padding + bleed.left, padding + bleed.top,
                padding + bleed.right, padding + bleed.bottom)
        }
        overlay.layoutParams = params
    }

    // True when the remote track is frozen in the preview, false when it is frozen full-screen.
    private var frozenPreview: Boolean? = null

    /**
     * Camera off / video paused: stop drawing the other person's video so its last frame stays (WebRTC sends black
     * frames once their camera is off) and tint it under the cover. Unfreezing resumes rendering.
     */
    fun freezeRemoteFrame(freeze: Boolean) {
        val next = if (freeze) local.isLocalVideoExpanded else null
        if (next == frozenPreview) return
        views.remoteVideoView.disableFpsReduction()
        views.localVideoView.disableFpsReduction()
        if (next == true) views.localVideoView.pauseVideo()
        if (next == false) views.remoteVideoView.pauseVideo()
        if (next != null && frozenPreview == null) {
            views.remoteVideoPausedOverlay.setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(
                views.rootContainer.context.getColor(R.color.call_surface), 0x8C))
        } else {
            // After a swap the new remote renderer previously showed the local camera.
            views.remoteVideoPausedOverlay.setBackgroundResource(R.color.call_surface)
        }
        frozenPreview = next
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
        val compact = state.isInPictureInPicture || local.isLocalVideoExpanded
        val density = views.rootContainer.resources.displayMetrics.density
        (views.tvPausedAvatarInitial.parent as View).layoutParams =
            (views.tvPausedAvatarInitial.parent as View).layoutParams.apply {
                width = ((if (compact) 64 else 104) * density).toInt(); height = width
            }
        views.tvRemotePausedTitle.setTextAppearance(if (compact) com.directvc.R.style.TextAppearance_DirectVC_Caption
            else com.directvc.R.style.TextAppearance_DirectVC_Title)
        views.tvRemotePausedTitle.setTextColor(views.rootContainer.context.getColor(com.directvc.R.color.on_color))
        (views.tvRemotePausedTitle.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
            topMargin = ((if (compact) 8 else 16) * density).toInt()
            views.tvRemotePausedTitle.layoutParams = this
        }
        views.tvRemotePausedTitle.text = message
        views.tvRemotePausedTitle.visibility = View.VISIBLE
        views.tvRemotePausedSubtext.visibility = View.GONE
        applyRemoteOverlayLayout(local.isLocalVideoExpanded)
        if (compact) {
            val padding = (8 * density).toInt()
            views.remoteVideoPausedOverlay.setPadding(padding, padding, padding, padding)
        }
    }

}

/** How far ahead a thrown preview is taken to be heading. */
private const val THROW_SECONDS = 0.15f

/** Screen coordinates: the view itself moves under the finger. */
private fun VelocityTracker.addRaw(event: MotionEvent) = MotionEvent.obtain(event).let {
    it.setLocation(event.rawX, event.rawY)
    addMovement(it)
    it.recycle()
}

internal fun View.motionEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled() &&
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
