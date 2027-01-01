package com.directvc.log

import com.directvc.common.Lock
import com.directvc.common.hold
import kotlin.concurrent.Volatile

/** Where each app keeps its log. [write] may be called from any thread and must never throw or block. */
fun interface LogSink {
    fun write(event: String, safeDetails: String, showDebugStatus: Boolean)
}

/**
 * Section 3.7: Device Diagnostic Logger.
 *
 * Fixed events and checked values. Everything is stripped of forbidden data (IPs, URLs, SDP,
 * ICE candidates, keys, nonces, signatures, pairing codes) before any app can store it.
 */
object DeviceLog {
    private val lock = Lock()
    private val transitions = ArrayDeque<String>()

    /** Set once, when the app starts. Until then only the transition history is kept. */
    @Volatile
    var sink: LogSink? = null

    private val URL_PATTERN = Regex("(https?|wss?|ftp)://[^\\s]+", RegexOption.IGNORE_CASE)
    private val IPV4_PATTERN = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
    private val IPV6_PATTERN = Regex("\\b(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}\\b", RegexOption.IGNORE_CASE)
    private val SDP_PATTERN = Regex("(v=0|m=video|m=audio|a=candidate|a=fingerprint|c=IN IP)", RegexOption.IGNORE_CASE)
    private val PAIRING_CODE_PATTERN = Regex("\\b\\d{8}\\b")
    private val LONG_HEX_OR_B64_PATTERN = Regex("\\b[A-Za-z0-9_-]{43,}\\b")

    fun logTransition(owner: String, from: String, event: String, to: String, attemptId: String?, effects: List<String>) {
        fun tag(value: String) = value.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,40}")) } ?: "UNKNOWN"
        val id = attemptId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) } ?: "NONE"
        val summary = sanitize("${tag(owner)} | ${tag(from)} > ${tag(event)} > ${tag(to)} | ${effects.joinToString(",") { tag(it) }} | $id")
        lock.hold {
            if (transitions.size == 200) transitions.removeFirst()
            transitions.addLast(summary)
            logEntry("TRANSITION", summary)
        }
    }

    fun transitionHistory(): List<String> = lock.hold { transitions.toList() }

    fun clearTransitions() = lock.hold { transitions.clear() }

    fun recordCrashTransitions() {
        transitionHistory().forEach { logEntry("CRASH_TRANSITION", it) }
    }

    /**
     * Sanitizes input strings against forbidden data.
     */
    fun sanitize(value: String?): String {
        if (value.isNullOrBlank()) return ""
        return value.replace(URL_PATTERN, "[REDACTED_URL]")
            .replace(IPV4_PATTERN, "[REDACTED_IP]")
            .replace(IPV6_PATTERN, "[REDACTED_IP]")
            .replace(SDP_PATTERN, "[REDACTED_SDP]")
            .replace(PAIRING_CODE_PATTERN, "[REDACTED_CODE]")
            .replace(LONG_HEX_OR_B64_PATTERN, "[REDACTED_TOKEN]")
    }

    /** Every entry passes through here, so nothing reaches [sink] unsanitized. */
    fun logEntry(event: String, details: String, showDebugStatus: Boolean = true) {
        sink?.write(event, sanitize(details), showDebugStatus)
    }

    // Fixed event loggers with checked parameters

    fun logAppStart(versionName: String, versionCode: Int) {
        logEntry("APP_START", "version=$versionName code=$versionCode")
    }

    /**
     * Section 3.7: Safe device diagnostic events for hardware capability reporting
     */
    fun logDeviceSecurity(sdk: Int, strongbox: Boolean, keyLevel: String) {
        logEntry("DEVICE", "sdk=$sdk strongbox=$strongbox key_level=$keyLevel")
    }

    fun logDeviceCodecs(encHevc: String?, decHevc: String?, encAvc: String?, decAvc: String?) {
        val eh = encHevc ?: "none"
        val dh = decHevc ?: "none"
        val ea = encAvc ?: "none"
        val da = decAvc ?: "none"
        logEntry("DEVICE", "encoder_hevc=$eh decoder_hevc=$dh encoder_avc=$ea decoder_avc=$da")
    }

    fun logDeviceSizes(cameraW: Int, cameraH: Int, screenW: Int, screenH: Int, screenFps: Int) {
        logEntry("DEVICE", "camera_size=${cameraW}x${cameraH} screen_size=${screenW}x${screenH} screen_fps=$screenFps")
    }

    fun logAppCrash(errorType: String, className: String, methodName: String, line: Int) {
        logEntry("APP_CRASH", "type=$errorType class=$className method=$methodName line=$line")
    }

    fun logStateChange(fromState: String, toState: String, reason: String?) {
        val safeReason = reason?.let { " reason=$it" } ?: ""
        logEntry("STATE_CHANGE", "from=$fromState to=$toState$safeReason")
    }

    fun logHandshake(step: String) {
        logEntry("HANDSHAKE", "step=$step")
    }

    fun logSignaling(status: String) {
        logEntry("SIGNALING", "status=$status")
    }

    fun logPeerConnection(state: String) {
        logEntry("PEER_CONNECTION", "state=$state")
    }

    fun logIceConnection(state: String) {
        logEntry("ICE_CONNECTION", "state=$state")
    }

    fun logIceGathering(state: String) {
        logEntry("ICE_GATHERING", "state=$state")
    }

    fun logIceNetwork(type: String) {
        val safeType = type.uppercase().takeIf {
            it in setOf("WIFI", "CELLULAR", "ETHERNET", "VPN", "NONE", "OTHER", "UNKNOWN")
        } ?: "UNKNOWN"
        logEntry("ICE_NETWORK", "type=$safeType")
    }

    fun logIceCandidateSetComplete(direction: String, generation: Int, count: Int) {
        val safeDirection = direction.uppercase().takeIf { it == "LOCAL" || it == "REMOTE" } ?: "UNKNOWN"
        logEntry("ICE_CANDIDATES_COMPLETE", "direction=$safeDirection generation=${generation.coerceAtLeast(0)} count=${count.coerceAtLeast(0)}")
    }

    fun logIcePairSummary(summary: String) {
        logEntry("ICE_PAIR_SUMMARY", summary)
    }

    fun logMediaSecurity(dtlsCipher: String, srtpCipher: String) {
        logEntry("MEDIA_SECURITY", "dtls=$dtlsCipher srtp=$srtpCipher")
    }

    fun logSecurityRejected(reason: String) {
        logEntry("SECURITY_REJECTED", "reason=$reason")
    }

    fun logCodecInfo(codec: String, encoder: String?, decoder: String?) {
        val c = if (codec.isNotBlank()) codec else "unknown"
        val enc = if (!encoder.isNullOrBlank()) encoder else "unknown"
        val dec = if (!decoder.isNullOrBlank()) decoder else "unknown"
        logEntry("CODEC_INFO", "codec=$c encoder=$enc decoder=$dec")
    }

    fun logError(component: String, errorType: String) {
        logEntry("ERROR", "component=$component type=$errorType")
    }

    fun logHandoverEvent(event: String, network: String? = null) {
        logEntry("HANDOVER", if (network == null) "event=$event" else "event=$event network=$network", showDebugStatus = false)
    }

    fun logRemoteVideoGap(gapMs: Long) {
        logEntry("HANDOVER", "event=REMOTE_VIDEO_RESUMED gap_ms=$gapMs", showDebugStatus = false)
    }

    fun logRecovery(step: String) {
        logEntry("RECOVERY", "step=$step")
    }
}
