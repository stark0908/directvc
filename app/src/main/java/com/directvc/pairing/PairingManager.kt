package com.directvc.pairing

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner

enum class PairingState {
    IDLE,
    AWAITING_PEER_COMMIT,
    AWAITING_PEER_REVEAL,
    COMPARE_CODE,
    CONFIRMING,
    PAIRED,
    FAILED
}

class PairingManager(
    val identitySigner: IdentitySigner,
    val storage: AppStorage
) {

    var state: PairingState = PairingState.IDLE
        private set

    var failureReason: String? = null
        private set

    // Local ephemeral pairing values
    var localNonce: ByteArray = ByteArray(0)
        private set
    var localCommitment: ByteArray = ByteArray(0)
        private set

    // Remote revealed pairing values
    var peerCommitment: ByteArray? = null
        private set
    var peerPublicKey: ByteArray? = null
        private set
    var peerNonce: ByteArray? = null
        private set

    // Derived 8-digit verification code
    var derivedCode: String? = null
        private set

    fun isPairedAndLocked(): Boolean {
        return storage.isPairingLocked() && storage.getPinnedPeerKey() != null
    }

    /**
     * Start the pairing procedure. Generates fresh random 32-byte nonce and commit.
     * Refuses pairing if already paired.
     */
    fun startPairing(): ByteArray {
        if (isPairedAndLocked()) {
            state = PairingState.FAILED
            failureReason = "Device is already paired. Reset required before pairing."
            throw IllegalStateException(failureReason)
        }

        localNonce = CryptoUtils.generateRandomNonce(32)
        localCommitment = CryptoUtils.computePairingCommitment(identitySigner.publicKeyDer, localNonce)

        state = PairingState.AWAITING_PEER_COMMIT
        failureReason = null
        peerCommitment = null
        peerPublicKey = null
        peerNonce = null
        derivedCode = null

        return localCommitment
    }

    /**
     * Called when peer's commitment arrives.
     * We record the peer commitment and transition to reveal phase.
     */
    fun onPeerCommitmentReceived(commitment: ByteArray): Pair<ByteArray, ByteArray> {
        if (state != PairingState.AWAITING_PEER_COMMIT) {
            abortPairing("Received peer commitment in invalid state: $state")
            throw IllegalStateException(failureReason)
        }
        if (commitment.size != 32) {
            abortPairing("Invalid peer commitment size: ${commitment.size}")
            throw IllegalArgumentException(failureReason)
        }

        peerCommitment = commitment
        state = PairingState.AWAITING_PEER_REVEAL

        // Return our reveal payload: (publicKeyDer, localNonce)
        return Pair(identitySigner.publicKeyDer, localNonce)
    }

    /**
     * Called when peer's reveal arrives.
     * Verifies peer's commitment against revealed public key and nonce.
     * Computes the 8-digit verification code.
     */
    fun onPeerRevealReceived(peerKey: ByteArray, peerN: ByteArray): String {
        if (state != PairingState.AWAITING_PEER_REVEAL) {
            abortPairing("Received peer reveal in invalid state: $state")
            throw IllegalStateException(failureReason)
        }
        val expectedCommit = peerCommitment
        if (expectedCommit == null) {
            abortPairing("No peer commitment recorded")
            throw IllegalStateException(failureReason)
        }

        // Verify commitment: SHA-256("DirectVC-commit-v1" || PublicKey || PairingNonce)
        val actualCommit = CryptoUtils.computePairingCommitment(peerKey, peerN)
        if (!actualCommit.contentEquals(expectedCommit)) {
            abortPairing("Commitment verification failed! Possible MITM attack.")
            throw SecurityException(failureReason)
        }

        peerPublicKey = peerKey
        peerNonce = peerN

        // Determine low/high order based on DER public keys
        val isLocalLow = CryptoUtils.compareByteArrays(identitySigner.publicKeyDer, peerKey) < 0
        val pkLow = if (isLocalLow) identitySigner.publicKeyDer else peerKey
        val pkHigh = if (isLocalLow) peerKey else identitySigner.publicKeyDer
        val nonceLow = if (isLocalLow) localNonce else peerN
        val nonceHigh = if (isLocalLow) peerN else localNonce

        // Derive 8-digit code
        val code = CryptoUtils.derivePairingCode(pkLow, pkHigh, nonceLow, nonceHigh)
        derivedCode = code
        state = PairingState.COMPARE_CODE

        return code
    }

    /**
     * Called when user taps "Match" on the UI after comparing the 8-digit code by voice.
     * Returns the pair confirmation signature to send to the daemon.
     */
    fun userConfirmedMatch(): PairConfirmPayload {
        if (state != PairingState.COMPARE_CODE) {
            abortPairing("Cannot confirm match in state: $state")
            throw IllegalStateException(failureReason)
        }
        val peerKey = peerPublicKey ?: throw IllegalStateException("Missing peer public key")
        val peerN = peerNonce ?: throw IllegalStateException("Missing peer nonce")

        val isLocalLow = CryptoUtils.compareByteArrays(identitySigner.publicKeyDer, peerKey) < 0
        val pkLow = if (isLocalLow) identitySigner.publicKeyDer else peerKey
        val pkHigh = if (isLocalLow) peerKey else identitySigner.publicKeyDer
        val nonceLow = if (isLocalLow) localNonce else peerN
        val nonceHigh = if (isLocalLow) peerN else localNonce

        val confirmBytes = CryptoUtils.computePairConfirmBytes(pkLow, pkHigh, nonceLow, nonceHigh)
        val sig = identitySigner.sign(confirmBytes)

        state = PairingState.CONFIRMING

        return PairConfirmPayload(
            keys = listOf(CryptoUtils.toBase64Url(pkLow), CryptoUtils.toBase64Url(pkHigh)),
            nonces = listOf(CryptoUtils.toBase64Url(nonceLow), CryptoUtils.toBase64Url(nonceHigh)),
            sig = CryptoUtils.toBase64Url(sig)
        )
    }

    /**
     * Called when daemon sends `pair_done`. Pin exactly one peer key and lock pairing.
     */
    fun onPairingDone() {
        if (state != PairingState.CONFIRMING) {
            abortPairing("pair_done received in invalid state: $state")
            throw IllegalStateException(failureReason)
        }
        val peerKey = peerPublicKey ?: throw IllegalStateException("Missing peer public key")

        // Pin exactly one peer key and lock pairing in protected storage
        storage.setPinnedPeerKey(peerKey)
        storage.setPairingLocked(true)
        storage.setServerApproved(false)
        storage.setPendingApprovalCode(derivedCode)

        state = PairingState.PAIRED
    }

    /**
     * Clear pairing lock and pinned peer from storage without deleting local identity key.
     */
    fun resetPairing() {
        storage.clearPinnedPeer()
        state = PairingState.IDLE
        failureReason = null
        localNonce = ByteArray(0)
        localCommitment = ByteArray(0)
        peerCommitment = null
        peerPublicKey = null
        peerNonce = null
        derivedCode = null
    }

    /**
     * Abort pairing on mismatch, failure, or timeout. Stores nothing.
     */
    fun abortPairing(reason: String) {
        state = PairingState.FAILED
        failureReason = reason
        localNonce = ByteArray(0)
        localCommitment = ByteArray(0)
        peerCommitment = null
        peerPublicKey = null
        peerNonce = null
        derivedCode = null
    }

    /**
     * Reset identity and pairing. Deletes identity key and pinned peer from storage.
     */
    fun resetIdentityAndPairing() {
        storage.clearAll()
        identitySigner.deleteKey()
        state = PairingState.IDLE
        failureReason = null
        localNonce = ByteArray(0)
        localCommitment = ByteArray(0)
        peerCommitment = null
        peerPublicKey = null
        peerNonce = null
        derivedCode = null
    }
}

data class PairConfirmPayload(
    val keys: List<String>,
    val nonces: List<String>,
    val sig: String
)
