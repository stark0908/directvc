package com.directvc.media

import org.webrtc.EglBase
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import java.util.concurrent.atomic.AtomicBoolean

open class CustomHardwareVideoEncoderFactory(
    private val eglContext: EglBase.Context?,
    private val codecErrorHandler: CodecErrorHandler? = null,
    private val supportedCodecsSupplier: () -> CodecUtils.SupportedHardwareCodecs = { CodecUtils.getDeviceSupportedCodecs() }
) : VideoEncoderFactory {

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

    open fun createCustomEncoder(info: VideoCodecInfo): VideoEncoder? {
        val name = info.name.uppercase()
        val isH265 = name == CodecConstants.CODEC_NAME_H265 || name == CodecConstants.CODEC_NAME_HEVC
        val isH264 = name == CodecConstants.CODEC_NAME_H264

        // Strictly reject software video codecs
        if (!isH265 && !isH264) return null

        val mimeTypeName = if (isH265) "H265" else "H264"
        val realCodecName = (if (isH265) supportedHardware.h265EncoderName else supportedHardware.h264EncoderName)
            ?: return null

        return try {
            org.webrtc.DirectVcMediaCodecCustomizer.createEncoder(realCodecName, mimeTypeName, info.params, eglContext)
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("VideoEncoderFactory", t.javaClass.simpleName)
            null
        }
    }

    private var currentEncoder: ResilientVideoEncoder? = null

    fun requestKeyframe() {
        currentEncoder?.requestKeyframe()
    }

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        val customEncoder = createCustomEncoder(info) ?: return null
        val resilient = ResilientVideoEncoder(customEncoder, info, this, codecErrorHandler)
        currentEncoder = resilient
        return resilient
    }

    internal class ResilientVideoEncoder(
        internal var delegate: VideoEncoder,
        private val info: VideoCodecInfo,
        private val factory: CustomHardwareVideoEncoderFactory,
        private val errorHandler: CodecErrorHandler?
    ) : VideoEncoder {

        internal var hasReinitialized = false
        private val forceKeyframe = AtomicBoolean(false)
        private var lastFrameWidth = 0
        private var lastFrameHeight = 0
        internal var lastSettings: VideoEncoder.Settings? = null
        internal var lastCallback: VideoEncoder.Callback? = null
        internal var lastBitrateAllocation: VideoEncoder.BitrateAllocation? = null
        internal var lastFramerate: Int = 0

        fun requestKeyframe() {
            forceKeyframe.set(true)
        }

        override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
            lastSettings = settings
            lastCallback = callback
            lastFrameWidth = 0
            lastFrameHeight = 0
            return delegate.initEncode(settings, callback)
        }

        override fun release(): VideoCodecStatus {
            return delegate.release()
        }

        override fun encode(frame: VideoFrame, encodeInfo: VideoEncoder.EncodeInfo): VideoCodecStatus {
            // Request the keyframe on the first actual frame of the new size, after source adaptation.
            val width = frame.buffer.width
            val height = frame.buffer.height
            val sizeChanged = width != lastFrameWidth || height != lastFrameHeight
            lastFrameWidth = width
            lastFrameHeight = height
            val actualEncodeInfo = if (forceKeyframe.getAndSet(false) || sizeChanged) {
                VideoEncoder.EncodeInfo(arrayOf(org.webrtc.EncodedImage.FrameType.VideoFrameKey))
            } else {
                encodeInfo
            }
            val status = delegate.encode(frame, actualEncodeInfo)
            if (status != VideoCodecStatus.OK && status != VideoCodecStatus.NO_OUTPUT) {
                if (!hasReinitialized) {
                    hasReinitialized = true
                    // Section 3.3: Restart through the same customized path, calling initEncode with saved settings/callback
                    val oldEncoder = delegate
                    val newEncoder = factory.createCustomEncoder(info)
                    val settings = lastSettings
                    val callback = lastCallback
                    if (newEncoder != null && settings != null && callback != null) {
                        val initStatus = newEncoder.initEncode(settings, callback)
                        if (initStatus == VideoCodecStatus.OK) {
                            lastBitrateAllocation?.let { alloc ->
                                newEncoder.setRateAllocation(alloc, lastFramerate)
                            }
                            oldEncoder.release()
                            delegate = newEncoder
                            return VideoCodecStatus.OK
                        } else {
                            newEncoder.release()
                        }
                    }
                }
                // Keep audio running and report fatal video encoder error
                errorHandler?.onVideoEncoderFatalError(status)
            }
            return status
        }

        override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int): VideoCodecStatus {
            lastBitrateAllocation = allocation
            lastFramerate = framerate
            return delegate.setRateAllocation(allocation, framerate)
        }

        override fun getScalingSettings(): VideoEncoder.ScalingSettings {
            return VideoEncoder.ScalingSettings(VideoConfig.QP_SCALE_LOW, VideoConfig.QP_SCALE_HIGH)
        }

        override fun getImplementationName(): String {
            return delegate.implementationName
        }
    }
}
