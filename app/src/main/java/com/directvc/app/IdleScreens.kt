package com.directvc.app

import com.directvc.call.CallModel
import com.directvc.call.CallPhase
import com.directvc.net.ConnectionModel
import com.directvc.net.PeerPresence
import com.directvc.pairing.AppStorage
import com.directvc.pairing.PairingConnectionController
import com.directvc.pairing.PairingManager
import com.directvc.pairing.PeerKey
import com.directvc.ui.UiState

/** Works out the screen to show while no call is running. It only reads facts that others own. */
class IdleScreens(
    private val pairingManager: PairingManager,
    private val pairing: PairingConnectionController,
    private val navigation: PhoneNavigation,
    private val presenter: AppPresenter,
    private val storage: AppStorage,
    private val connection: () -> ConnectionModel,
    private val call: () -> CallModel
) {
    /** The other side of the last call, until the server shows it free: it may not know yet that the call ended. */
    private var lastCallPeer: PeerKey? = null

    fun onCallChanged(model: CallModel) { if (model.phase == CallPhase.ENDED) lastCallPeer = model.peer }

    fun onPeers() { if (connection().presence(lastCallPeer) == PeerPresence.READY) lastCallPeer = null }

    fun current(title: String, message: String): UiState {
        val peer = navigation.viewed ?: pairingManager.book()?.peers?.firstOrNull()
            ?: return pairing.blockingState() ?: UiState.Pairing.EnterAddress
        if (!peer.approved) return UiState.Pairing.AwaitingApproval(peer.pendingCode ?: "")
        if (connection().rejects(peer.key)) return UiState.Pairing.ServerRejected
        val interrupted = isInterrupted(peer.key)
        val canCall = canCall(peer.key)
        val presentation = presenter.standby(peer.key, connection().presence(peer.key), title, message)
        return UiState.Standby(
            peerLabel = presentation.title,
            substatus = if (canCall && interrupted && !presenter.hasOutcome(peer.key)) {
                "Previous call was interrupted. Rejoin to start a fresh secure session."
            } else presentation.message,
            presence = presentation.presence,
            canCall = canCall,
            actionText = if (interrupted) "Rejoin" else "Start Call",
        )
    }

    /** After a broken call the other phone may still be in it, so it can be called while busy. */
    fun canCall(peer: PeerKey): Boolean = when (connection().presence(peer)) {
        PeerPresence.READY -> true
        PeerPresence.BUSY -> isInterrupted(peer) || peer == lastCallPeer
        PeerPresence.OFFLINE -> false
    }

    /** This app died during a call with that phone. */
    private fun isInterrupted(peer: PeerKey): Boolean = storage.getCallAttempt()?.peer == peer &&
        call().let { it.phase == CallPhase.IDLE && (it.outcome == null || it.peer != peer) }
}
