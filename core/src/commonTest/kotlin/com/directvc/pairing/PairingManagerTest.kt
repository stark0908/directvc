package com.directvc.pairing

import com.directvc.common.SecurityException
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.testing.assertEquals
import com.directvc.testing.assertFalse
import com.directvc.testing.assertNotNull
import com.directvc.testing.assertNull
import com.directvc.testing.assertTrue
import com.directvc.testing.fail
import kotlin.test.Test

class PairingManagerTest {

    @Test
    fun testSuccessfulPairingFlow() {
        val signerA = SoftwareIdentitySigner()
        val storageA = InMemoryAppStorage()
        val pairingA = PairingManager(signerA, storageA)

        val signerB = SoftwareIdentitySigner()
        val storageB = InMemoryAppStorage()
        val pairingB = PairingManager(signerB, storageB)

        // Step 1: Start pairing
        val commitA = pairingA.startPairing()
        val commitB = pairingB.startPairing()

        assertEquals(PairingState.AWAITING_PEER_COMMIT, pairingA.state)
        assertEquals(PairingState.AWAITING_PEER_COMMIT, pairingB.state)

        // Step 2: Exchange commitments
        val (revealKeyA, revealNonceA) = pairingA.onPeerCommitmentReceived(commitB)
        val (revealKeyB, revealNonceB) = pairingB.onPeerCommitmentReceived(commitA)

        assertEquals(PairingState.AWAITING_PEER_REVEAL, pairingA.state)
        assertEquals(PairingState.AWAITING_PEER_REVEAL, pairingB.state)

        // Step 3: Exchange reveals & derive code
        val codeA = pairingA.onPeerRevealReceived(revealKeyB, revealNonceB)
        val codeB = pairingB.onPeerRevealReceived(revealKeyA, revealNonceA)

        // Derived 8-digit codes must match exactly!
        assertEquals(codeA, codeB)
        assertEquals(8, codeA.length)
        assertTrue(codeA.matches(Regex("\\d{8}")))
        assertEquals(PairingState.COMPARE_CODE, pairingA.state)
        assertEquals(PairingState.COMPARE_CODE, pairingB.state)

        // Step 4: User matches code and confirms
        val confirmA = pairingA.userConfirmedMatch()
        val confirmB = pairingB.userConfirmedMatch()

        assertEquals(PairingState.CONFIRMING, pairingA.state)
        assertEquals(PairingState.CONFIRMING, pairingB.state)

        // Verify confirmation signatures against each other's keys
        val isALow = CryptoUtils.compareByteArrays(signerA.publicKeyDer, signerB.publicKeyDer) < 0
        val pkLow = if (isALow) signerA.publicKeyDer else signerB.publicKeyDer
        val pkHigh = if (isALow) signerB.publicKeyDer else signerA.publicKeyDer
        val nonceLow = if (isALow) pairingA.localNonce else pairingB.localNonce
        val nonceHigh = if (isALow) pairingB.localNonce else pairingA.localNonce

        val confirmBytes = CryptoUtils.computePairConfirmBytes(pkLow, pkHigh, nonceLow, nonceHigh)
        val sigA = CryptoUtils.fromBase64Url(confirmA.sig)
        val sigB = CryptoUtils.fromBase64Url(confirmB.sig)

        assertTrue("Signature A must verify", CryptoUtils.verifyEcdsaSignature(signerA.publicKeyDer, confirmBytes, sigA))
        assertTrue("Signature B must verify", CryptoUtils.verifyEcdsaSignature(signerB.publicKeyDer, confirmBytes, sigB))

        // Step 5: Daemon sends pair_done
        pairingA.onPairingDone()
        pairingB.onPairingDone()

        assertEquals(PairingState.PAIRED, pairingA.state)
        assertEquals(PairingState.PAIRED, pairingB.state)

        // Pinned keys must match peer's identity
        assertTrue(storageA.getPinnedPeerKey()!!.contentEquals(signerB.publicKeyDer))
        assertTrue(storageB.getPinnedPeerKey()!!.contentEquals(signerA.publicKeyDer))
        assertTrue(pairingA.isPairedAndLocked())
        assertTrue(pairingB.isPairedAndLocked())
    }

