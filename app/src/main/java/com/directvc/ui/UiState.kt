package com.directvc.ui

sealed class UiState {

    // 1. Android OS Permission Gate
    data class PermissionRequired(
        val deniedPermissions: List<String>,
        val isPermanentlyDenied: Boolean = false
    ) : UiState()

    // 2. One-Time Cryptographic Pairing Setup
    sealed class Pairing : UiState() {
        object EnterAddress : Pairing()
        object Connecting : Pairing()
        object WaitingForPeer : Pairing()
        object ExchangingCodes : Pairing()
        object Confirming : Pairing()
        object WindowClosed : Pairing()
        object ServerUnreachable : Pairing()
        data class CompareCode(val code: String) : Pairing()
        data class AwaitingApproval(val code: String) : Pairing()
        data class Failed(val reason: String) : Pairing()
    }

    // 3. Signaling Server Connection Gate
    data class ConnectingToServer(
        val retryCount: Int,
        val serverUrl: String
    ) : UiState()

    // 4. Standby & Rendezvous (Paired & Ready)
    data class Standby(
        val peerLabel: String = "Waiting for User…",
        val substatus: String = "DirectVC will notify when User opens the app.",
        val isPeerOnline: Boolean = false,
        val actionText: String = "Start Call",
        val onStartCall: () -> Unit = {}
    ) : UiState()

    // 4B. Explicit Call Invitations (In-App)
    data class OutgoingCall(
        val peerName: String = "User",
        val onCancel: () -> Unit
    ) : UiState()

    data class IncomingCall(
        val peerName: String = "User",
        val onAccept: () -> Unit,
        val onDecline: () -> Unit
    ) : UiState()

    // 5. Transitional P2P Handshake
    data class Connecting(
        val stepMessage: String = "Establishing direct peer-to-peer path…"
    ) : UiState()

    // 6. In-Call Media Session
    enum class AudioDevice { SPEAKER, EARPIECE, BLUETOOTH }

    data class InCall(
        val isVideo: Boolean = true,
        val isReconnecting: Boolean = false,
        val isMicMuted: Boolean = false,
        val isCameraOff: Boolean = false,
        val isScreenSharing: Boolean = false,
        val isRemoteCameraOff: Boolean = false,
        val isRemoteMicMuted: Boolean = false,
        val isRemoteVideoPaused: Boolean = false, // True when peer locks screen/pocket mode
        val isRemoteOnHold: Boolean = false,      // True when peer has cellular phone call / audio focus lost
        val isInPictureInPicture: Boolean = false,  // True when minimized into Android PiP
        val audioDevice: AudioDevice = AudioDevice.SPEAKER,
        val isBluetoothAvailable: Boolean = false
    ) : UiState()

    // 7. Clean Call Termination (Non-Error)
    data class CallEnded(
        val title: String = "Call Ended",
        val substatus: String = "Peer ended the call",
        val durationText: String? = null,
        val onRejoin: () -> Unit
    ) : UiState()

    // 8. Fatal / Unrecoverable Error
    data class Error(
        val title: String,
        val message: String,
        val actionText: String,
        val onAction: () -> Unit
    ) : UiState()
}
