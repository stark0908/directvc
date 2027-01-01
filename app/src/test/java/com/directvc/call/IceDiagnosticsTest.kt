package com.directvc.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class IceDiagnosticsTest {
    @Test fun handoverDiagnosticsSeparateSelectedCellularFromCheckedBackupPairs() {
        fun stat(type: String, id: String, vararg members: Pair<String, Any>) =
            RTCStats(0, type, id, members.toMap())
        val paths = listOf(
            stat("candidate-pair", "wifiPair", "localCandidateId" to "wifi", "state" to "succeeded"),
            stat("candidate-pair", "cellPair", "localCandidateId" to "cell", "state" to "succeeded"),
            stat("candidate-pair", "cellChecking", "localCandidateId" to "cell", "state" to "in-progress"),
            stat("local-candidate", "wifi", "networkType" to "wifi", "address" to "192.0.2.1"),
            stat("local-candidate", "cell", "networkType" to "cellular", "address" to "192.0.2.2")
        )
        fun sample(selected: String) = IceDiagnostics.handoverPath(RTCStatsReport(0,
            (paths + stat("transport", "transport", "selectedCandidatePairId" to selected)).associateBy { it.id }).shared())

        assertEquals(IceDiagnostics.HandoverPath("WIFI", 2, 1), sample("wifiPair"))
        assertEquals(IceDiagnostics.HandoverPath("CELLULAR", 1, 0), sample("cellPair"))
        assertFalse(sample("wifiPair").toString().contains("192.0.2."))
    }

    @Test
    fun candidateParserKeepsOnlyTypeProtocolAndAddressFamily() {
        val parsed = IceDiagnostics.parseCandidate(
            "candidate:7 1 udp 2122260223 192.0.2.10 54000 typ srflx raddr 10.0.0.4 rport 4000"
        )
        assertEquals("SRFLX", parsed.type)
        assertEquals("UDP", parsed.protocol)
        assertEquals("IPV4", parsed.addressFamily)
        assertFalse(parsed.toString().contains("192.0.2.10"))
        assertFalse(parsed.toString().contains("10.0.0.4"))
    }

    @Test
    fun failedPairSummaryReportsChecksButNeverAddresses() {
        fun stat(type: String, id: String, vararg members: Pair<String, Any>) =
            RTCStats(0, type, id, members.toMap())

        val report = RTCStatsReport(0, listOf(
            stat("candidate-pair", "pair",
                "state" to "failed", "nominated" to false,
                "requestsSent" to 8L, "responsesReceived" to 0L,
                "requestsReceived" to 0L, "responsesSent" to 0L,
                "localCandidateId" to "local", "remoteCandidateId" to "remote"),
            stat("local-candidate", "local",
                "candidateType" to "srflx", "protocol" to "udp",
                "networkType" to "cellular", "address" to "198.51.100.20"),
            stat("remote-candidate", "remote",
                "candidateType" to "host", "protocol" to "udp",
                "networkType" to "wifi", "address" to "203.0.113.4")
        ).associateBy { it.id })

        val summary = IceDiagnostics.summarizeFailedPairs(report.shared())
        assertTrue(summary.contains("pair_state=FAILED"))
        assertTrue(summary.contains("checks_sent=8"))
        assertTrue(summary.contains("responses_received=0"))
        assertTrue(summary.contains("local_network=CELLULAR"))
        assertTrue(summary.contains("remote_type=HOST"))
        assertFalse(summary.contains("198.51.100.20"))
        assertFalse(summary.contains("203.0.113.4"))
    }
}
