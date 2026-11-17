package com.directvc.media

import android.util.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RtpParameters
import org.webrtc.VideoCodecInfo

class VideoQualityTest {

    @Test
    fun testVideoConfigTargets() {
        assertEquals(1280, VideoConfig.CAMERA_WIDTH)
        assertEquals(720, VideoConfig.CAMERA_HEIGHT)
        assertEquals(1280, VideoConfig.CAMERA_WIDTH_720P)
        assertEquals(720, VideoConfig.CAMERA_HEIGHT_720P)
        assertEquals(1920, VideoConfig.CAMERA_WIDTH_1080P)
        assertEquals(1080, VideoConfig.CAMERA_HEIGHT_1080P)
        assertEquals(30, VideoConfig.CAMERA_FPS_TARGET)
        assertEquals(24, VideoConfig.CAMERA_FPS_MIN)

        assertEquals(600_000, VideoConfig.BITRATE_720P_MIN)
        assertEquals(1_500_000, VideoConfig.BITRATE_720P_TARGET)
        assertEquals(2_500_000, VideoConfig.BITRATE_720P_MAX)

        assertEquals(1_500_000, VideoConfig.BITRATE_1080P_MIN)
        assertEquals(3_500_000, VideoConfig.BITRATE_1080P_TARGET)
        assertEquals(6_000_000, VideoConfig.BITRATE_1080P_MAX)

        assertEquals(24, VideoConfig.QP_SCALE_LOW)
        assertEquals(36, VideoConfig.QP_SCALE_HIGH)
        assertEquals(8, VideoConfig.KEYFRAME_INTERVAL_SEC)
        assertEquals(RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION, VideoConfig.CAMERA_DEGRADATION_PREFERENCE)
    }

    @Test
    fun testCameraAutoExposureFpsRangeSelection() {
        // Given various HAL available ranges
        val rangesWith24To30 = listOf(
            FpsRange(15, 15),
            FpsRange(15, 30),
            FpsRange(24, 30),
            FpsRange(30, 30)
        )
        val selected = CameraConfigUtils.selectBestFpsRange(rangesWith24To30)
        assertNotNull(selected)
        assertEquals(24, selected!!.lower)
        assertEquals(30, selected.upper)

        // Given only variable range in millihertz
        val milliHertzRanges = listOf(
            FpsRange(15000, 30000),
            FpsRange(30000, 30000)
        )
        val selectedMilli = CameraConfigUtils.selectBestFpsRange(milliHertzRanges)
        assertNotNull(selectedMilli)
        assertEquals(15000, selectedMilli!!.lower)
        assertEquals(30000, selectedMilli.upper)
    }

    @Test
    fun testHardwareCodecPrioritizationAndSoftwareExclusion() {
        val encoderFactory = CustomHardwareVideoEncoderFactory(null, null) {
            CodecUtils.SupportedHardwareCodecs(true, true, "c2.qti.hevc.encoder", "c2.qti.hevc.decoder", "c2.qti.avc.encoder", "c2.qti.avc.decoder")
        }
        val supportedCodecs = encoderFactory.supportedCodecs

        // H.265 must be first
        assertTrue(supportedCodecs.isNotEmpty())
        assertEquals(CodecConstants.CODEC_NAME_H265, supportedCodecs[0].name)

        // H.264 must be present as fallback
        val hasH264 = supportedCodecs.any { it.name == CodecConstants.CODEC_NAME_H264 }
        assertTrue(hasH264)

        // Software codecs (VP8, VP9, AV1) must not be supported
        for (codec in supportedCodecs) {
            assertFalse("Software VP8 disallowed", codec.name.equals("VP8", ignoreCase = true))
            assertFalse("Software VP9 disallowed", codec.name.equals("VP9", ignoreCase = true))
            assertFalse("Software AV1 disallowed", codec.name.equals("AV1", ignoreCase = true))
        }

        // Software codecs must return null when requested
        val vp8Encoder = encoderFactory.createEncoder(VideoCodecInfo(0, "VP8", emptyMap()))
        assertEquals(null, vp8Encoder)
        val vp9Encoder = encoderFactory.createEncoder(VideoCodecInfo(0, "VP9", emptyMap()))
        assertEquals(null, vp9Encoder)
    }
}
