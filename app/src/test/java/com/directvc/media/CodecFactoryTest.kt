package com.directvc.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.VideoCodecInfo

class CodecFactoryTest {

    @Test
    fun testSupportedCodecsExcludeSoftwareCodecs() {
        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null)
        val supportedEncoders = encoderFactory.supportedCodecs

        // Must support H265 and H264
        val names = supportedEncoders.map { it.name.uppercase() }
        assertTrue(names.contains("H265"))
        assertTrue(names.contains("H264"))

        // Must strictly exclude VP8, VP9, AV1
        assertFalse(names.contains("VP8"))
        assertFalse(names.contains("VP9"))
        assertFalse(names.contains("AV1"))

        val decoderFactory = CustomHardwareVideoDecoderFactory(null, null)
        val supportedDecoders = decoderFactory.supportedCodecs
        val decNames = supportedDecoders.map { it.name.uppercase() }
        assertTrue(decNames.contains("H265"))
        assertTrue(decNames.contains("H264"))
        assertFalse(decNames.contains("VP8"))
        assertFalse(decNames.contains("VP9"))
        assertFalse(decNames.contains("AV1"))
    }

    @Test
    fun testRejectsSoftwareCodecRequests() {
        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null)
        assertNull(encoderFactory.createEncoder(VideoCodecInfo(0, "VP8", emptyMap())))
        assertNull(encoderFactory.createEncoder(VideoCodecInfo(0, "VP9", emptyMap())))
        assertNull(encoderFactory.createEncoder(VideoCodecInfo(0, "AV1", emptyMap())))

        val decoderFactory = CustomHardwareVideoDecoderFactory(null, null)
        assertNull(decoderFactory.createDecoder(VideoCodecInfo(0, "VP8", emptyMap())))
        assertNull(decoderFactory.createDecoder(VideoCodecInfo(0, "VP9", emptyMap())))
        assertNull(decoderFactory.createDecoder(VideoCodecInfo(0, "AV1", emptyMap())))
    }

    @Test
    fun testQualcommCodecNameDetection() {
        assertTrue(CodecUtils.isQualcommHardwareEncoder("c2.qti.hevc.encoder", CodecConstants.H265_MIME))
        assertTrue(CodecUtils.isQualcommHardwareDecoder("c2.qti.hevc.decoder", CodecConstants.H265_MIME))
        assertTrue(CodecUtils.isQualcommHardwareEncoder("c2.qti.avc.encoder", CodecConstants.H264_MIME))
        assertTrue(CodecUtils.isQualcommHardwareDecoder("c2.qti.avc.decoder", CodecConstants.H264_MIME))

        // Reject software codecs
        assertFalse(CodecUtils.isQualcommHardwareEncoder("c2.android.hevc.encoder", CodecConstants.H265_MIME))
        assertFalse(CodecUtils.isQualcommHardwareDecoder("omx.google.h264.decoder", CodecConstants.H264_MIME))
    }
}
