package com.directvc.media

import android.media.MediaCodecInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import org.webrtc.VideoEncoder
import org.webrtc.VideoFrame

class CodecFactoryTest {

    private fun createDescriptor(
        name: String,
        isEncoder: Boolean,
        isHardwareAccelerated: Boolean,
        isSoftwareOnly: Boolean,
        isAlias: Boolean,
        types: List<String>,
        hasSurface: Boolean = true
    ): CodecDescriptor {
        return CodecDescriptor(
            name = name,
            isEncoder = isEncoder,
            isHardwareAccelerated = isHardwareAccelerated,
            isSoftwareOnly = isSoftwareOnly,
            isAlias = isAlias,
            supportedTypes = types,
            supportedColorFormats = { _ ->
                if (hasSurface) intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface, 21) else intArrayOf(21)
            }
        )
    }

    @Test
    fun testCodecSelectionWithHardwareHevcAndAvc() {
        val fakeCodecs = listOf(
            createDescriptor("c2.vendor.hevc.enc", true, true, false, false, listOf(CodecUtils.H265_MIME)),
            createDescriptor("c2.vendor.hevc.dec", false, true, false, false, listOf(CodecUtils.H265_MIME)),
            createDescriptor("c2.vendor.avc.enc", true, true, false, false, listOf(CodecUtils.H264_MIME)),
            createDescriptor("c2.vendor.avc.dec", false, true, false, false, listOf(CodecUtils.H264_MIME))
        )
        val result = CodecUtils.evaluateSupportedCodecs(fakeCodecs)
        assertTrue("Must support H.265 when both enc and dec exist", result.hasH265)
        assertTrue("Must support H.264 when both enc and dec exist", result.hasH264)
        assertEquals("c2.vendor.hevc.enc", result.h265EncoderName)
        assertEquals("c2.vendor.hevc.dec", result.h265DecoderName)

        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null) { result }
        val decoderFactory = CustomHardwareVideoDecoderFactory(null, null) { result }

        // Both factories must return the same list with H265 first
        val encList = encoderFactory.supportedCodecs.map { it.name.uppercase() }
        val decList = decoderFactory.supportedCodecs.map { it.name.uppercase() }
        assertEquals(listOf("H265", "H264"), encList)
        assertEquals(listOf("H265", "H264"), decList)
    }

    @Test
    fun testCodecSelectionWithAvcOnly() {
        val fakeCodecs = listOf(
            createDescriptor("c2.vendor.avc.enc", true, true, false, false, listOf(CodecUtils.H264_MIME)),
            createDescriptor("c2.vendor.avc.dec", false, true, false, false, listOf(CodecUtils.H264_MIME))
        )
        val result = CodecUtils.evaluateSupportedCodecs(fakeCodecs)
        assertFalse("H.265 must not be supported", result.hasH265)
        assertTrue("H.264 must be supported", result.hasH264)

        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null) { result }
        val decoderFactory = CustomHardwareVideoDecoderFactory(null, null) { result }

        val encList = encoderFactory.supportedCodecs.map { it.name.uppercase() }
        val decList = decoderFactory.supportedCodecs.map { it.name.uppercase() }
        assertEquals(listOf("H264"), encList)
        assertEquals(listOf("H264"), decList)
    }

    @Test
    fun testCodecSelectionEncoderWithoutDecoderRejected() {
        val fakeCodecs = listOf(
            createDescriptor("c2.vendor.hevc.enc", true, true, false, false, listOf(CodecUtils.H265_MIME)),
            createDescriptor("c2.vendor.avc.dec", false, true, false, false, listOf(CodecUtils.H264_MIME))
        )
        val result = CodecUtils.evaluateSupportedCodecs(fakeCodecs)
        assertFalse("H.265 must be rejected without decoder", result.hasH265)
        assertFalse("H.264 must be rejected without encoder", result.hasH264)
        assertFalse("No video codec available", result.hasAnyVideoCodec)

        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null) { result }
        assertEquals(0, encoderFactory.supportedCodecs.size)
    }

    @Test
    fun testCodecSelectionNoHardwareCodecsProducesEmptyList() {
        val fakeCodecs = listOf(
            createDescriptor("c2.android.hevc.encoder", true, false, true, false, listOf(CodecUtils.H265_MIME)),
            createDescriptor("c2.android.hevc.decoder", false, false, true, false, listOf(CodecUtils.H265_MIME))
        )
        val result = CodecUtils.evaluateSupportedCodecs(fakeCodecs)
        assertFalse("Software codecs must be rejected", result.hasH265)
        assertFalse("Software codecs must be rejected", result.hasH264)

        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null) { result }
        assertEquals("Audio-only when no hardware video codecs", 0, encoderFactory.supportedCodecs.size)
    }

    @Test
    fun testHardwareCodecWithSwInNameAccepted() {
        val fakeCodecs = listOf(
            createDescriptor("c2.qti.hevc.encoder.sw_assist", true, true, false, false, listOf(CodecUtils.H265_MIME)),
            createDescriptor("c2.qti.hevc.decoder.sw_assist", false, true, false, false, listOf(CodecUtils.H265_MIME))
        )
        val result = CodecUtils.evaluateSupportedCodecs(fakeCodecs)
        assertTrue("Hardware codec with 'sw' in name must be accepted", result.hasH265)
        assertEquals("c2.qti.hevc.encoder.sw_assist", result.h265EncoderName)
    }

    @Test
    fun testEncoderRestartCallsInitEncodeOnceWithSavedSettings() {
        var initEncodeCalls = 0
        val fakeDelegate = object : VideoEncoder {
            override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
                initEncodeCalls++
                return VideoCodecStatus.OK
            }
            override fun release(): VideoCodecStatus = VideoCodecStatus.OK
            override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
                return VideoCodecStatus.ERROR
            }
            override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int): VideoCodecStatus = VideoCodecStatus.OK
            override fun getScalingSettings(): VideoEncoder.ScalingSettings = VideoEncoder.ScalingSettings(28, 42)
            override fun getImplementationName(): String = "FakeHardwareEncoder"
        }

        var newDelegateInitEncodeCalls = 0
        val fakeRecreatedDelegate = object : VideoEncoder {
            override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
                newDelegateInitEncodeCalls++
                return VideoCodecStatus.OK
            }
            override fun release(): VideoCodecStatus = VideoCodecStatus.OK
            override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus = VideoCodecStatus.OK
            override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int): VideoCodecStatus = VideoCodecStatus.OK
            override fun getScalingSettings(): VideoEncoder.ScalingSettings = VideoEncoder.ScalingSettings(28, 42)
            override fun getImplementationName(): String = "FakeRecreatedEncoder"
        }

        var recreatedEncoderProvided = false
        val info = VideoCodecInfo(0, "H265", emptyMap())
        val resilient = CustomHardwareVideoEncoderFactory.ResilientVideoEncoder(
            fakeDelegate,
            info,
            object : CustomHardwareVideoEncoderFactory(null, null) {
                override fun createCustomEncoder(info: VideoCodecInfo): VideoEncoder {
                    recreatedEncoderProvided = true
                    return fakeRecreatedDelegate
                }
            },
            null
        )

        // 1. Initial initEncode
        val settings = VideoEncoder.Settings(1, 1920, 1080, 2500, 30, 1, false, VideoEncoder.Capabilities(false))
        val callback = VideoEncoder.Callback { _, _ -> }
        resilient.initEncode(settings, callback)
        assertEquals(1, initEncodeCalls)

        // 2. Encode error triggers single restart and calls initEncode on recreated encoder
        val fakeBuffer = object : VideoFrame.Buffer {
            override fun getWidth(): Int = 16
            override fun getHeight(): Int = 16
            override fun toI420(): VideoFrame.I420Buffer? = null
            override fun retain() {}
            override fun release() {}
            override fun cropAndScale(cropX: Int, cropY: Int, cropWidth: Int, cropHeight: Int, scaleWidth: Int, scaleHeight: Int): VideoFrame.Buffer = this
        }
        val fakeFrame = VideoFrame(fakeBuffer, 0, 0)
        val status = resilient.encode(fakeFrame, VideoEncoder.EncodeInfo(emptyArray()))
        assertEquals(VideoCodecStatus.OK, status)
        assertTrue("Must request recreated custom encoder", recreatedEncoderProvided)
        assertEquals("Recreated encoder must be initialized with saved settings", 1, newDelegateInitEncodeCalls)
        assertTrue("Resilient encoder must mark reinitialized", resilient.hasReinitialized)
    }

    @Test
    fun testDecoderRestartCallsInitDecodeOnceWithSavedSettings() {
        var initDecodeCalls = 0
        val fakeDelegate = object : VideoDecoder {
            override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus {
                initDecodeCalls++
                return VideoCodecStatus.OK
            }
            override fun release(): VideoCodecStatus = VideoCodecStatus.OK
            override fun decode(frame: EncodedImage, info: VideoDecoder.DecodeInfo?): VideoCodecStatus = VideoCodecStatus.ERROR
            override fun getImplementationName(): String = "FakeHardwareDecoder"
        }

        var newDecoderInitCalls = 0
        val fakeRecreatedDecoder = object : VideoDecoder {
            override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus {
                newDecoderInitCalls++
                return VideoCodecStatus.OK
            }
            override fun release(): VideoCodecStatus = VideoCodecStatus.OK
            override fun decode(frame: EncodedImage, info: VideoDecoder.DecodeInfo?): VideoCodecStatus = VideoCodecStatus.OK
            override fun getImplementationName(): String = "FakeRecreatedDecoder"
        }

        val info = VideoCodecInfo(0, "H265", emptyMap())
        val resilient = CustomHardwareVideoDecoderFactory.ResilientVideoDecoder(
            fakeDelegate,
            info,
            object : CustomHardwareVideoDecoderFactory(null, null) {
                override fun createCustomDecoder(info: VideoCodecInfo): VideoDecoder {
                    return fakeRecreatedDecoder
                }
            },
            null
        )

        val settings = VideoDecoder.Settings(1, 1920, 1080)
        val callback = VideoDecoder.Callback { _, _, _ -> }
        resilient.initDecode(settings, callback)
        assertEquals(1, initDecodeCalls)

        val fakeEncodedImage = EncodedImage.builder().createEncodedImage()
        val status = resilient.decode(fakeEncodedImage, null)
        assertEquals(VideoCodecStatus.OK, status)
        assertEquals(1, newDecoderInitCalls)
        assertTrue(resilient.hasReinitialized)
    }

    @Test
    fun testDecoderReinitializeOnStall() {
        var recreatedDecoderCalls = 0
        var initThread: Thread? = null
        val fakeDecoder = object : VideoDecoder {
            override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus = VideoCodecStatus.OK
            override fun release(): VideoCodecStatus = VideoCodecStatus.OK
            override fun decode(frame: EncodedImage, info: VideoDecoder.DecodeInfo?): VideoCodecStatus = VideoCodecStatus.OK
            override fun getImplementationName(): String = "OriginalDecoder"
        }

        val fakeRecreatedDecoder = object : VideoDecoder {
            override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus {
                recreatedDecoderCalls++
                initThread = Thread.currentThread()
                return VideoCodecStatus.OK
            }
            override fun release(): VideoCodecStatus = VideoCodecStatus.OK
            override fun decode(frame: EncodedImage, info: VideoDecoder.DecodeInfo?): VideoCodecStatus = VideoCodecStatus.OK
            override fun getImplementationName(): String = "ReinitializedDecoder"
        }

        val factory = object : CustomHardwareVideoDecoderFactory(null, null, {
            CodecUtils.SupportedHardwareCodecs(true, true, "h265.enc", "h265.dec", null, null)
        }) {
            override fun createCustomDecoder(info: VideoCodecInfo): VideoDecoder = fakeRecreatedDecoder
        }

        val info = VideoCodecInfo(0, "H265", emptyMap())
        val resilient = factory.createDecoder(info) as CustomHardwareVideoDecoderFactory.ResilientVideoDecoder
        resilient.initDecode(VideoDecoder.Settings(1, 1920, 1080), VideoDecoder.Callback { _, _, _ -> })
        assertEquals(1, recreatedDecoderCalls)

        // Stall recovery (main thread) only requests the restart: WebRTC binds a decoder to its init thread.
        val success = factory.reinitializeDecoder()
        assertTrue("Manual reinitialization must succeed", success)
        assertEquals(1, recreatedDecoderCalls)

        // The next frame, on the decoder thread, performs the restart there.
        val frame = EncodedImage.builder().setBuffer(java.nio.ByteBuffer.allocateDirect(1), null)
            .setFrameType(EncodedImage.FrameType.VideoFrameKey).createEncodedImage()
        val decoderThread = Thread { resilient.decode(frame, VideoDecoder.DecodeInfo(false, 0)) }
        decoderThread.start(); decoderThread.join()
        assertEquals(2, recreatedDecoderCalls)
        assertSame("Restart must run on the decoder thread", decoderThread, initThread)
        assertEquals("ReinitializedDecoder", resilient.implementationName)
    }
}
