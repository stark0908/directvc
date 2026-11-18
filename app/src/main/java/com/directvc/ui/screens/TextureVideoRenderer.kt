package com.directvc.ui.screens

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.ThreadUtils
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch

internal val previewOutline = object : ViewOutlineProvider() {
    override fun getOutline(view: View, outline: Outline) {
        outline.setRoundRect(0, 0, view.width, view.height, 16 * view.resources.displayMetrics.density)
    }
}

/** A video sink that composites within the app window alongside other views. */
class TextureVideoRenderer(context: Context, attrs: AttributeSet) :
    TextureView(context, attrs), TextureView.SurfaceTextureListener, VideoSink {
    private val renderer = EglRenderer("Preview")

    fun init(context: EglBase.Context) {
        renderer.init(context, EglBase.CONFIG_PLAIN, GlRectDrawer())
        outlineProvider = previewOutline
        clipToOutline = true
        surfaceTextureListener = this
        surfaceTexture?.let { onSurfaceTextureAvailable(it, width, height) }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        onSurfaceTextureSizeChanged(surface, width, height)
        renderer.createEglSurface(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (width > 0 && height > 0) renderer.setLayoutAspectRatio(width.toFloat() / height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val released = CountDownLatch(1)
        renderer.releaseEglSurface(released::countDown)
        ThreadUtils.awaitUninterruptibly(released)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onFrame(frame: VideoFrame) = renderer.onFrame(frame)
    fun setMirror(mirror: Boolean) = renderer.setMirror(mirror)
    fun pauseVideo() = renderer.pauseVideo()
    fun disableFpsReduction() = renderer.disableFpsReduction()

    fun release() {
        surfaceTextureListener = null
        renderer.release()
    }
}
