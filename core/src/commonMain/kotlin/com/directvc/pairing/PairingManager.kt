package com.directvc.pairing

import com.directvc.common.SecurityException
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner

enum class PairingState {
    IDLE,
    AWAITING_PEER_COMMIT,
    AWAITING_PEER_REVEAL,
    COMPARE_CODE,
    CONFIRMING,
    SAVE_FAILED,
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
        return !hasSaveFailure() && recordStatus() in setOf(PairingRecordStatus.PENDING_APPROVAL, PairingRecordStatus.APPROVED)
    }

    fun recordStatus(): PairingRecordStatus = storage.getPairingRecord().status()

    fun hasSaveFailure(): Boolean = storage.pairingWriteSession.pending != null

    private fun persist(write: PairingWrite): Boolean = storage.pairingWriteSession.persist(write) {
        when (write) {
            is PairingWrite.Save -> storage.writePeerBook(write.book)
            PairingWrite.Clear -> storage.clearPairingRecord()
            PairingWrite.ResetIdentity -> {
                if (!storage.clearAll()) false else {
                    identitySigner.deleteKey()
                    true
                }
            }
        }
    }

    fun retrySave(): PairingWrite? {
        val write = storage.pairingWriteSession.pending ?: return null
        if (!persist(write)) return null
        state = if (write is PairingWrite.Save) PairingState.PAIRED else PairingState.IDLE
        return write
    }

    /** Every saved phone, or null while the data is damaged or a save has not finished. */
    fun book(): PeerBook? = if (hasSaveFailure()) null else (storage.getPeerBook() as? PeerBookRead.Ok)?.book

    /** Other phones may be paired already, but only one can wait for approval at a time. */
    fun canStartPairing(): Boolean = book()?.peers?.all { it.approved } == true

    /** The phone that the last completed pairing saved. */
    fun pairedPhone(): PeerRecord? = peerPublicKey?.let { book()?.find(PeerKey.of(it)) }

    fun renamePhone(key: PeerKey, name: String): Boolean {
        val book = book() ?: return false
        val renamed = book.renamed(key, name) ?: return false
        return renamed == book || persist(PairingWrite.Save(renamed))
    }

    /** Every other phone stays as it is. True unless saving failed. */
    fun removePhone(key: PeerKey): Boolean {
        val book = book() ?: return false
        return book.find(key) == null || persist(PairingWrite.Save(book.removed(key)))
    }

    /** Approves the waiting phones that the server lists. True unless saving failed. */
    fun saveServerApproval(listed: Set<PeerKey>): Boolean {
        val book = book() ?: return false
        val approved = book.peers.filter { it.key in listed && !it.approved }.fold(book) { all, peer -> all.approved(peer.key) }
        return approved == book || persist(PairingWrite.Save(approved))
    }

    /**
     * Start the pairing procedure. Generates fresh random 32-byte nonce and commit.
     * Refuses while another phone still waits for approval.
     */
    fun startPairing(): ByteArray {
        check(!hasSaveFailure()) { "Pairing couldn't be saved" }
        check(recordStatus() != PairingRecordStatus.DAMAGED) { "Pairing data is damaged" }
        if (!canStartPairing()) {
            state = PairingState.FAILED
            failureReason = "Another phone is waiting for approval."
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
     * Called when daemon sends `pair_done`. Adds the peer to the phone list.
     */
    fun onPairingDone(): Boolean {
        if (state != PairingState.CONFIRMING) {
            abortPairing("pair_done received in invalid state: $state")
            throw IllegalStateException(failureReason)
        }
        val peerKey = peerPublicKey ?: throw IllegalStateException("Missing peer public key")

        val book = checkNotNull(book()) { "Phone list is not available" }
        val saved = persist(PairingWrite.Save(book.paired(PeerKey.of(peerKey), derivedCode)))
        state = if (saved) PairingState.PAIRED else PairingState.SAVE_FAILED
        return saved
    }

    /**
     * Clear pairing lock and pinned peer from storage without deleting local identity key.
     */
    fun resetPairing(): Boolean {
        // A failed save must retain its original retry candidate.
        if (hasSaveFailure()) return false
        if (!persist(PairingWrite.Clear)) return false
        state = PairingState.IDLE
        failureReason = null
        localNonce = ByteArray(0)
        localCommitment = ByteArray(0)
        peerCommitment = null
        peerPublicKey = null
        peerNonce = null
        derivedCode = null
        return true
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
    fun resetIdentityAndPairing(): Boolean {
        if (hasSaveFailure()) return false
        if (!persist(PairingWrite.ResetIdentity)) return false
        state = PairingState.IDLE
        failureReason = null
        localNonce = ByteArray(0)
        localCommitment = ByteArray(0)
        peerCommitment = null
        peerPublicKey = null
        peerNonce = null
        derivedCode = null
        return true
    }
}

data class PairConfirmPayload(
    val keys: List<String>,
    val nonces: List<String>,
    val sig: String
)
