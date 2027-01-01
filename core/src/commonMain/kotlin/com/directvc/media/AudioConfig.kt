package com.directvc.media

/**
 * Section 5: Audio Pipeline Specification:
 * - Codec: Opus (RFC 6716)
 * - Channels & Frequency: Mono, 48 kHz Fullband
 * - Target Bitrate: 32 kbps Constant Bitrate (CBR)
 * - DTX: Disabled (traffic analysis defense)
 * - Framing: 20 ms audio packets (~26.5 ms total algorithmic delay)
 * - In-Band FEC: Enabled
 * - Echo cancellation: Exactly one echo canceller (benchmark platform AEC vs AEC3)
 */
object AudioConfig {
    const val CODEC_NAME = "opus"
    const val SAMPLE_RATE_HZ = 48000
    const val CHANNELS = 1
    const val BITRATE_BPS = 32000
    const val FRAME_DURATION_MS = 20
    const val USE_INBAND_FEC = true
    const val USE_DTX = false

    // Diagnostic toggle for device benchmarking (Section 5)
    var usePlatformHardwareAec: Boolean = true

    fun getEnforcedFmtp(payloadType: String): String {
        return "a=fmtp:$payloadType minptime=20;maxptime=20;maxplaybackrate=48000;sprop-maxcapturerate=48000;stereo=0;sprop-stereo=0;maxaveragebitrate=32000;cbr=1;useinbandfec=1;usedtx=0"
    }

    fun enforceAudioSdp(sdp: String): String {
        val lines = sdp.split("\r\n", "\n")
        var opusPayloadType: String? = null

        for (line in lines) {
            if (line.startsWith("a=rtpmap:") && line.contains("opus/48000", ignoreCase = true)) {
                val parts = line.substringAfter("a=rtpmap:").split(" ")
                if (parts.isNotEmpty()) {
                    opusPayloadType = parts[0]
                }
            }
        }

        if (opusPayloadType == null) return sdp

        val fmtpPrefix = "a=fmtp:$opusPayloadType"
        val enforced = getEnforcedFmtp(opusPayloadType)
        val nackLine = "a=rtcp-fb:$opusPayloadType nack"

        var foundFmtp = false
        val result = mutableListOf<String>()
        for (line in lines) {
            if (line.startsWith(fmtpPrefix)) {
                result.add(enforced)
                foundFmtp = true
            } else {
                result.add(line)
            }
        }

        val intermediate = if (!foundFmtp) {
            val inserted = mutableListOf<String>()
            for (line in result) {
                inserted.add(line)
                if (line.startsWith("a=rtpmap:$opusPayloadType")) {
                    inserted.add(enforced)
                }
            }
            inserted
        } else {
            result
        }

        // Section 2.2 & Phase 15.2: Inject audio NACK to recover burst packet loss over mobile network
        val hasNack = intermediate.any { it.trim().equals(nackLine, ignoreCase = true) }
        val finalResult = if (!hasNack) {
            val withNack = mutableListOf<String>()
            for (line in intermediate) {
                withNack.add(line)
                if (line.startsWith("a=rtpmap:$opusPayloadType")) {
                    withNack.add(nackLine)
                }
            }
            withNack
        } else {
            intermediate
        }

        return finalResult.joinToString("\r\n")
    }
}
