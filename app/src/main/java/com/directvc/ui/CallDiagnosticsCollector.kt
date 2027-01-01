package com.directvc.ui

import com.directvc.log.logStatsSummary
import com.directvc.log.logReceivePipeline
import android.os.PowerManager
import com.directvc.call.MediaWatchdog
import com.directvc.media.QualityRung
import com.directvc.media.VideoQualityMode
import org.webrtc.RTCStatsReport
import java.util.Locale

object CallDiagnosticsCollector {
    data class CameraQuality(
        val mode: VideoQualityMode,
        val rung: QualityRung,
        val reason: String,
        val climbWaitSeconds: Int,
        val debugCapKbps: Int? = null
    )

    data class Snapshot(
        val path: String = "UNKNOWN", // DIRECT P2P / TURN RELAY / UNKNOWN
        val rttMs: Int = 0,
        val bweKbps: Int = 0,
        val txVideoMbps: Double = 0.0,
        val rxVideoMbps: Double = 0.0,
        val videoLossPct: Double = 0.0,
        val audioLossPct: Double = 0.0,
        val videoJitterMs: Int = 0,
        val audioJitterMs: Int = 0,
        val videoCodec: String = "unknown",
        val encoderImpl: String = "unknown",
        val isHardwareEnc: Boolean = false,
        val txResolution: String = "Unknown",
        val txFps: Double = 0.0,
        val rxResolution: String = "Unknown",
        val rxFps: Double = 0.0,
        val receivedVideoPackets: Long = 0,
        val receivedAudioPackets: Long = 0,
        val decodedVideoFrames: Long = 0,
        val decoderImpl: String = "unknown",
        val transportState: String = "UNKNOWN",
        val dtlsCipher: String = "unknown",
        val srtpCipher: String = "unknown",
        val framesDropped: Long = 0,
        val freezeCount: Int = 0,
        val thermalStatus: String = "NORMAL",
        val memoryPssMb: Int = 0,
        val iceRestartCount: Int = 0,
        val watchdogTriggerCount: Int = 0,
        // Call quality plan §9: encoder/sender diagnostics
        val qualityLimitation: String = "unknown", // bandwidth / cpu / none / other
        val resolutionChanges: Int = 0,            // qualityLimitationResolutionChanges (cumulative)
        val avgQp: Double = -1.0,                  // ΔqpSum / ΔframesEncoded; -1 when not reported
        val videoTxKbps: Int = 0,                  // video-only send bitrate
        val videoTargetKbps: Int = 0,              // encoder target bitrate
        val sentVideoLossPct: Double = -1.0,       // loss reported back by the receiver; -1 when unknown
        val nackCount: Long = 0,
        val pliCount: Long = 0,
        val localNetworkType: String = "unknown",  // wifi / cellular / ethernet / vpn / unknown
        val localCandidateType: String = "unknown",
        val remoteCandidateType: String = "unknown",
        val availableOutgoingKbps: Int? = null,
        val cameraQuality: CameraQuality? = null,
        val timestampMs: Long = System.currentTimeMillis()
    )

    /** Published and read on the UI thread. */
    var latestSnapshot: Snapshot = Snapshot()
        private set

    // Rate calculation state caches
    private var lastBytesSent: Long = 0
    private var lastBytesRecv: Long = 0
    private var lastFramesEncoded: Long = 0
    private var lastFramesDecoded: Long = 0
    private var lastVideoPacketsLost: Long = 0
    private var lastVideoPacketsRecv: Long = 0
    private var lastAudioPacketsLost: Long = 0
    private var lastAudioPacketsRecv: Long = 0
    private var lastVideoBytesSent: Long = 0
    private data class QpSample(val streamId: String, val sum: Long, val frames: Long)
    private var lastQpSample: QpSample? = null
    private var lastSampleTimeMs: Long? = null

    fun resetCounters() {
        lastBytesSent = 0
        lastBytesRecv = 0
        lastFramesEncoded = 0
        lastFramesDecoded = 0
        lastVideoPacketsLost = 0
        lastVideoPacketsRecv = 0
        lastAudioPacketsLost = 0
        lastAudioPacketsRecv = 0
        lastVideoBytesSent = 0
        resetQpBaseline()
        lastSampleTimeMs = null
    }

