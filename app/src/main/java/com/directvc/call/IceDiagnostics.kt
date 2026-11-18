package com.directvc.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.webrtc.RTCStatsReport
import java.util.Locale

data class IceCandidateDescriptor(
    val type: String,
    val protocol: String,
    val addressFamily: String
)

/** Address-free ICE details suitable for device logs and shared diagnostics. */
object IceDiagnostics {
    private val ipv4Address = Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")

    internal data class HandoverPath(val selected: String, val cellularBackups: Int, val succeededBackups: Int)

    internal fun handoverPath(report: RTCStatsReport): HandoverPath {
        val stats = report.statsMap
        fun localNetwork(pair: org.webrtc.RTCStats?): String {
            val local = pair?.members?.get("localCandidateId") as? String
            return allowed(stats[local]?.members?.get("networkType") as? String ?: "", NETWORK_TYPES)
        }
        val selected = stats.values.firstNotNullOfOrNull { stat ->
            if (stat.type == "transport") stat.members["selectedCandidatePairId"] as? String else null
        }
        val backups = stats.values.filter { it.type == "candidate-pair" && it.id != selected && localNetwork(it) == "CELLULAR" }
        return HandoverPath(localNetwork(stats[selected]), backups.size,
            backups.count { it.members["state"] == "succeeded" })
    }

    fun parseCandidate(candidateSdp: String): IceCandidateDescriptor {
        val fields = candidateSdp.removePrefix("a=").trim().split(Regex("\\s+"))
        val typeAt = fields.indexOf("typ")
        val candidateType = fields.getOrNull(typeAt + 1).orEmpty()
        val protocol = fields.getOrNull(2).orEmpty()
        val address = fields.getOrNull(4).orEmpty()
        return IceCandidateDescriptor(
            type = allowed(candidateType, setOf("host", "srflx", "prflx", "relay")),
            protocol = allowed(protocol, setOf("udp", "tcp", "ssltcp")),
            addressFamily = when {
                address.contains(':') -> "IPV6"
                ipv4Address.matches(address) -> "IPV4"
                address.endsWith(".local", ignoreCase = true) -> "MDNS"
                address.isNotBlank() -> "OTHER"
                else -> "UNKNOWN"
            }
        )
    }

    /** Reports the most relevant candidate pair without exposing candidate addresses. */
    fun summarizeFailedPairs(report: RTCStatsReport): String {
        val pairs = report.statsMap.values.filter { it.type == "candidate-pair" }
        if (pairs.isEmpty()) return "pairs=0"

        val pair = pairs.maxWithOrNull(
            compareBy<org.webrtc.RTCStats> { it.members["nominated"] == true }
                .thenBy { (it.members["requestsSent"] as? Number)?.toLong() ?: 0L }
        ) ?: return "pairs=0"
        val localId = pair.members["localCandidateId"] as? String
        val remoteId = pair.members["remoteCandidateId"] as? String
        val local = localId?.let(report.statsMap::get)
        val remote = remoteId?.let(report.statsMap::get)

        fun member(stat: org.webrtc.RTCStats?, key: String, allowedValues: Set<String>): String =
            allowed(stat?.members?.get(key)?.toString().orEmpty(), allowedValues)

        val requestsSent = (pair.members["requestsSent"] as? Number)?.toLong() ?: 0L
        val responsesReceived = (pair.members["responsesReceived"] as? Number)?.toLong() ?: 0L
        val requestsReceived = (pair.members["requestsReceived"] as? Number)?.toLong() ?: 0L
        val responsesSent = (pair.members["responsesSent"] as? Number)?.toLong() ?: 0L
        val state = allowed(pair.members["state"]?.toString().orEmpty(), setOf("frozen", "waiting", "inprogress", "failed", "succeeded"))
        val nominated = pair.members["nominated"] == true

        return "pairs=${pairs.size} pair_state=$state nominated=$nominated checks_sent=$requestsSent " +
            "responses_received=$responsesReceived checks_received=$requestsReceived responses_sent=$responsesSent " +
            "local_type=${member(local, "candidateType", CANDIDATE_TYPES)} " +
            "local_protocol=${member(local, "protocol", PROTOCOLS)} " +
            "local_network=${member(local, "networkType", NETWORK_TYPES)} " +
            "remote_type=${member(remote, "candidateType", CANDIDATE_TYPES)} " +
            "remote_protocol=${member(remote, "protocol", PROTOCOLS)} " +
            "remote_network=${member(remote, "networkType", NETWORK_TYPES)}"
    }

    fun activeNetworkType(context: Context): String {
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
            when {
                capabilities == null -> "NONE"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "OTHER"
            }
        } catch (_: Throwable) {
            "UNKNOWN"
        }
    }

    private fun allowed(value: String, values: Set<String>): String =
        value.lowercase(Locale.US).takeIf(values::contains)?.uppercase(Locale.US) ?: "UNKNOWN"

    private val CANDIDATE_TYPES = setOf("host", "srflx", "prflx", "relay")
    private val PROTOCOLS = setOf("udp", "tcp", "ssltcp")
    private val NETWORK_TYPES = setOf("wifi", "cellular", "ethernet", "vpn", "unknown")
}
