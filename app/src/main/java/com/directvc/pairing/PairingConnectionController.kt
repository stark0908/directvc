package com.directvc.pairing

import com.directvc.ui.UiState

/** Pairing-room admission is separate from peer verification and call approval. */
class PairingConnectionController(
    private val pairingManager: PairingManager,
    private val storage: AppStorage
) {
    fun onAuthenticated(mode: String): UiState.Pairing? {
        if (mode == "pair") return UiState.Pairing.WaitingForPeer
        if (mode == "call") {
            storage.setServerApproved(true)
            storage.setPendingApprovalCode(null)
        }
        return null
    }

    fun pendingApproval(): UiState.Pairing.AwaitingApproval? {
        if (!pairingManager.isPairedAndLocked() || storage.isServerApproved()) return null
        return UiState.Pairing.AwaitingApproval(storage.getPendingApprovalCode() ?: "")
    }

    fun onForbidden(mode: String): UiState.Pairing? = when (mode) {
        "pair" -> UiState.Pairing.WindowClosed
        "call" -> pendingApproval()
        else -> null
    }

    fun onLocalMatchConfirmed(): UiState.Pairing {
        check(pairingManager.state == PairingState.CONFIRMING)
        return UiState.Pairing.Confirming
    }

    fun onPairingDone(): UiState.Pairing.AwaitingApproval {
        pairingManager.onPairingDone()
        return pendingApproval()!!
    }
}
