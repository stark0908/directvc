package com.directvc.log

import com.directvc.call.IceCandidateDescriptor
import com.directvc.ui.CallDiagnosticsCollector
import com.directvc.common.fixed

fun DeviceLog.logIceCandidate(direction: String, generation: Int, candidate: IceCandidateDescriptor) {
    val safeDirection = direction.uppercase().takeIf { it == "LOCAL" || it == "REMOTE" } ?: "UNKNOWN"
    fun safe(value: String, allowed: Set<String>) = value.uppercase().takeIf(allowed::contains) ?: "UNKNOWN"
    val type = safe(candidate.type, setOf("HOST", "SRFLX", "PRFLX", "RELAY"))
    val protocol = safe(candidate.protocol, setOf("UDP", "TCP", "SSLTCP"))
    val family = safe(candidate.addressFamily, setOf("IPV4", "IPV6", "MDNS", "OTHER"))
    logEntry("ICE_CANDIDATE", "direction=$safeDirection generation=${generation.coerceAtLeast(0)} type=$type protocol=$protocol family=$family")
}

fun DeviceLog.logStatsSummary(txKbps: Long, rxKbps: Long, txFps: Double, rxFps: Double) {
    val fpsTx = txFps.fixed(1)
    val fpsRx = rxFps.fixed(1)
    logEntry("STATS_SUMMARY", "tx_kbps=$txKbps rx_kbps=$rxKbps tx_fps=$fpsTx rx_fps=$fpsRx")
}

fun DeviceLog.logReceivePipeline(packets: Long, frames: Long, decoder: String, rttMs: Int, bweKbps: Int,
                       videoLoss: Double, audioLoss: Double) {
    logEntry("RECEIVE_PIPELINE", "packets=$packets frames=$frames decoder=$decoder rtt_ms=$rttMs bwe_kbps=$bweKbps " +
        "video_loss_pct=${videoLoss.fixed(1)} audio_loss_pct=${audioLoss.fixed(1)}")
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
            "tx_fps=${s.txFps.fixed(1)} rx_fps=${s.rxFps.fixed(1)} qp=${s.avgQp.fixed(1)} video_loss_pct=${s.videoLossPct.fixed(1)}",
        showDebugStatus = false)
}

fun DeviceLog.logHandoverPath(path: com.directvc.call.IceDiagnostics.HandoverPath) {
    logEntry("HANDOVER", "event=ICE_PATH selected=${path.selected} cellular_backups=${path.cellularBackups} " +
        "succeeded_backups=${path.succeededBackups}", showDebugStatus = false)
}
