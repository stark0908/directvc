package com.directvc.ui.screens

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import com.directvc.media.VideoFit
import org.webrtc.RendererCommon

/** Sizes the large picture: it fills the screen, or is shown whole if filling would hide too much of it. */
class MainVideoFrame(private val views: ScreenViews) : RendererCommon.RendererEvents {
    private var width = 0
    private var height = 0

    init { views.rootContainer.addOnLayoutChangeListener { view, l, t, r, b, oldL, oldT, oldR, oldB ->
        // Not while the layout is still running.
        if (r - l != oldR - oldL || b - t != oldB - oldT) view.post(::apply)
    } }

    override fun onFirstFrameRendered() {}
    override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {
        views.remoteVideoView.post {
            width = if (rotation % 180 == 0) videoWidth else videoHeight
            height = if (rotation % 180 == 0) videoHeight else videoWidth
            apply()
        }
    }

    fun apply() {
        val whole = VideoFit.showWhole(width, height, views.rootContainer.width, views.rootContainer.height)
        views.remoteVideoView.setScalingType(
            if (whole) RendererCommon.ScalingType.SCALE_ASPECT_FIT else RendererCommon.ScalingType.SCALE_ASPECT_FILL)
        val size = if (whole) WRAP_CONTENT else MATCH_PARENT
        val params = views.remoteVideoView.layoutParams as FrameLayout.LayoutParams
        views.rootContainer.isClickable = whole // a tap beside the picture counts as one on it
        if (params.width == size) return
        params.width = size
        params.height = size
        params.gravity = if (whole) Gravity.CENTER else Gravity.NO_GRAVITY
        views.remoteVideoView.layoutParams = params
    }

    /** Same as a tap on the picture. */
    fun onTapBeside(tap: () -> Unit) {
        views.rootContainer.setOnClickListener { if (views.remoteVideoView.visibility == View.VISIBLE) tap() }
        views.rootContainer.isClickable = false
    }
}
