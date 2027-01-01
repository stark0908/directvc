package com.directvc.call

/** Settings of every direct connection. Both apps give them to their own WebRTC library. */
object ConnectionConfig {
    /** They only tell a device its own public address; no call goes through them. */
    val STUN_SERVERS = listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302")
    const val FIELD_TRIALS = "WebRTC-StunKeepAliveIntervalMs/5000/WebRTC-Audio-Red-Send/Enabled/WebRTC-Audio-Red-Receive/Enabled/"
    const val CANDIDATE_POOL_SIZE = 2
    const val MAX_IPV6_NETWORKS = 5
    const val RECEIVING_TIMEOUT_MS = 2_500
    const val BACKUP_PING_INTERVAL_MS = 2_000
    /** Sound is kept when the line is too slow for both. */
    const val AUDIO_PRIORITY = 2.0
}
