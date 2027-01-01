package com.directvc.log

import com.directvc.call.IceCandidateDescriptor
import com.directvc.ui.CallDiagnosticsCollector
import java.util.Locale

/**
 * Requirement 5: Log error type plus top com.directvc class, method and line.
 * Never log the exception message.
 */
fun DeviceLog.logAppCrash(throwable: Throwable) {
    val errorType = throwable.javaClass.simpleName
    val directVcElement = throwable.stackTrace.firstOrNull { element ->
        element.className.startsWith("com.directvc")
    } ?: throwable.stackTrace.firstOrNull()

    val location = if (directVcElement != null) {
        "class=${directVcElement.className} method=${directVcElement.methodName} line=${directVcElement.lineNumber}"
    } else {
        "class=unknown method=unknown line=0"
    }

    logEntry("APP_CRASH", "type=$errorType $location")
}

fun DeviceLog.logIceCandidate(direction: String, generation: Int, candidate: IceCandidateDescriptor) {
    val safeDirection = direction.uppercase(Locale.US).takeIf { it == "LOCAL" || it == "REMOTE" } ?: "UNKNOWN"
    fun safe(value: String, allowed: Set<String>) = value.uppercase(Locale.US).takeIf(allowed::contains) ?: "UNKNOWN"
    val type = safe(candidate.type, setOf("HOST", "SRFLX", "PRFLX", "RELAY"))
    val protocol = safe(candidate.protocol, setOf("UDP", "TCP", "SSLTCP"))
    val family = safe(candidate.addressFamily, setOf("IPV4", "IPV6", "MDNS", "OTHER"))
    logEntry("ICE_CANDIDATE", "direction=$safeDirection generation=${generation.coerceAtLeast(0)} type=$type protocol=$protocol family=$family")
}

fun DeviceLog.logStatsSummary(txKbps: Long, rxKbps: Long, txFps: Double, rxFps: Double) {
    val fpsTx = String.format(Locale.US, "%.1f", txFps)
    val fpsRx = String.format(Locale.US, "%.1f", rxFps)
    logEntry("STATS_SUMMARY", "tx_kbps=$txKbps rx_kbps=$rxKbps tx_fps=$fpsTx rx_fps=$fpsRx")
}

fun DeviceLog.logReceivePipeline(packets: Long, frames: Long, decoder: String, rttMs: Int, bweKbps: Int,
                       videoLoss: Double, audioLoss: Double) {
    logEntry("RECEIVE_PIPELINE", "packets=$packets frames=$frames decoder=$decoder rtt_ms=$rttMs bwe_kbps=$bweKbps " +
        String.format(Locale.US, "video_loss_pct=%.1f audio_loss_pct=%.1f", videoLoss, audioLoss))
}

fun DeviceLog.logCallQuality(s: CallDiagnosticsCollector.Snapshot) {
    val quality = s.cameraQuality ?: return
    val rung = quality.rung
    logEntry("CALL_QUALITY",
        "mode=${quality.mode} rung=${rung.height}p${rung.fps} reason=${quality.reason} " +
            "climb_wait_s=${quality.climbWaitSeconds} cap_kbps=${quality.debugCapKbps ?: "unknown"} " +
            "bwe_kbps=${s.availableOutgoingKbps ?: "unknown"} video_kbps=${s.videoTxKbps} " +
            "tx_res=${s.txResolution} rx_res=${s.rxResolution} limit=${s.qualityLimitation} " +
            "rtt_ms=${s.rttMs} net=${s.localNetworkType} decoder_frames=${s.decodedVideoFrames} freezes=${s.freezeCount} " +
            String.format(Locale.US, "tx_fps=%.1f rx_fps=%.1f qp=%.1f video_loss_pct=%.1f", s.txFps, s.rxFps, s.avgQp, s.videoLossPct),
        showDebugStatus = false)
}

internal fun DeviceLog.logHandoverPath(path: com.directvc.call.IceDiagnostics.HandoverPath) {
    logEntry("HANDOVER", "event=ICE_PATH selected=${path.selected} cellular_backups=${path.cellularBackups} " +
        "succeeded_backups=${path.succeededBackups}", showDebugStatus = false)
}
