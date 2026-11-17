package com.directvc.call

import org.webrtc.PeerConnection

private const val ICE_RECEIVING_TIMEOUT_MS = 2_500

internal fun createCallIceConfig(iceServers: List<PeerConnection.IceServer>): PeerConnection.RTCConfiguration =
    PeerConnection.RTCConfiguration(iceServers).apply {
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        iceCandidatePoolSize = 2
        disableIPv6OnWifi = false
        maxIPv6Networks = 5
        iceConnectionReceivingTimeout = ICE_RECEIVING_TIMEOUT_MS
        iceBackupCandidatePairPingInterval = 2_000
        tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
    }
