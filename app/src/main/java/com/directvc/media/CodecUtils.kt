package com.directvc.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList

object CodecUtils {

    fun isQualcommHardwareEncoder(name: String, mime: String): Boolean {
        val lower = name.lowercase()
        // Must not be software
        if (isSoftwareCodec(lower)) return false

        return when (mime) {
            CodecConstants.H265_MIME -> lower.contains("qti.hevc.encoder") || lower.contains("qcom.video.encoder.hevc")
            CodecConstants.H264_MIME -> lower.contains("qti.avc.encoder") || lower.contains("qcom.video.encoder.avc")
            else -> false
        }
    }

    fun isQualcommHardwareDecoder(name: String, mime: String): Boolean {
        val lower = name.lowercase()
        // Must not be software
        if (isSoftwareCodec(lower)) return false

        return when (mime) {
            CodecConstants.H265_MIME -> lower.contains("qti.hevc.decoder") || lower.contains("qcom.video.decoder.hevc")
            CodecConstants.H264_MIME -> lower.contains("qti.avc.decoder") || lower.contains("qcom.video.decoder.avc")
            else -> false
        }
    }

    fun isSoftwareCodec(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("omx.google.") ||
                lower.startsWith("c2.android.") ||
                lower.startsWith("omx.ffmpeg.") ||
                lower.contains("sw") ||
                lower.contains("software") ||
                lower.contains("vpx") ||
                lower.contains("openh264")
    }

    fun findHardwareEncoder(mime: String): String? {
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (!info.isEncoder) continue
                for (type in info.supportedTypes) {
                    if (type.equals(mime, ignoreCase = true)) {
                        if (isQualcommHardwareEncoder(info.name, mime)) {
                            return info.name
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // In unit tests without Android runtime mock
        }
        return null
    }

    fun findHardwareDecoder(mime: String): String? {
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                for (type in info.supportedTypes) {
                    if (type.equals(mime, ignoreCase = true)) {
                        if (isQualcommHardwareDecoder(info.name, mime)) {
                            return info.name
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // In unit tests without Android runtime mock
        }
        return null
    }
}
