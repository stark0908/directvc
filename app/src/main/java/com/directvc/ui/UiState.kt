package com.directvc.ui

import com.directvc.net.PeerPresence
import com.directvc.pairing.PeerKey

enum class PhoneStatus { READY, BUSY, OFFLINE, WAITING }

data class PhoneRow(val key: PeerKey, val name: String, val status: PhoneStatus)

sealed class UiState {
    /** Shown above the title. Null with one saved phone, or where it does not matter. */
    val shownPhoneName: String? get() = when (this) {
        is Standby -> phoneName.takeUnless { waitsForNamed }
        is OutgoingCall -> peerName
        is IncomingCall -> peerName
        is Pairing.AwaitingApproval -> phoneName
        is Pairing.ServerRejected -> phoneName
        else -> null
    }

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
        object SaveFailed : Pairing()
        object DamagedRecord : Pairing()
        object InternalError : Pairing()
        data class CompareCode(val code: String, val attemptId: String? = null) : Pairing()
        data class AwaitingApproval(val code: String, val checking: Boolean = false, val phoneName: String? = null) : Pairing()
        data class ServerRejected(val phoneName: String? = null) : Pairing()
        data class Failed(val reason: String) : Pairing()
    }

    /**
     * The phone is already saved as [name]. Leaving keeps that name. [askNext] is asked for after this one;
     * [isEarlier] marks that second question, about the phone paired before.
     */
    data class NamePhone(val key: PeerKey, val name: String, val askNext: PeerKey? = null,
        val isEarlier: Boolean = false) : UiState()

    // 3. Signaling Server Connection Gate
    data class ConnectingToServer(
        val retryCount: Int,
        val serverUrl: String
    ) : UiState()

    /** The opening screen with two or more saved phones. */
    data class PhoneList(val phones: List<PhoneRow>, val serverLost: Boolean = false) : UiState()

    // 4. Standby & Rendezvous (Paired & Ready)
    data class Standby(
        val peerLabel: String = "Waiting for User…",
        val substatus: String = "DirectVC will notify when User opens the app.",
        val presence: PeerPresence = PeerPresence.OFFLINE,
        val actionText: String = "Start Call",
        val canCall: Boolean = presence == PeerPresence.READY,
        val phoneName: String? = null
    ) : UiState() {
        /** The title then says the name itself. */
        val waitsForNamed: Boolean get() = phoneName != null && peerLabel == "Waiting for User…"
    }

    // 4B. Explicit Call Invitations (In-App)
    data class OutgoingCall(
        val peerName: String? = null,
        val attemptId: String
    ) : UiState()

    data class IncomingCall(
        val peerName: String? = null,
        val attemptId: String
    ) : UiState()

    // 5. Transitional P2P Handshake
    data class Connecting(
        val stepMessage: String = "Establishing direct peer-to-peer path…"
    ) : UiState()

    // 6. In-Call Media Session
    enum class AudioDevice { SPEAKER, EARPIECE, BLUETOOTH, WIRED }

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
        val audioDevice: AudioDevice? = null,
        val isBluetoothAvailable: Boolean = false,
        val mediaRestrictions: List<String> = emptyList()
    ) : UiState() {
        /** Proximity screen-off is for ear-held calls, so only while no video is enabled on either side. */
        val usesProximitySensor: Boolean get() = isCameraOff && !isScreenSharing && isRemoteCameraOff
    }

    // 7. Clean Call Termination (Non-Error)
    data class CallEnded(
        val title: String = "Call Ended",
        val substatus: String = "Peer ended the call",
        val durationText: String? = null,
        val attemptId: String? = null
    ) : UiState()

    // 8. Fatal / Unrecoverable Error
    data class Error(
        val title: String,
        val message: String,
        val actionText: String,
        val action: UiAction
    ) : UiState()
}
