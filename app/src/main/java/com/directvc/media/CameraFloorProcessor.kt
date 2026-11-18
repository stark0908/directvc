package com.directvc.media

import org.webrtc.VideoFrame
import org.webrtc.VideoProcessor
import org.webrtc.VideoSink

/** Enforces the floor size while keeping WebRTC's frame drops and adapted timestamps. */
internal class CameraFloorProcessor(width: Int, height: Int) : VideoProcessor {
    private val shortEdge = minOf(width, height)
    private val longEdge = maxOf(width, height)
    private var sink: VideoSink? = null

    override fun setSink(sink: VideoSink?) { this.sink = sink }
    override fun onCapturerStarted(success: Boolean) = Unit
    override fun onCapturerStopped() = Unit

    override fun onFrameCaptured(frame: VideoFrame) = forward(frame, frame.timestampNs)

    override fun onFrameCaptured(frame: VideoFrame, parameters: VideoProcessor.FrameAdaptationParameters) {
        if (!parameters.drop) forward(frame, parameters.timestampNs)
    }

    private fun forward(frame: VideoFrame, timestampNs: Long) {
        val downstream = sink ?: return
        val buffer = frame.buffer
        val landscape = buffer.width >= buffer.height
        val width = if (landscape) longEdge else shortEdge
        val height = if (landscape) shortEdge else longEdge
        val cropWidth = minOf(buffer.width, (buffer.height.toLong() * width / height).toInt()).coerceAtLeast(1)
        val cropHeight = minOf(buffer.height, (buffer.width.toLong() * height / width).toInt()).coerceAtLeast(1)
        val sizedBuffer = buffer.cropAndScale(
            (buffer.width - cropWidth) / 2, (buffer.height - cropHeight) / 2,
            cropWidth, cropHeight, width, height
        )
        val sizedFrame = VideoFrame(sizedBuffer, frame.rotation, timestampNs)
        try {
            downstream.onFrame(sizedFrame)
        } finally {
            sizedFrame.release()
        }
    }
}