    @Test
    fun testCommitmentMismatchAbortsAndStoresNothing() {
        val signerA = SoftwareIdentitySigner()
        val storageA = InMemoryAppStorage()
        val pairingA = PairingManager(signerA, storageA)

        val commitA = pairingA.startPairing()

        // Peer sends a legitimate-looking commitment
        val fakeCommitment = CryptoUtils.generateRandomNonce(32)
        val (revealKeyA, revealNonceA) = pairingA.onPeerCommitmentReceived(fakeCommitment)

        // Peer reveals key and nonce that DO NOT hash to fakeCommitment
        val otherSigner = SoftwareIdentitySigner()
        val otherNonce = CryptoUtils.generateRandomNonce(32)

        try {
            pairingA.onPeerRevealReceived(otherSigner.publicKeyDer, otherNonce)
            fail("Expected SecurityException on commitment mismatch")
        } catch (e: SecurityException) {
            // Expected
        }

        assertEquals(PairingState.FAILED, pairingA.state)
        assertNull("Nothing must be stored on failure", storageA.getPinnedPeerKey())
        assertFalse(pairingA.isPairedAndLocked())
    }

    @Test
    fun testTamperedKeyAbortsAndStoresNothing() {
        val signerA = SoftwareIdentitySigner()
        val storageA = InMemoryAppStorage()
        val pairingA = PairingManager(signerA, storageA)

        val signerB = SoftwareIdentitySigner()
        val nonceB = CryptoUtils.generateRandomNonce(32)
        val commitB = CryptoUtils.computePairingCommitment(signerB.publicKeyDer, nonceB)

        pairingA.startPairing()
        pairingA.onPeerCommitmentReceived(commitB)

        // Peer attempts to tamper with public key during reveal
        val tamperedKey = signerB.publicKeyDer.copyOf()
        tamperedKey[tamperedKey.size - 1] = (tamperedKey[tamperedKey.size - 1].toInt() xor 0xFF).toByte()

        try {
            pairingA.onPeerRevealReceived(tamperedKey, nonceB)
            fail("Expected SecurityException on tampered key")
        } catch (e: SecurityException) {
            // Expected
        }

        assertEquals(PairingState.FAILED, pairingA.state)
        assertNull(storageA.getPinnedPeerKey())
    }

    @Test
    fun testRefusePairingOnAlreadyPairedPhone() {
        val signerA = SoftwareIdentitySigner()
        val storageA = InMemoryAppStorage()
        val pairingA = PairingManager(signerA, storageA)

        // Simulate already paired phone
        storageA.setPinnedPeerKey(ByteArray(64))
        storageA.setPairingLocked(true)

        try {
            pairingA.startPairing()
            fail("Expected IllegalStateException on already paired phone")
        } catch (e: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun testResetIdentityAndPairing() {
        val signerA = SoftwareIdentitySigner()
        val storageA = InMemoryAppStorage()
        val pairingA = PairingManager(signerA, storageA)

        storageA.setPinnedPeerKey(ByteArray(64))
        storageA.setPairingLocked(true)

        pairingA.resetIdentityAndPairing()

        assertNull(storageA.getPinnedPeerKey())
        assertFalse(pairingA.isPairedAndLocked())
        assertEquals(PairingState.IDLE, pairingA.state)

        // Should now be able to start pairing again
        val commit = pairingA.startPairing()
        assertEquals(32, commit.size)
    }

    @Test
    fun testTimeoutAbortStoresNothing() {
        val signerA = SoftwareIdentitySigner()
        val storageA = InMemoryAppStorage()
        val pairingA = PairingManager(signerA, storageA)

        pairingA.startPairing()
        pairingA.abortPairing("10 minute timeout reached")

        assertEquals(PairingState.FAILED, pairingA.state)
        assertNull(storageA.getPinnedPeerKey())
        assertFalse(pairingA.isPairedAndLocked())
    }
}
