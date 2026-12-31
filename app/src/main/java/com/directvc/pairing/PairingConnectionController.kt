package com.directvc.pairing

import com.directvc.ui.UiState

/** Pairing-room admission is separate from peer verification and call approval. */
class PairingConnectionController(
    private val pairingManager: PairingManager,
    private val storage: AppStorage
) {
    private data class ResetRequest(val record: PairingRecord, val phase: PairingState, val nonce: ByteArray)
    private var resetRequest: ResetRequest? = null

    fun blockingState(): UiState.Pairing? = when {
        pairingManager.hasSaveFailure() -> UiState.Pairing.SaveFailed
        pairingManager.recordStatus() == PairingRecordStatus.DAMAGED -> UiState.Pairing.DamagedRecord
        else -> null
    }

    fun requiresScreenLockForPairAgain(): Boolean = pairingManager.recordStatus() in
        setOf(PairingRecordStatus.APPROVED, PairingRecordStatus.DAMAGED)

    fun beginReset(): Boolean {
        if (pairingManager.hasSaveFailure() || resetRequest != null) return false
        val record = storage.getPairingRecord()
        resetRequest = ResetRequest(record.copy(pinnedPeerKey = record.pinnedPeerKey?.copyOf()),
            pairingManager.state, pairingManager.localNonce.copyOf())
        return true
    }

    fun completeReset(confirmed: Boolean): Boolean {
        val request = resetRequest ?: return false
        resetRequest = null
        if (!confirmed || !request.record.matches(storage.getPairingRecord()) ||
            request.phase != pairingManager.state || !request.nonce.contentEquals(pairingManager.localNonce)) return false
        return pairingManager.resetIdentityAndPairing()
    }

    fun onAuthenticated(mode: String): UiState.Pairing? {
        blockingState()?.let { return it }
        if (mode == "pair") return UiState.Pairing.WaitingForPeer
        if (mode == "call" && !pairingManager.isPairedAndLocked()) {
            return UiState.Pairing.Failed("Pairing is required before server approval.")
        }
        return null
    }

    /** A phone is approved only when the server lists it. Logging in proves nothing about any pair. */
    fun onPeersListed(listed: Set<PeerKey>): UiState.Pairing? {
        blockingState()?.let { return it }
        return if (pairingManager.saveServerApproval(listed)) null else UiState.Pairing.SaveFailed
    }

    fun hasWaitingPhone(): Boolean = pairingManager.book()?.peers.orEmpty().any { !it.approved }

    /** The waiting phone's screen while no other phone is approved, so there is nothing else to show. */
    fun pendingApproval(): UiState.Pairing.AwaitingApproval? {
        val peers = pairingManager.book()?.peers.orEmpty()
        if (peers.any { it.approved }) return null
        return peers.firstOrNull()?.let { UiState.Pairing.AwaitingApproval(it.pendingCode ?: "") }
    }

    fun onLocalMatchConfirmed(): UiState.Pairing {
        check(pairingManager.state == PairingState.CONFIRMING)
        return UiState.Pairing.Confirming
    }

    fun cancelPairing(reason: String, disconnect: () -> Unit) {
        pairingManager.abortPairing(reason)
        disconnect()
    }

    fun onPairingDone(): UiState.Pairing {
        if (!pairingManager.onPairingDone()) return UiState.Pairing.SaveFailed
        return pendingApproval()!!
    }
}
