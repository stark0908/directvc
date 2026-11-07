package com.directvc.media

import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame

class CustomHardwareVideoEncoderFactory(
    private val eglContext: EglBase.Context?,
    private val codecErrorHandler: CodecErrorHandler? = null
) : VideoEncoderFactory {

    private val hardwareDelegate = HardwareVideoEncoderFactory(
        eglContext,
        /* enableIntelVp8 = */ false,
        /* enableH264HighProfile = */ true
    )

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        // Section 4.2 & 4.3: H.265 prioritized. H.264 fallback retained solely if H.265 fails.
        // Software codecs (VP8, VP9, AV1) are strictly excluded.
        val supported = mutableListOf<VideoCodecInfo>()

        // H.265 / HEVC hardware prioritized
        supported.add(VideoCodecInfo(0, CodecConstants.CODEC_NAME_H265, emptyMap()))

        // Hardware H.264 fallback
        val h264Params = mapOf(
            "profile-level-id" to "42e01f",
            "level-asymmetry-allowed" to "1",
            "packetization-mode" to "1"
        )
        supported.add(VideoCodecInfo(0, CodecConstants.CODEC_NAME_H264, h264Params))

        return supported.toTypedArray()
    }

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        val name = info.name.uppercase()
        // Strictly prohibit software codecs
        if (name != CodecConstants.CODEC_NAME_H265 &&
            name != CodecConstants.CODEC_NAME_HEVC &&
            name != CodecConstants.CODEC_NAME_H264) {
            return null
        }

        // Delegate to hardware encoder with custom DirectVC MediaCodec configuration
        // (KEY_PRIORITY = 0, intra-refresh)
        val mimeTypeName = if (name.contains("H265") || name.contains("HEVC")) "H265" else "H264"
        val customEncoder = try {
            val codecName = if (mimeTypeName == "H265") CodecConstants.QTI_HEVC_ENCODER else CodecConstants.QTI_AVC_ENCODER
            org.webrtc.DirectVcMediaCodecCustomizer.createEncoder(codecName, mimeTypeName, info.params, eglContext)
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("VideoEncoderFactory", t.javaClass.simpleName)
            null
        }

        val encoder = customEncoder ?: hardwareDelegate.createEncoder(info) ?: return null

        return ResilientVideoEncoder(encoder, info, this, codecErrorHandler)
    }

    private class ResilientVideoEncoder(
        private var delegate: VideoEncoder,
        private val info: VideoCodecInfo,
        private val factory: CustomHardwareVideoEncoderFactory,
        private val errorHandler: CodecErrorHandler?
    ) : VideoEncoder {

        private var hasReinitialized = false
        private var forceKeyframe = false

        fun requestKeyframe() {
            forceKeyframe = true
        }

        override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
            return delegate.initEncode(settings, callback)
        }

        override fun release(): VideoCodecStatus {
            return delegate.release()
        }

        override fun encode(frame: VideoFrame, encodeInfo: VideoEncoder.EncodeInfo): VideoCodecStatus {
            val actualEncodeInfo = if (forceKeyframe) {
                forceKeyframe = false
                VideoEncoder.EncodeInfo(arrayOf(org.webrtc.EncodedImage.FrameType.VideoFrameKey))
            } else {
                encodeInfo
            }
            val status = delegate.encode(frame, actualEncodeInfo)
            if (status != VideoCodecStatus.OK && status != VideoCodecStatus.NO_OUTPUT) {
                if (!hasReinitialized) {
                    hasReinitialized = true
                    // Section 4.2: Reinitialize a failed hardware codec once
                    delegate.release()
                    val newEncoder = factory.hardwareDelegate.createEncoder(info)
                    if (newEncoder != null) {
                        delegate = newEncoder
                        return VideoCodecStatus.OK
                    }
                }
                // If reinitialization failed or second error, keep audio running and report video error
                errorHandler?.onVideoEncoderFatalError(status)
            }
            return status
        }

        override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int): VideoCodecStatus {
            return delegate.setRateAllocation(allocation, framerate)
        }

        override fun getScalingSettings(): VideoEncoder.ScalingSettings {
            // Section 4.3: Tune resolution scaling to be less eager than default (low=28, high=42)
            // Holds 1080p as long as quality allows, stepping down to 720p/540p only under real congestion
            return VideoEncoder.ScalingSettings(VideoConfig.QP_SCALE_LOW, VideoConfig.QP_SCALE_HIGH)
        }

        override fun getImplementationName(): String {
            return delegate.implementationName
        }
    }
}
