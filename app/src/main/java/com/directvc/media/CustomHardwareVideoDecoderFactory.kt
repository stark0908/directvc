package com.directvc.media

import org.webrtc.EglBase
import org.webrtc.HardwareVideoDecoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory
import org.webrtc.EncodedImage

class CustomHardwareVideoDecoderFactory(
    private val eglContext: EglBase.Context?,
    private val codecErrorHandler: CodecErrorHandler? = null
) : VideoDecoderFactory {

    private val hardwareDelegate = HardwareVideoDecoderFactory(eglContext)

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        // Section 4.2 & 4.3: H.265 prioritized. Software video codecs strictly excluded.
        return arrayOf(
            VideoCodecInfo(0, CodecConstants.CODEC_NAME_H265, emptyMap()),
            VideoCodecInfo(
                0,
                CodecConstants.CODEC_NAME_H264,
                mapOf(
                    "profile-level-id" to "42e01f",
                    "level-asymmetry-allowed" to "1",
                    "packetization-mode" to "1"
                )
            )
        )
    }

    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? {
        val name = info.name.uppercase()
        // Prohibit software decoders
        if (name != CodecConstants.CODEC_NAME_H265 &&
            name != CodecConstants.CODEC_NAME_HEVC &&
            name != CodecConstants.CODEC_NAME_H264) {
            return null
        }

        // Delegate to hardware decoder with custom DirectVC MediaCodec configuration
        // (KEY_PRIORITY = 0, KEY_LOW_LATENCY = 1)
        val mimeTypeName = if (name.contains("H265") || name.contains("HEVC")) "H265" else "H264"
        val customDecoder = try {
            val codecName = if (mimeTypeName == "H265") CodecConstants.QTI_HEVC_DECODER else CodecConstants.QTI_AVC_DECODER
            org.webrtc.DirectVcMediaCodecCustomizer.createDecoder(codecName, mimeTypeName, 21, eglContext)
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("VideoDecoderFactory", t.javaClass.simpleName)
            null
        }

        val decoder = customDecoder ?: hardwareDelegate.createDecoder(info) ?: return null
        return ResilientVideoDecoder(decoder, info, this, codecErrorHandler)
    }

    private class ResilientVideoDecoder(
        private var delegate: VideoDecoder,
        private val info: VideoCodecInfo,
        private val factory: CustomHardwareVideoDecoderFactory,
        private val errorHandler: CodecErrorHandler?
    ) : VideoDecoder {

        private var hasReinitialized = false

        override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus {
            return delegate.initDecode(settings, callback)
        }

        override fun release(): VideoCodecStatus {
            return delegate.release()
        }

        override fun decode(frame: EncodedImage, decodeInfo: VideoDecoder.DecodeInfo?): VideoCodecStatus {
            val status = delegate.decode(frame, decodeInfo)
            if (status != VideoCodecStatus.OK && status != VideoCodecStatus.NO_OUTPUT) {
                if (!hasReinitialized) {
                    hasReinitialized = true
                    // Section 4.2 & 2.3: Reinitialize a failed hardware codec once
                    delegate.release()
                    val newDecoder = factory.hardwareDelegate.createDecoder(info)
                    if (newDecoder != null) {
                        delegate = newDecoder
                        return VideoCodecStatus.OK
                    }
                }
                errorHandler?.onVideoDecoderFatalError(status)
            }
            return status
        }

        override fun getImplementationName(): String {
            return delegate.implementationName
        }
    }
}
