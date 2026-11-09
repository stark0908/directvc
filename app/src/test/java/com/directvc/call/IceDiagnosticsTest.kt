package com.directvc.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class IceDiagnosticsTest {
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

        val summary = IceDiagnostics.summarizeFailedPairs(report)
        assertTrue(summary.contains("pair_state=FAILED"))
        assertTrue(summary.contains("checks_sent=8"))
        assertTrue(summary.contains("responses_received=0"))
        assertTrue(summary.contains("local_network=CELLULAR"))
        assertTrue(summary.contains("remote_type=HOST"))
        assertFalse(summary.contains("198.51.100.20"))
        assertFalse(summary.contains("203.0.113.4"))
    }
}