    fun resetQpBaseline() { lastQpSample = null }

    fun clearSnapshot() { latestSnapshot = Snapshot() }

    fun publishCameraQuality(quality: CameraQuality) {
        latestSnapshot = latestSnapshot.copy(cameraQuality = quality)
    }

    /**
     * Reads one stats report and updates the rate counters. Runs on the stats thread only, so the
     * per-second report never costs UI-thread time. Acting on the result is [applySample]'s job.
     */
    fun parse(
        report: RTCStatsReport,
        thermalStatus: Int?,
        nowMs: Long = System.nanoTime() / 1_000_000L
    ): Snapshot {
        val previousTime = lastSampleTimeMs
        val now = nowMs
        val hasPreviousSample = previousTime != null && now > previousTime
        val dtSec = if (hasPreviousSample) {
            (now - previousTime!!) / 1000.0
        } else 1.0
        lastSampleTimeMs = now

        // 1. Path Classification via selected candidate pair
        var selectedPath = "UNKNOWN"
        var rttMs = 0
        var availableOutgoingKbps: Int? = null
        var candidatePairId: String? = null
        var transportState = "UNKNOWN"
        var dtlsCipher = "unknown"
        var srtpCipher = "unknown"
        var localNetworkType = "unknown"
        var localCandidateType = "unknown"
        var remoteCandidateType = "unknown"

        for (stat in report.statsMap.values) {
            if (stat.type == "transport") {
                candidatePairId = stat.members["selectedCandidatePairId"] as? String
                transportState = (stat.members["dtlsState"] as? String)?.uppercase(Locale.US) ?: "UNKNOWN"
                dtlsCipher = stat.members["dtlsCipher"] as? String ?: "unknown"
                srtpCipher = stat.members["srtpCipher"] as? String ?: "unknown"
                break
            }
        }

        if (candidatePairId != null) {
            val pairStat = report.statsMap[candidatePairId]
            if (pairStat != null) {
                val localId = pairStat.members["localCandidateId"] as? String
                val remoteId = pairStat.members["remoteCandidateId"] as? String
                val localType = if (localId != null) report.statsMap[localId]?.members?.get("candidateType") as? String else null
                val remoteType = if (remoteId != null) report.statsMap[remoteId]?.members?.get("candidateType") as? String else null
                localCandidateType = localType ?: "unknown"
                remoteCandidateType = remoteType ?: "unknown"
                localNetworkType = (if (localId != null) report.statsMap[localId]?.members?.get("networkType") as? String else null) ?: "unknown"

                selectedPath = if (localType == "relay" || remoteType == "relay") {
                    "TURN RELAY"
                } else if (localType != null && remoteType != null) {
                    "DIRECT P2P"
                } else "UNKNOWN"

                val rttSec = (pairStat.members["currentRoundTripTime"] as? Number)?.toDouble() ?: 0.0
                rttMs = (rttSec * 1000).toInt()

                val availableOutgoing = (pairStat.members["availableOutgoingBitrate"] as? Number)?.toDouble()
                if (availableOutgoing != null && availableOutgoing.isFinite() && availableOutgoing >= 0.0) {
                    availableOutgoingKbps = (availableOutgoing / 1_000.0).toInt()
                }
            }
        }

        // 2. Parse Outbound & Inbound Streams
        var bytesSent = 0L
        var bytesRecv = 0L
        var framesEncoded = 0L
        var framesDecoded = 0L
        var videoPacketsRecv = 0L
        var audioPacketsRecv = 0L
        var videoPacketsLost = 0L
        var audioPacketsLost = 0L
        var videoJitterSec = 0.0
        var audioJitterSec = 0.0
        var framesDropped = 0L
        var freezeCount = 0
        var encoderImpl = "unknown"
        var decoderImpl = "unknown"
        var isHardwareEnc = false
        var txW = 0
        var txH = 0
        var rxW = 0
        var rxH = 0
        var detectedCodec = "unknown"
        var videoBytesSent = 0L
        var qpSample: QpSample? = null
        var qualityLimitation = "unknown"
        var resolutionChanges = 0
        var videoTargetBps = 0.0
        var nackCount = 0L
        var pliCount = 0L
        var sentVideoLossFraction = -1.0

        for (stat in report.statsMap.values) {
            when (stat.type) {
                "codec" -> {
                    val mime = stat.members["mimeType"] as? String
                    if (mime != null && mime.startsWith("video/", ignoreCase = true)) {
                        detectedCodec = if (mime.contains("H264", ignoreCase = true) || mime.contains("avc", ignoreCase = true)) {
                            "H.264"
                        } else if (mime.contains("H265", ignoreCase = true) || mime.contains("hevc", ignoreCase = true)) {
                            "HEVC"
                        } else {
                            mime.removePrefix("video/").uppercase(Locale.US)
                        }
                    }
                }
                "outbound-rtp" -> {
                    val kind = stat.members["kind"] as? String
                    if (kind == "video") {
                        (stat.members["encoderImplementation"] as? String)?.let {
                            encoderImpl = it
                            if (it.contains("264", ignoreCase = true) || it.contains("avc", ignoreCase = true)) {
                                detectedCodec = "H.264"
                            } else if (it.contains("265", ignoreCase = true) || it.contains("hevc", ignoreCase = true)) {
                                detectedCodec = "HEVC"
                            }
                        }
                        val codecId = stat.members["codecId"] as? String
                        if (codecId != null) {
                            val codecStat = report.statsMap[codecId]
                            val mime = codecStat?.members?.get("mimeType") as? String
                            if (mime != null && mime.startsWith("video/", ignoreCase = true)) {
                                detectedCodec = if (mime.contains("H264", ignoreCase = true) || mime.contains("avc", ignoreCase = true)) {
                                    "H.264"
                                } else if (mime.contains("H265", ignoreCase = true) || mime.contains("hevc", ignoreCase = true)) {
                                    "HEVC"
                                } else {
                                    mime.removePrefix("video/").uppercase(Locale.US)
                                }
                            }
                        }
                        (stat.members["frameWidth"] as? Number)?.let { txW = it.toInt() }
                        (stat.members["frameHeight"] as? Number)?.let { txH = it.toInt() }
                        (stat.members["framesEncoded"] as? Number)?.let { framesEncoded = it.toLong() }
                        (stat.members["bytesSent"] as? Number)?.let { bytesSent += it.toLong(); videoBytesSent += it.toLong() }
                        val frames = (stat.members["framesEncoded"] as? Number)?.toLong()
                        val qpSum = (stat.members["qpSum"] as? Number)?.toLong()
                        if (frames != null && qpSum != null && qpSum >= 0) qpSample = QpSample(stat.id, qpSum, frames)
                        (stat.members["qualityLimitationReason"] as? String)?.let { qualityLimitation = it }
                        (stat.members["qualityLimitationResolutionChanges"] as? Number)?.let { resolutionChanges = it.toInt() }
                        (stat.members["targetBitrate"] as? Number)?.let { videoTargetBps = it.toDouble() }
                        (stat.members["nackCount"] as? Number)?.let { nackCount = it.toLong() }
                        (stat.members["pliCount"] as? Number)?.let { pliCount = it.toLong() }
                    } else if (kind == "audio") {
                        (stat.members["bytesSent"] as? Number)?.let { bytesSent += it.toLong() }
                    }
                }
                "remote-inbound-rtp" -> {
                    if ((stat.members["kind"] as? String) == "video") {
                        (stat.members["fractionLost"] as? Number)?.let { sentVideoLossFraction = it.toDouble() }
                    }
                }
                "inbound-rtp" -> {
                    val kind = stat.members["kind"] as? String
                    if (kind == "video") {
                        decoderImpl = stat.members["decoderImplementation"] as? String ?: "unknown"
                        (stat.members["packetsReceived"] as? Number)?.let { videoPacketsRecv = it.toLong() }
                        (stat.members["packetsLost"] as? Number)?.let { videoPacketsLost = it.toLong() }
                        (stat.members["framesDecoded"] as? Number)?.let { framesDecoded = it.toLong() }
                        (stat.members["framesDropped"] as? Number)?.let { framesDropped = it.toLong() }
                        (stat.members["freezeCount"] as? Number)?.let { freezeCount = it.toInt() }
                        (stat.members["jitter"] as? Number)?.let { videoJitterSec = it.toDouble() }
                        (stat.members["frameWidth"] as? Number)?.let { rxW = it.toInt() }
                        (stat.members["frameHeight"] as? Number)?.let { rxH = it.toInt() }
                        (stat.members["bytesReceived"] as? Number)?.let { bytesRecv += it.toLong() }
                    } else if (kind == "audio") {
                        (stat.members["packetsReceived"] as? Number)?.let { audioPacketsRecv = it.toLong() }
                        (stat.members["packetsLost"] as? Number)?.let { audioPacketsLost = it.toLong() }
                        (stat.members["jitter"] as? Number)?.let { audioJitterSec = it.toDouble() }
                        (stat.members["bytesReceived"] as? Number)?.let { bytesRecv += it.toLong() }
                    }
                }
            }
        }

        // Hardware encoder check
        isHardwareEnc = encoderImpl != "unknown" &&
                        !encoderImpl.lowercase(Locale.US).startsWith("omx.google.") &&
                        !encoderImpl.lowercase(Locale.US).startsWith("c2.android.") &&
                        !encoderImpl.lowercase(Locale.US).contains("sw")

        // 3. Delta rate calculations (Mbps & FPS)
        val deltaBytesSent = if (hasPreviousSample && bytesSent >= lastBytesSent) bytesSent - lastBytesSent else 0L
        val deltaVideoBytesSent = if (hasPreviousSample && videoBytesSent >= lastVideoBytesSent) videoBytesSent - lastVideoBytesSent else 0L
        // Average QP over the last interval. qpSum is absent when the encoder's QP cannot be parsed.
        val previousQp = lastQpSample
        val avgQp = if (qpSample != null && previousQp != null && qpSample.streamId == previousQp.streamId &&
            hasPreviousSample && dtSec < 2 && qpSample.sum >= previousQp.sum && qpSample.frames > previousQp.frames) {
            (qpSample.sum - previousQp.sum).toDouble() / (qpSample.frames - previousQp.frames)
        } else -1.0
        lastQpSample = qpSample
        lastVideoBytesSent = videoBytesSent
        val deltaBytesRecv = if (hasPreviousSample && bytesRecv >= lastBytesRecv) bytesRecv - lastBytesRecv else 0L
        val deltaFramesEnc = if (hasPreviousSample && framesEncoded >= lastFramesEncoded) framesEncoded - lastFramesEncoded else 0L
        val deltaFramesDec = if (hasPreviousSample && framesDecoded >= lastFramesDecoded) framesDecoded - lastFramesDecoded else 0L

        val deltaVideoLost = if (hasPreviousSample && videoPacketsLost >= lastVideoPacketsLost) videoPacketsLost - lastVideoPacketsLost else 0L
        val deltaVideoRecv = if (hasPreviousSample && videoPacketsRecv >= lastVideoPacketsRecv) videoPacketsRecv - lastVideoPacketsRecv else 0L
        val deltaAudioLost = if (hasPreviousSample && audioPacketsLost >= lastAudioPacketsLost) audioPacketsLost - lastAudioPacketsLost else 0L
        val deltaAudioRecv = if (hasPreviousSample && audioPacketsRecv >= lastAudioPacketsRecv) audioPacketsRecv - lastAudioPacketsRecv else 0L

        lastBytesSent = bytesSent
        lastBytesRecv = bytesRecv
        lastFramesEncoded = framesEncoded
        lastFramesDecoded = framesDecoded
        lastVideoPacketsLost = videoPacketsLost
        lastVideoPacketsRecv = videoPacketsRecv
        lastAudioPacketsLost = audioPacketsLost
        lastAudioPacketsRecv = audioPacketsRecv

        val txMbps = (deltaBytesSent * 8.0) / (1_000_000.0 * dtSec)
        val rxMbps = (deltaBytesRecv * 8.0) / (1_000_000.0 * dtSec)
        val txFps = deltaFramesEnc / dtSec
        val rxFps = deltaFramesDec / dtSec

        val videoTotal = deltaVideoLost + deltaVideoRecv
        val videoLossPct = if (videoTotal > 0) (deltaVideoLost.toDouble() / videoTotal.toDouble()) * 100.0 else 0.0

        val audioTotal = deltaAudioLost + deltaAudioRecv
        val audioLossPct = if (audioTotal > 0) (deltaAudioLost.toDouble() / audioTotal.toDouble()) * 100.0 else 0.0

        // 4. System thermals (from ThermalMonitor, which already tracks them) & memory
        val thermalStatusText = thermalText(thermalStatus)

        val memoryPssMb = try {
            val runtime = Runtime.getRuntime()
            ((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)).toInt()
        } catch (_: Throwable) {
            0
        }

        return Snapshot(
            path = selectedPath,
            rttMs = rttMs,
            bweKbps = availableOutgoingKbps ?: 0,
            txVideoMbps = txMbps,
            rxVideoMbps = rxMbps,
            videoLossPct = videoLossPct,
            audioLossPct = audioLossPct,
            videoJitterMs = (videoJitterSec * 1000).toInt(),
            audioJitterMs = (audioJitterSec * 1000).toInt(),
            videoCodec = detectedCodec,
            encoderImpl = encoderImpl,
            isHardwareEnc = isHardwareEnc,
            txResolution = if (txW > 0 && txH > 0) "${txW}x${txH}" else "Unknown",
            txFps = txFps,
            rxResolution = if (rxW > 0 && rxH > 0 && framesDecoded > 0) "${rxW}x${rxH}" else "Unknown",
            rxFps = rxFps,
            receivedVideoPackets = videoPacketsRecv,
            receivedAudioPackets = audioPacketsRecv,
            decodedVideoFrames = framesDecoded,
            decoderImpl = decoderImpl,
            transportState = transportState,
            dtlsCipher = dtlsCipher,
            srtpCipher = srtpCipher,
            framesDropped = framesDropped,
            freezeCount = freezeCount,
            thermalStatus = thermalStatusText,
            memoryPssMb = memoryPssMb,
            qualityLimitation = qualityLimitation,
            resolutionChanges = resolutionChanges,
            avgQp = avgQp,
            videoTxKbps = ((deltaVideoBytesSent * 8.0) / (1000.0 * dtSec)).toInt(),
            videoTargetKbps = (videoTargetBps / 1000.0).toInt(),
            sentVideoLossPct = if (sentVideoLossFraction >= 0) sentVideoLossFraction * 100.0 else -1.0,
            nackCount = nackCount,
            pliCount = pliCount,
            localNetworkType = localNetworkType,
            localCandidateType = localCandidateType,
            remoteCandidateType = remoteCandidateType,
            availableOutgoingKbps = availableOutgoingKbps,
            timestampMs = System.currentTimeMillis()
        )

    }

