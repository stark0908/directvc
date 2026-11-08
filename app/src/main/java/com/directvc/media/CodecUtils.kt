package com.directvc.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList

data class CodecDescriptor(
    val name: String,
    val isEncoder: Boolean,
    val isHardwareAccelerated: Boolean,
    val isSoftwareOnly: Boolean,
    val isAlias: Boolean,
    val supportedTypes: List<String>,
    val supportedColorFormats: (String) -> IntArray
)

object CodecUtils {

    const val H265_MIME = "video/hevc"
    const val H264_MIME = "video/avc"

    data class SupportedHardwareCodecs(
        val hasH265: Boolean,
        val hasH264: Boolean,
        val h265EncoderName: String?,
        val h265DecoderName: String?,
        val h264EncoderName: String?,
        val h264DecoderName: String?
    ) {
        val hasAnyVideoCodec: Boolean
            get() = hasH265 || hasH264
    }

    fun isHardwareCodecValid(
        descriptor: CodecDescriptor,
        mime: String
    ): Boolean {
        if (!descriptor.isHardwareAccelerated) return false
        if (descriptor.isSoftwareOnly) return false
        if (descriptor.isAlias) return false
        if (descriptor.name.endsWith(".secure", ignoreCase = true)) return false
        if (!descriptor.supportedTypes.any { it.equals(mime, ignoreCase = true) }) return false
        if (descriptor.isEncoder) {
            val formats = descriptor.supportedColorFormats(mime)
            if (!formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) {
                return false
            }
        }
        return true
    }

    fun evaluateSupportedCodecs(descriptors: List<CodecDescriptor>): SupportedHardwareCodecs {
        var h265Enc: String? = null
        var h265Dec: String? = null
        var h264Enc: String? = null
        var h264Dec: String? = null

        for (desc in descriptors) {
            if (desc.isEncoder) {
                if (h265Enc == null && isHardwareCodecValid(desc, H265_MIME)) {
                    h265Enc = desc.name
                }
                if (h264Enc == null && isHardwareCodecValid(desc, H264_MIME)) {
                    h264Enc = desc.name
                }
            } else {
                if (h265Dec == null && isHardwareCodecValid(desc, H265_MIME)) {
                    h265Dec = desc.name
                }
                if (h264Dec == null && isHardwareCodecValid(desc, H264_MIME)) {
                    h264Dec = desc.name
                }
            }
        }

        val hasH265 = (h265Enc != null && h265Dec != null)
        val hasH264 = (h264Enc != null && h264Dec != null)

        return SupportedHardwareCodecs(
            hasH265 = hasH265,
            hasH264 = hasH264,
            h265EncoderName = if (hasH265) h265Enc else null,
            h265DecoderName = if (hasH265) h265Dec else null,
            h264EncoderName = if (hasH264) h264Enc else null,
            h264DecoderName = if (hasH264) h264Dec else null
        )
    }

    fun getDeviceSupportedCodecs(): SupportedHardwareCodecs {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val descriptors = list.codecInfos.map { info ->
                CodecDescriptor(
                    name = info.name,
                    isEncoder = info.isEncoder,
                    isHardwareAccelerated = info.isHardwareAccelerated,
                    isSoftwareOnly = info.isSoftwareOnly,
                    isAlias = info.isAlias,
                    supportedTypes = info.supportedTypes.toList(),
                    supportedColorFormats = { mime ->
                        try {
                            info.getCapabilitiesForType(mime)?.colorFormats ?: intArrayOf()
                        } catch (_: Throwable) {
                            intArrayOf()
                        }
                    }
                )
            }
            evaluateSupportedCodecs(descriptors)
        } catch (_: Throwable) {
            // Default empty if MediaCodecList unmocked in test
            SupportedHardwareCodecs(false, false, null, null, null, null)
        }
    }

    fun selectCameraResolution(encoderName: String?, prefer1080p: Boolean = false): Triple<Int, Int, Int> {
        if (encoderName != null) {
            try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                val info = list.codecInfos.firstOrNull { it.name.equals(encoderName, ignoreCase = true) }
                val mime = if (encoderName.contains("hevc", ignoreCase = true)) H265_MIME else H264_MIME
                val caps = info?.getCapabilitiesForType(mime)?.videoCapabilities
                if (caps != null) {
                    if (prefer1080p && caps.areSizeAndRateSupported(1920, 1080, 30.0)) {
                        return Triple(1920, 1080, 30)
                    }
                    if (caps.areSizeAndRateSupported(1280, 720, 30.0)) {
                        return Triple(1280, 720, 30)
                    }
                    if (caps.areSizeAndRateSupported(1920, 1080, 30.0)) {
                        return Triple(1920, 1080, 30)
                    }
                }
            } catch (_: Throwable) {}
        }
        val defaultW = if (prefer1080p) VideoConfig.CAMERA_WIDTH_1080P else VideoConfig.CAMERA_WIDTH_720P
        val defaultH = if (prefer1080p) VideoConfig.CAMERA_HEIGHT_1080P else VideoConfig.CAMERA_HEIGHT_720P
        return Triple(defaultW, defaultH, VideoConfig.CAMERA_FPS_TARGET)
    }

    fun selectScreenShareResolution(
        encoderName: String?,
        targetW: Int,
        targetH: Int
    ): Triple<Int, Int, Int> {
        if (encoderName != null) {
            try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                val info = list.codecInfos.firstOrNull { it.name.equals(encoderName, ignoreCase = true) }
                val mime = if (encoderName.contains("hevc", ignoreCase = true)) H265_MIME else H264_MIME
                val caps = info?.getCapabilitiesForType(mime)?.videoCapabilities
                if (caps != null) {
                    // 1. Full size @ 60 FPS
                    if (caps.areSizeAndRateSupported(targetW, targetH, 60.0)) {
                        return Triple(targetW, targetH, 60)
                    }
                    // 2. Full size @ 30 FPS
                    if (caps.areSizeAndRateSupported(targetW, targetH, 30.0)) {
                        return Triple(targetW, targetH, 30)
                    }
                    // 3. 1280-pixel longer side @ 30 FPS
                    val (w1280, h1280) = ScreenShareConfig.calculateDimensions(targetW, targetH, targetW >= targetH, maxDim = 1280)
                    if (caps.areSizeAndRateSupported(w1280, h1280, 30.0)) {
                        return Triple(w1280, h1280, 30)
                    }
                }
            } catch (_: Throwable) {}
        }
        return Triple(targetW, targetH, ScreenShareConfig.FPS_MOTION)
    }
}
