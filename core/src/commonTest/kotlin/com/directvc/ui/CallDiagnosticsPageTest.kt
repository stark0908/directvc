package com.directvc.ui

import com.directvc.ui.CallDiagnosticsPage.Tone
import kotlin.test.Test
import kotlin.test.assertEquals

class CallDiagnosticsPageTest {
    private fun row(s: CallDiagnosticsCollector.Snapshot, label: String) =
        CallDiagnosticsPage.of(s).sections.flatMap { it.rows }.single { it.label == label }

    @Test fun aGoodCall() {
        val s = CallDiagnosticsCollector.Snapshot(path = "DIRECT P2P", transportState = "CONNECTED", rttMs = 40, isHardwareEnc = true, txFps = 29.6,
            txResolution = "960x540", txVideoMbps = 1.234, dtlsCipher = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384")
        assertEquals(listOf("Direct", "Good quality", "HW video"), CallDiagnosticsPage.of(s).chips.map { it.text })
        assertEquals(CallDiagnosticsPage.Row("Sending", "960x540 · 30 fps", Tone.GOOD), row(s, "Sending"))
        assertEquals("↑ 1.23  ↓ 0.00 Mbps", row(s, "Bitrate").value)
        assertEquals("ECDHE ECDSA AES 256 GCM SHA384", row(s, "DTLS").value)
    }

    @Test fun troubleIsMarked() {
        val s = CallDiagnosticsCollector.Snapshot(path = "TURN RELAY", transportState = "CONNECTED", rttMs = 200, videoLossPct = 9.0, freezeCount = 2)
        assertEquals(listOf(Tone.WARN, Tone.BAD, Tone.WARN), CallDiagnosticsPage.of(s).chips.map { it.tone })
        assertEquals(Tone.WARN, row(s, "Latency").tone)
        assertEquals(Tone.BAD, row(s, "Packet loss").tone)
        assertEquals(Tone.WARN, row(s, "Health").tone)
    }

    @Test fun encodersInTheProcessorAreNotCalledHardware() {
        listOf("video-chip", "c2.qti.hevc.encoder", "OMX.qcom.video.encoder.avc").forEach { assertEquals(true, CallDiagnosticsCollector.isHardwareEncoder(it), it) }
        listOf("unknown", "OpenH264", "libvpx", "c2.android.avc.encoder", "OMX.google.h264.encoder").forEach { assertEquals(false, CallDiagnosticsCollector.isHardwareEncoder(it), it) }
    }

    @Test fun nothingIsClaimedBeforeACall() =
        assertEquals(listOf("No path yet", "SW video"), CallDiagnosticsPage.of(CallDiagnosticsCollector.Snapshot()).chips.map { it.text })
}