    /** Publishes an accepted sample, feeds the watchdog, and writes the 10-second log. Runs on the UI thread. */
    fun applySample(snapshot: Snapshot, watchdog: MediaWatchdog, secondsCount: Int) {
        latestSnapshot = snapshot
        watchdog.onStatsSample(
            audioPacketsReceived = snapshot.receivedAudioPackets,
            videoPacketsReceived = snapshot.receivedVideoPackets,
            framesDecoded = snapshot.decodedVideoFrames,
            estimatedBandwidthKbps = snapshot.bweKbps
        )

        // Periodic 10-second compact logging
        if (secondsCount > 0 && secondsCount % 10 == 0) {
            val txKbps = (snapshot.txVideoMbps * 1000).toLong()
            val rxKbps = (snapshot.rxVideoMbps * 1000).toLong()
            com.directvc.log.DeviceLog.logStatsSummary(txKbps, rxKbps, snapshot.txFps, snapshot.rxFps)
            com.directvc.log.DeviceLog.logReceivePipeline(
                snapshot.receivedVideoPackets, snapshot.decodedVideoFrames, snapshot.decoderImpl,
                snapshot.rttMs, snapshot.bweKbps, snapshot.videoLossPct, snapshot.audioLossPct
            )
        }
    }

    private fun thermalText(status: Int?): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "NORMAL (0)"
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT (1)"
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE (2)"
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE (3)"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL (4)"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY (5)"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN (6)"
        else -> "NORMAL"
    }

    fun formatTelemetryText(snapshot: Snapshot): String {
        return buildString {
            append("======================================================\n")
            append("1. PATH & CONNECTION (Direct vs Relay Check)\n")
            append("   Path: ").append(snapshot.path).append("\n")
            append("   Latency (RTT): ").append(snapshot.rttMs).append(" ms\n")
            append("   Transport Status: ").append(snapshot.transportState).append("\n\n")

            append("2. NETWORK QUALITY (Packet Loss & Throughput)\n")
            append(String.format(Locale.US, "   Bitrate: Tx %.2f Mbps | Rx %.2f Mbps\n", snapshot.txVideoMbps, snapshot.rxVideoMbps))
            append(String.format(Locale.US, "   Packet Loss: Video %.1f%% | Audio %.1f%%\n", snapshot.videoLossPct, snapshot.audioLossPct))
            append("   Jitter: Video ").append(snapshot.videoJitterMs).append(" ms | Audio ").append(snapshot.audioJitterMs).append(" ms\n\n")

            append("3. VIDEO PIPELINE (Hardware Codec Verification)\n")
            append("   Codec: ").append(snapshot.videoCodec).append(" (").append(snapshot.encoderImpl).append(") [HW: ").append(if (snapshot.isHardwareEnc) "YES" else "NO").append("]\n")
            append(String.format(Locale.US, "   Outgoing: %s @ %.1f fps\n", snapshot.txResolution, snapshot.txFps))
            append(String.format(Locale.US, "   Incoming: %s @ %.1f fps\n", snapshot.rxResolution, snapshot.rxFps))
            append("   Limit: ").append(qualityLine(snapshot)).append("\n")
            cameraQualityLine(snapshot)?.let { append("   Camera target: ").append(it).append("\n") }
            append("   Receive: ").append(when {
                snapshot.receivedVideoPackets == 0L -> "No video packets received"
                snapshot.decodedVideoFrames == 0L -> "Packets arriving; no decoded frames"
                snapshot.rxFps == 0.0 -> "No new decoded frames"
                else -> "Decoding video"
            }).append("\n")
            append("   Decoder: ").append(snapshot.decoderImpl).append("\n")
            append("   Health: ").append(snapshot.framesDropped).append(" dropped | ").append(snapshot.freezeCount).append(" freezes\n\n")

            append("4. THERMAL & STABILITY (SD 8 Gen 2/3 Heat Check)\n")
            append("   Thermals: ").append(snapshot.thermalStatus).append("\n")
            append("   Java heap: ").append(snapshot.memoryPssMb).append(" MB\n\n")

            append("5. SECURITY & CIPHER VERIFICATION\n")
            append("   Media Security: ").append(snapshot.srtpCipher).append("\n")
            append("   DTLS Cipher: ").append(snapshot.dtlsCipher).append("\n")
            append("   Signaling Security: Ephemeral X25519 + AES-256-GCM\n")
            append("======================================================")
        }
    }

    /** One-line encoder summary (plan §9), e.g. `bandwidth · QP 31 · video 1.12/1.20 Mbps · wifi/host`. */
    fun qualityLine(s: Snapshot): String {
        val qp = if (s.avgQp >= 0) String.format(Locale.US, "QP %.0f", s.avgQp) else "QP n/a"
        val video = String.format(Locale.US, "video %.2f/%.2f Mbps", s.videoTxKbps / 1000.0, s.videoTargetKbps / 1000.0)
        return "${s.qualityLimitation} · $qp · $video · ${s.localNetworkType}/${s.localCandidateType}"
    }

    fun cameraQualityLine(s: Snapshot): String? = s.cameraQuality?.let { quality ->
        val cap = quality.debugCapKbps?.let { " · test cap $it kbps" }.orEmpty()
        "${quality.mode} · ${quality.rung.height}p${quality.rung.fps} · ${quality.reason} · climb ${quality.climbWaitSeconds} s$cap"
    }

    /** Colours for [formatStyled]; [column] is where values start (px). */
    data class Palette(val label: Int, val value: Int, val heading: Int, val good: Int, val warn: Int, val bad: Int, val column: Int)

    /** Readable on-screen version: summary chips, sections, label/value columns, colour only for health. */
    fun formatStyled(s: Snapshot, p: Palette): CharSequence {
        val out = android.text.SpannableStringBuilder()
        fun styled(text: String, vararg spans: Any) {
            val start = out.length
            out.append(text)
            spans.forEach { out.setSpan(it, start, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        fun color(c: Int) = android.text.style.ForegroundColorSpan(c)
        fun grade(good: Boolean, ok: Boolean) = if (good) p.good else if (ok) p.warn else p.bad
        fun heading(title: String) {
            out.append("\n")
            styled(title, color(p.heading), android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                android.text.style.RelativeSizeSpan(0.85f))
            out.append("\n")
        }
        fun row(label: String, value: String, valueColor: Int = p.value) {
            styled(label, color(p.label)); out.append('\t'); styled(value, color(valueColor)); out.append('\n')
        }
        fun chip(text: String, c: Int) { styled("● ", color(c)); styled("$text    ", color(p.value)) }
        fun fps(v: Double) = String.format(Locale.US, "%.0f fps", v)
        fun cipher(v: String) = v.removePrefix("TLS_").replace("_WITH_", " ").replace('_', ' ')

        val loss = maxOf(s.videoLossPct, s.audioLossPct)
        val connected = s.transportState == "CONNECTED"
        styled("Live · updates every second\n\n", color(p.label))
        when {
            s.path.contains("DIRECT") -> chip("Direct", p.good)
            s.path.contains("RELAY") -> chip("Relay", p.warn)
            else -> chip("No path yet", p.label)
        }
        if (connected) chip(when {
            s.rttMs < 150 && loss < 2 -> "Good quality"
            s.rttMs < 300 && loss < 5 -> "Fair quality"
            else -> "Poor quality"
        }, grade(s.rttMs < 150 && loss < 2, s.rttMs < 300 && loss < 5))
        chip(if (s.isHardwareEnc) "HW video" else "SW video", if (s.isHardwareEnc) p.good else p.warn)
        out.append("\n")

        heading("CONNECTION")
        row("Path", s.path.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) })
        row("Latency", "${s.rttMs} ms", grade(s.rttMs < 150, s.rttMs < 300))
        row("Status", s.transportState.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }, if (connected) p.good else p.warn)
        heading("NETWORK")
        row("Bitrate", String.format(Locale.US, "↑ %.2f  ↓ %.2f Mbps", s.txVideoMbps, s.rxVideoMbps))
        row("Packet loss", String.format(Locale.US, "video %.1f%% · audio %.1f%%", s.videoLossPct, s.audioLossPct), grade(loss < 2, loss < 5))
        row("Jitter", "video ${s.videoJitterMs} · audio ${s.audioJitterMs} ms")
        heading("VIDEO")
        row("Codec", "${s.videoCodec} · ${if (s.isHardwareEnc) "hardware" else "software"}")
        row("Sending", "${s.txResolution} · ${fps(s.txFps)}", grade(s.txFps >= 24, s.txFps >= 12))
        cameraQualityLine(s)?.let { row("Camera target", it) }
        row("Receiving", "${s.rxResolution} · ${fps(s.rxFps)}", grade(s.rxFps >= 24, s.rxFps >= 12))
        row("Limit", qualityLine(s), when (s.qualityLimitation) { "none" -> p.good; "bandwidth", "cpu" -> p.warn; else -> p.value })
        row("Encoder", s.encoderImpl)
        row("Decoder", s.decoderImpl)
        row("Health", "${s.framesDropped} dropped · ${s.freezeCount} freezes", grade(s.freezeCount == 0, s.freezeCount < 3))
        heading("DEVICE")
        row("Thermal", s.thermalStatus.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) },
            grade(s.thermalStatus.startsWith("NORMAL") || s.thermalStatus.startsWith("NONE"), s.thermalStatus.startsWith("LIGHT") || s.thermalStatus.startsWith("MODERATE")))
        row("Memory", "${s.memoryPssMb} MB")
        heading("SECURITY")
        row("Media", cipher(s.srtpCipher))
        row("DTLS", cipher(s.dtlsCipher))
        row("Signaling", "X25519 + AES-256-GCM")
        out.setSpan(android.text.style.TabStopSpan.Standard(p.column), 0, out.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return out
    }
}
