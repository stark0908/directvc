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

        // Delegate to hardware encoder factory; software fallback is disabled
        val encoder = hardwareDelegate.createEncoder(info) ?: return null

        return ResilientVideoEncoder(encoder, info, this, codecErrorHandler)
    }

    private class ResilientVideoEncoder(
        private var delegate: VideoEncoder,
        private val info: VideoCodecInfo,
        private val factory: CustomHardwareVideoEncoderFactory,
        private val errorHandler: CodecErrorHandler?
    ) : VideoEncoder {

        private var hasReinitialized = false

        override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
            return delegate.initEncode(settings, callback)
        }

        override fun release(): VideoCodecStatus {
            return delegate.release()
        }

        override fun encode(frame: VideoFrame, encodeInfo: VideoEncoder.EncodeInfo): VideoCodecStatus {
            val status = delegate.encode(frame, encodeInfo)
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
            return delegate.scalingSettings
        }

        override fun getImplementationName(): String {
            return delegate.implementationName
        }
    }
}
