package com.directvc.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.webrtc.VideoFrame
import org.webrtc.VideoProcessor

class CameraFloorProcessorTest {
    private class Buffer(private val width: Int, private val height: Int) : VideoFrame.Buffer {
        var output: Buffer? = null
        var releases = 0

        override fun getWidth() = width
        override fun getHeight() = height
        override fun retain() = Unit
        override fun release() { releases++ }
        override fun toI420(): VideoFrame.I420Buffer = error("No color conversion needed")
        override fun cropAndScale(x: Int, y: Int, cropWidth: Int, cropHeight: Int, scaleWidth: Int, scaleHeight: Int): VideoFrame.Buffer =
            Buffer(scaleWidth, scaleHeight).also { output = it }
    }

    @Test fun replacesTheNativeApproximationBeforeSendingTheFrame() {
        val processor = CameraFloorProcessor(256, 144)
        for ((width, height, rotation) in listOf(Triple(1280, 720, 90), Triple(1080, 1920, 0))) {
            val input = Buffer(width, height)
            val frame = VideoFrame(input, rotation, 10L)
            val portrait = width < height
            val approximation = VideoProcessor.FrameAdaptationParameters(
                0, 0, width, height, if (portrait) 132 else 240, if (portrait) 240 else 132, 50L, false
            )
            var framesSent = 0
            processor.setSink { output ->
                framesSent++
                assertEquals(if (portrait) 144 else 256, output.buffer.width)
                assertEquals(if (portrait) 256 else 144, output.buffer.height)
                assertEquals(rotation, output.rotation)
                assertEquals(50L, output.timestampNs)
            }
            processor.onFrameCaptured(frame, approximation)
            assertEquals(1, framesSent)
            assertEquals(1, input.output?.releases)
            assertEquals(0, input.releases)
        }
    }

    @Test fun honorsWebrtcFrameDropsForThe15FpsFloor() {
        val input = Buffer(1280, 720)
        val processor = CameraFloorProcessor(256, 144)
        processor.setSink { error("WebRTC dropped this frame") }
        processor.onFrameCaptured(VideoFrame(input, 0, 10L),
            VideoProcessor.FrameAdaptationParameters(0, 0, 0, 0, 0, 0, 10L, true))
        assertNull(input.output)
    }
}
