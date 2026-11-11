package com.directvc.ui

/** Peer facts survive screen reconstruction and recovery; reset only on call cleanup. */
data class PeerMediaFacts(
    val cameraOn: Boolean = true,
    val micMuted: Boolean = false,
    val audioPaused: Boolean = false,
    val videoPaused: Boolean = false
) {
    fun applyTo(screen: UiState.InCall): UiState.InCall = screen.copy(
        isRemoteCameraOff = !cameraOn,
        isRemoteMicMuted = micMuted,
        isRemoteOnHold = audioPaused,
        isRemoteVideoPaused = videoPaused
    )
}
