package com.directvc.ui

import com.directvc.call.shared
import android.os.PowerManager
import com.directvc.call.MediaWatchdog
import com.directvc.call.MediaWatchdogListener
import com.directvc.media.QualityRung
import com.directvc.media.VideoQualityMode
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class CallDiagnosticsCollectorTest {
    private var bandwidthPaused = false
    private var audioLost = 0
    private lateinit var watchdog: MediaWatchdog

    @Before
    fun setUp() {
        CallDiagnosticsCollector.resetCounters()
        CallDiagnosticsCollector.clearSnapshot()
        watchdog = MediaWatchdog(object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() { audioLost++ }
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() { bandwidthPaused = true }
            override fun onBandwidthRecoveredResumeVideo() {}
        })
    }

    private fun stat(type: String, id: String, vararg members: Pair<String, Any>) =
        RTCStats(0, type, id, members.toMap())

    private fun sample(now: Long, vararg stats: RTCStats): CallDiagnosticsCollector.Snapshot =
        CallDiagnosticsCollector.parse(RTCStatsReport(0, stats.associateBy { it.id }).shared(), null, now)
            .also { CallDiagnosticsCollector.applySample(it, watchdog, 1) }

    @Test
    fun missingStatsDoNotInventResolutionTransportOrCiphers() {
        val snapshot = sample(1000)
        assertEquals("Unknown", snapshot.rxResolution)
        assertEquals("Unknown", snapshot.txResolution)
        val text = CallDiagnosticsCollector.formatTelemetryText(snapshot)
        assertTrue(text.contains("Incoming: Unknown @ 0.0 fps"))
        assertTrue(text.contains("No video packets received"))
        assertTrue(text.contains("Transport Status: UNKNOWN"))
        assertTrue(text.contains("Media Security: unknown"))
        assertFalse(text.contains("1920x1080"))
        assertFalse(text.contains("MB PSS"))
    }

    @Test
    fun packetsWithoutDecodedFramesDoNotClaim1080pOrHealthyVideo() {
        val snapshot = sample(1000, stat("inbound-rtp", "video", "kind" to "video",
            "packetsReceived" to 100L, "framesDecoded" to 0L))
        assertEquals("Unknown", snapshot.rxResolution)
        assertEquals(100L, snapshot.receivedVideoPackets)
        assertTrue(CallDiagnosticsCollector.formatTelemetryText(snapshot)
            .contains("Packets arriving; no decoded frames"))
    }

    @Test
    fun firstDecodedFramesAfterZeroAreIncludedInFps() {
        sample(1000, stat("inbound-rtp", "video", "kind" to "video", "framesDecoded" to 0L))
        val snapshot = sample(2000, stat("inbound-rtp", "video", "kind" to "video",
            "framesDecoded" to 30L, "packetsReceived" to 300L,
            "frameWidth" to 640, "frameHeight" to 480, "decoderImplementation" to "c2.qti.hevc.decoder"))
        assertEquals(30.0, snapshot.rxFps, 0.001)
        assertEquals("640x480", snapshot.rxResolution)
        assertEquals("c2.qti.hevc.decoder", snapshot.decoderImpl)
    }

    @Test
    fun packetLossStartingFromZeroIsMeasured() {
        sample(1000, stat("inbound-rtp", "video", "kind" to "video",
            "packetsReceived" to 0L, "packetsLost" to 0L))
        val snapshot = sample(2000, stat("inbound-rtp", "video", "kind" to "video",
            "packetsReceived" to 3L, "packetsLost" to 97L))
        assertEquals(97.0, snapshot.videoLossPct, 0.001)
    }

    @Test
    fun counterResetDoesNotProduceNegativeRates() {
        sample(1000, stat("inbound-rtp", "video", "kind" to "video",
            "framesDecoded" to 300L, "bytesReceived" to 1000000L))
        val snapshot = sample(2000, stat("inbound-rtp", "video", "kind" to "video",
            "framesDecoded" to 1L, "bytesReceived" to 1000L))
        assertEquals(0.0, snapshot.rxFps, 0.001)
        assertEquals(0.0, snapshot.rxVideoMbps, 0.001)
    }

    @Test
    fun highSendingRateCannotHideLowBandwidthEstimate() {
        sample(1000, stat("outbound-rtp", "out", "kind" to "video", "bytesSent" to 1000L))
        val snapshot = sample(2000,
            stat("outbound-rtp", "out", "kind" to "video", "bytesSent" to 1001000L),
            stat("transport", "transport", "selectedCandidatePairId" to "pair", "dtlsState" to "connected"),
            stat("candidate-pair", "pair", "availableOutgoingBitrate" to 200000.0))
        assertEquals(8.0, snapshot.txVideoMbps, 0.001)
        assertEquals(200, snapshot.bweKbps)
        assertTrue("Pause video using estimated capacity, not bytes queued for sending", bandwidthPaused)
    }

    @Test fun missingBandwidthAndReportedZeroAreDifferentLadderInputs() {
        val transport = stat("transport", "transport", "selectedCandidatePairId" to "pair")
        assertNull(sample(1_000, transport, stat("candidate-pair", "pair")).availableOutgoingKbps)
        assertEquals(0, sample(2_000, transport,
            stat("candidate-pair", "pair", "availableOutgoingBitrate" to 0.0)).availableOutgoingKbps)
    }

    @Test fun qpRequiresTwoAdjacentReportsFromTheSameStream() {
        fun outbound(id: String, frames: Long, qpSum: Long) =
            stat("outbound-rtp", id, "kind" to "video", "framesEncoded" to frames, "qpSum" to qpSum)
        assertEquals(-1.0, sample(1_000, outbound("a", 30, 1_200)).avgQp, 0.0)
        assertEquals(36.0, sample(2_000, outbound("a", 60, 2_280)).avgQp, 0.0)
        assertEquals(-1.0, sample(3_000).avgQp, 0.0)
        assertEquals(-1.0, sample(4_000, outbound("a", 90, 3_360)).avgQp, 0.0)
        assertEquals(-1.0, sample(5_000, outbound("b", 100, 4_000)).avgQp, 0.0)
        assertEquals(-1.0, sample(7_000, outbound("b", 130, 5_080)).avgQp, 0.0)
    }

    @Test fun diagnosticsShowTheRequestedRungBesideActualOutput() {
        sample(1_000, stat("outbound-rtp", "out", "kind" to "video", "frameWidth" to 1280, "frameHeight" to 720))
        CallDiagnosticsCollector.publishCameraQuality(CallDiagnosticsCollector.CameraQuality(
            VideoQualityMode.HD, QualityRung.P360_30, "net", 10
        ))
        val text = CallDiagnosticsCollector.formatTelemetryText(CallDiagnosticsCollector.latestSnapshot)
        assertTrue(text.contains("Outgoing: 1280x720"))
        assertTrue(text.contains("Camera target: HD · 360p30 · net · climb 10 s"))
    }

    @Test fun resettingTheQpBaselineInvalidatesOnlyTheNextDelta() {
        fun outbound(frames: Long, qpSum: Long) =
            stat("outbound-rtp", "a", "kind" to "video", "framesEncoded" to frames, "qpSum" to qpSum)
        sample(1_000, outbound(30, 900))
        assertEquals(30.0, sample(2_000, outbound(60, 1_800)).avgQp, 0.0)
        CallDiagnosticsCollector.resetQpBaseline()
        assertEquals(-1.0, sample(3_000, outbound(90, 3_000)).avgQp, 0.0)
        assertEquals(32.0, sample(4_000, outbound(120, 3_960)).avgQp, 0.0)
    }

    private fun callStats() = arrayOf(
        stat("inbound-rtp", "video", "kind" to "video", "packetsReceived" to 300L, "framesDecoded" to 30L,
            "frameWidth" to 1280, "frameHeight" to 720, "bytesReceived" to 500000L),
        stat("inbound-rtp", "audio", "kind" to "audio", "packetsReceived" to 50L, "bytesReceived" to 4000L),
        stat("transport", "transport", "selectedCandidatePairId" to "pair", "dtlsState" to "connected"),
        stat("candidate-pair", "pair", "availableOutgoingBitrate" to 2_000_000.0, "currentRoundTripTime" to 0.05))

    @Test
    fun splitParseMatchesTheCombinedPath() {
        val stats = callStats()
        val combined = sample(1000, *stats)
        CallDiagnosticsCollector.resetCounters()
        val published = CallDiagnosticsCollector.latestSnapshot
        val split = CallDiagnosticsCollector.parse(RTCStatsReport(0, stats.associateBy { it.id }).shared(), null, 1000)
        assertSame(published, CallDiagnosticsCollector.latestSnapshot)
        assertEquals(combined.copy(timestampMs = 0), split.copy(timestampMs = 0))
        assertEquals(50L, split.receivedAudioPackets)
        CallDiagnosticsCollector.applySample(split, watchdog, 1)
        assertEquals(split, CallDiagnosticsCollector.latestSnapshot)
    }

    @Test
    fun onlyApplySampleFeedsTheWatchdog() {
        val snapshot = CallDiagnosticsCollector.parse(RTCStatsReport(0, callStats().associateBy { it.id }).shared(), null, 1000)
        repeat(10) { CallDiagnosticsCollector.parse(RTCStatsReport(0, callStats().associateBy { it.id }).shared(), null, 2000L + it) }
        assertEquals("Reading a report must not drive the watchdog", 0, audioLost)
        CallDiagnosticsCollector.applySample(snapshot, watchdog, 1) // first audio seen
        repeat(3) { CallDiagnosticsCollector.applySample(snapshot, watchdog, 2 + it) } // 3 s without new audio
        assertEquals("Audio loss must still trigger a reconnect", 1, audioLost)
    }

    @Test
    fun thermalStatusComesFromTheMonitor() {
        assertEquals("NORMAL", CallDiagnosticsCollector.parse(RTCStatsReport(0, emptyMap()).shared(), null, 1000).thermalStatus)
        assertEquals("SEVERE (3)", CallDiagnosticsCollector.parse(RTCStatsReport(0, emptyMap()).shared(),
            PowerManager.THERMAL_STATUS_SEVERE, 2000).thermalStatus)
        assertEquals("NORMAL (0)", CallDiagnosticsCollector.parse(RTCStatsReport(0, emptyMap()).shared(),
            PowerManager.THERMAL_STATUS_NONE, 3000).thermalStatus)
    }
}
