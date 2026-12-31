package com.directvc.pairing

import com.directvc.ui.UiState

/** Pairing-room admission is separate from peer verification and call approval. */
class PairingConnectionController(
    private val pairingManager: PairingManager,
    private val storage: AppStorage
) {
    private class ResetRequest(val book: PeerBookRead, val phase: PairingState, val nonce: ByteArray)
    private var resetRequest: ResetRequest? = null
    private var removeRequest: PeerKey? = null

    fun blockingState(): UiState.Pairing? = when {
        pairingManager.hasSaveFailure() -> UiState.Pairing.SaveFailed
        pairingManager.recordStatus() == PairingRecordStatus.DAMAGED -> UiState.Pairing.DamagedRecord
        else -> null
    }

    fun requiresScreenLockForPairAgain(): Boolean =
        pairingManager.recordStatus() == PairingRecordStatus.DAMAGED || hasApprovedPhone()

    fun hasApprovedPhone(): Boolean = pairingManager.book()?.peers.orEmpty().any { it.approved }

    fun beginReset(): Boolean {
        if (pairingManager.hasSaveFailure() || resetRequest != null || removeRequest != null) return false
        resetRequest = ResetRequest(storage.getPeerBook(), pairingManager.state, pairingManager.localNonce.copyOf())
        return true
    }

    /** Asks to remove one phone. It happens only if the screen lock is confirmed. */
    fun beginRemove(key: PeerKey): Boolean {
        if (resetRequest != null || removeRequest != null || pairingManager.book()?.find(key) == null) return false
        removeRequest = key
        return true
    }

    /** The phone to remove, once. Null when the request was not a removal or was not confirmed. */
    fun completeRemove(confirmed: Boolean): PeerKey? = removeRequest.also { removeRequest = null }.takeIf { confirmed }

    fun completeReset(confirmed: Boolean): Boolean {
        val request = resetRequest ?: return false
        resetRequest = null
        if (!confirmed || request.book != storage.getPeerBook() ||
            request.phase != pairingManager.state || !request.nonce.contentEquals(pairingManager.localNonce)) return false
        return pairingManager.resetIdentityAndPairing()
    }

    fun onAuthenticated(mode: String): UiState.Pairing? {
        blockingState()?.let { return it }
        if (mode == "pair") return UiState.Pairing.WaitingForPeer
        return null
    }

    /** A phone is approved only when the server lists it. Logging in proves nothing about any pair. */
    fun onPeersListed(listed: Set<PeerKey>): UiState.Pairing? {
        blockingState()?.let { return it }
        return if (pairingManager.saveServerApproval(listed)) null else UiState.Pairing.SaveFailed
    }

    /** Removed since the server's last list. A waiting phone is never listed, so it must be remembered here. */
    private val justRemoved = mutableSetOf<PeerKey>()

    fun removePhone(key: PeerKey): Boolean = pairingManager.removePhone(key).also { if (it) justRemoved += key }

    /**
     * Phones the server must drop: just removed, or listed although not saved here, because
     * they were removed while offline or approved after their removal. The saved list is the truth.
     */
    fun takeRemovedPhones(listed: Set<PeerKey>): Set<PeerKey> {
        val book = pairingManager.book() ?: return emptySet()
        return (listed + justRemoved).filter { book.find(it) == null }.toSet().also { justRemoved.clear() }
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
        return UiState.Pairing.AwaitingApproval(pairingManager.derivedCode ?: "")
    }
}
