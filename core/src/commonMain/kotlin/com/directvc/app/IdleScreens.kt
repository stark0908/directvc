package com.directvc.app

import com.directvc.call.CallModel
import com.directvc.call.CallPhase
import com.directvc.net.ConnectionModel
import com.directvc.net.ConnectionStatus
import com.directvc.net.PeerPresence
import com.directvc.pairing.AppStorage
import com.directvc.pairing.PairingConnectionController
import com.directvc.pairing.PairingManager
import com.directvc.pairing.PeerBook
import com.directvc.pairing.PeerKey
import com.directvc.pairing.PeerRecord
import com.directvc.ui.PhoneRow
import com.directvc.ui.PhoneStatus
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

    /** The phone approved last, while it or the one paired before it may still need a name. */
    private var justApproved: PeerKey? = null
    private var justApprovedIsNamed = false

    fun onCallChanged(model: CallModel) { if (model.phase == CallPhase.ENDED) lastCallPeer = model.peer }

    fun onPeers() { if (connection().presence(lastCallPeer) == PeerPresence.READY) lastCallPeer = null }

    fun current(title: String, message: String): UiState {
        val peers = pairingManager.book()?.peers.orEmpty()
        if (peers.isEmpty()) return pairing.blockingState() ?: UiState.Pairing.EnterAddress
        nameQuestion()?.let { return it }
        val peer = navigation.viewed ?: return UiState.PhoneList(peers.map { PhoneRow(it.key, it.name, status(it)) }, serverLost)
        if (!peer.approved) return UiState.Pairing.AwaitingApproval(peer.pendingCode ?: "", phoneName = nameOf(peer.key))
        if (connection().rejects(peer.key)) return UiState.Pairing.ServerRejected(nameOf(peer.key))
        val interrupted = isInterrupted(peer.key)
        val canCall = canCall(peer.key)
        val presentation = presenter.standby(peer.key, connection().presence(peer.key), title, message, serverLost)
        return UiState.Standby(
            peerLabel = presentation.title,
            substatus = if (canCall && interrupted && !presenter.hasOutcome(peer.key)) {
                "Previous call was interrupted. Rejoin to start a fresh secure session."
            } else presentation.message,
            presence = presentation.presence,
            canCall = canCall,
            actionText = if (interrupted) "Rejoin" else "Start Call",
            phoneName = nameOf(peer.key)
        )
    }

    /** Then the other person is not the reason that nobody can be called. */
    private val serverLost: Boolean get() = connection().status == ConnectionStatus.RETRYING

    /** Opens the phone that pairing just saved: its code for the server comes before anything else. */
    fun openPaired() {
        val paired = pairingManager.pairedPhone()?.takeIf { !it.approved } ?: return
        onNamingSkipped() // an older question must not hide the code
        navigation.open(paired.key)
    }

    /**
     * The server approved this phone, so its name is asked for on the next idle screen, if it has none yet.
     * The first phone had no use for a name until now, so it comes after that.
     */
    fun onApproved(approved: PeerKey) {
        justApproved = approved
        justApprovedIsNamed = false
    }

    /** The user saved a name on [screen]. */
    fun onNamed(screen: UiState) {
        if (screen !is UiState.NamePhone) return
        if (screen.key == justApproved) justApprovedIsNamed = true
        if (screen.isEarlier) justApproved = null
    }

    /** The user does not want to give names now. */
    fun onNamingSkipped() { justApproved = null }

    private fun nameQuestion(): UiState? {
        val newest = justApproved ?: return null
        val earlier = pairingManager.book()?.peers.orEmpty().takeIf { it.size == 2 }?.firstOrNull { it.key != newest }
        return (if (justApprovedIsNamed) null else question(newest, false)) ?: question(earlier?.key, true)
    }

    private fun question(key: PeerKey?, isEarlier: Boolean): UiState? =
        nameOf(key)?.takeIf(PeerBook::isDefaultName)?.let { UiState.NamePhone(key!!, it, isEarlier) }

    /** Screens that [current] makes. An old copy may be out of date, so they are made again instead of restored. */
    fun isIdle(screen: UiState): Boolean = screen is UiState.Standby || screen is UiState.PhoneList ||
        screen is UiState.Pairing.AwaitingApproval || screen is UiState.Pairing.ServerRejected

    /** Screens the user is reading or typing in. Coming online behind them must not replace them. */
    fun mustStay(screen: UiState): Boolean = screen is UiState.NamePhone || screen is UiState.Pairing.Failed ||
        screen is UiState.Pairing.WindowClosed || screen is UiState.Pairing.InternalError

    /** Names only tell several phones apart, so with one phone there is none to show. */
    fun nameOf(peer: PeerKey?): String? =
        pairingManager.book()?.takeIf { it.peers.size > 1 && peer != null }?.find(peer!!)?.name

    /** False when [screen] is not one phone's screen or there is no list. */
    fun canGoBack(screen: UiState): Boolean = pairingManager.book()?.peers.orEmpty().size > 1 && navigation.viewed != null &&
        (screen is UiState.Standby || screen is UiState.Pairing.AwaitingApproval || screen is UiState.Pairing.ServerRejected)

    /** Goes back to the list, if it can. */
    fun back(screen: UiState): Boolean = canGoBack(screen).also { if (it) navigation.close() }

    private fun status(peer: PeerRecord): PhoneStatus = if (!peer.approved) PhoneStatus.WAITING else
        when (connection().presence(peer.key)) {
            PeerPresence.READY -> PhoneStatus.READY
            PeerPresence.BUSY -> PhoneStatus.BUSY
            PeerPresence.OFFLINE -> PhoneStatus.OFFLINE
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
