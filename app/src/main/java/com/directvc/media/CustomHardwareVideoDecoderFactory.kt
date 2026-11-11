package com.directvc.media

import org.webrtc.EglBase
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory

open class CustomHardwareVideoDecoderFactory(
    private val eglContext: EglBase.Context?,
    private val codecErrorHandler: CodecErrorHandler? = null,
    private val supportedCodecsSupplier: () -> CodecUtils.SupportedHardwareCodecs = { CodecUtils.getDeviceSupportedCodecs() }
) : VideoDecoderFactory {

    val supportedHardware = supportedCodecsSupplier()

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        val supported = mutableListOf<VideoCodecInfo>()

        // H.265 / HEVC hardware prioritized only if both encoder and decoder exist
        if (supportedHardware.hasH265) {
            supported.add(VideoCodecInfo(0, CodecConstants.CODEC_NAME_H265, emptyMap()))
        }

        // Hardware H.264 fallback only if both encoder and decoder exist
        if (supportedHardware.hasH264) {
            val h264Params = mapOf(
                "profile-level-id" to "42e01f",
                "level-asymmetry-allowed" to "1",
                "packetization-mode" to "1"
            )
            supported.add(VideoCodecInfo(0, CodecConstants.CODEC_NAME_H264, h264Params))
        }

        return supported.toTypedArray()
    }

    open fun createCustomDecoder(info: VideoCodecInfo): VideoDecoder? {
        val name = info.name.uppercase()
        val isH265 = name == CodecConstants.CODEC_NAME_H265 || name == CodecConstants.CODEC_NAME_HEVC
        val isH264 = name == CodecConstants.CODEC_NAME_H264

        // Strictly reject software decoders
        if (!isH265 && !isH264) return null

        val mimeTypeName = if (isH265) "H265" else "H264"
        val realCodecName = (if (isH265) supportedHardware.h265DecoderName else supportedHardware.h264DecoderName)
            ?: return null

        return try {
            org.webrtc.DirectVcMediaCodecCustomizer.createDecoder(realCodecName, mimeTypeName, 21, eglContext)
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("VideoDecoderFactory", t.javaClass.simpleName)
            null
        }
    }

    @Volatile
    private var activeDecoder: ResilientVideoDecoder? = null

    open fun reinitializeDecoder(): Boolean {
        return activeDecoder?.forceRestartDecoder() ?: false
    }

    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? {
        val customDecoder = createCustomDecoder(info) ?: return null
        val resilient = ResilientVideoDecoder(customDecoder, info, this, codecErrorHandler)
        activeDecoder = resilient
        return resilient
    }

    internal class ResilientVideoDecoder(
        @Volatile internal var delegate: VideoDecoder,
        private val info: VideoCodecInfo,
        private val factory: CustomHardwareVideoDecoderFactory,
        private val errorHandler: CodecErrorHandler?
    ) : VideoDecoder {

        private val lock = Any()
        internal var hasReinitialized = false
        internal var lastSettings: VideoDecoder.Settings? = null
        internal var lastCallback: VideoDecoder.Callback? = null

        @Volatile private var restartRequested = false

        /**
         * Stall recovery: only request a restart here. WebRTC binds a decoder to the thread that initializes it,
         * so the restart runs on the decoder thread at the next frame (restarting here crashed with "Wrong thread").
         */
        fun forceRestartDecoder(): Boolean {
            if (lastSettings == null || lastCallback == null) return false
            restartRequested = true
            return true
        }

        /** Runs on the decoder thread, under [lock]. */
        private fun restartOnDecoderThread() {
            restartRequested = false
            val settings = lastSettings ?: return
            val callback = lastCallback ?: return
            try {
                val newDecoder = factory.createCustomDecoder(info) ?: return
                if (newDecoder.initDecode(settings, callback) == VideoCodecStatus.OK) {
                    delegate.release()
                    delegate = newDecoder
                    hasReinitialized = true
                    com.directvc.log.DeviceLog.logStateChange("DECODER", "REINITIALIZED", "Decoder stall recovery")
                } else {
                    newDecoder.release()
                }
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("DecoderReinit", t.javaClass.simpleName)
            }
        }

        override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback): VideoCodecStatus {
            synchronized(lock) {
                lastSettings = settings
                lastCallback = callback
                return delegate.initDecode(settings, callback)
            }
        }

        override fun release(): VideoCodecStatus {
            synchronized(lock) {
                return delegate.release()
            }
        }

        override fun decode(frame: EncodedImage, decodeInfo: VideoDecoder.DecodeInfo?): VideoCodecStatus {
            synchronized(lock) {
                if (restartRequested) restartOnDecoderThread()
                val currentDelegate = delegate
                val status = currentDelegate.decode(frame, decodeInfo)
                if (status != VideoCodecStatus.OK && status != VideoCodecStatus.NO_OUTPUT) {
                    if (!hasReinitialized) {
                        hasReinitialized = true
                        // Section 3.3: Reinitialize through the same customized path with saved settings and callback
                        currentDelegate.release()
                        val newDecoder = factory.createCustomDecoder(info)
                        val settings = lastSettings
                        val callback = lastCallback
                        if (newDecoder != null && settings != null && callback != null) {
                            val initStatus = newDecoder.initDecode(settings, callback)
                            if (initStatus == VideoCodecStatus.OK) {
                                delegate = newDecoder
                                return VideoCodecStatus.OK
                            } else {
                                newDecoder.release()
                            }
                        }
                    }
                    errorHandler?.onVideoDecoderFatalError(status)
                }
                return status
            }
        }

        override fun getImplementationName(): String {
            synchronized(lock) {
                return delegate.implementationName
            }
        }
    }
}
