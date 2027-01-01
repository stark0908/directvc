package com.directvc.call

import org.webrtc.PeerConnection

internal fun createCallIceConfig(iceServers: List<PeerConnection.IceServer>): PeerConnection.RTCConfiguration =
    PeerConnection.RTCConfiguration(iceServers).apply {
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        iceCandidatePoolSize = ConnectionConfig.CANDIDATE_POOL_SIZE
        disableIPv6OnWifi = false
        maxIPv6Networks = ConnectionConfig.MAX_IPV6_NETWORKS
        iceConnectionReceivingTimeout = ConnectionConfig.RECEIVING_TIMEOUT_MS
        iceBackupCandidatePairPingInterval = ConnectionConfig.BACKUP_PING_INTERVAL_MS
        tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
    }
