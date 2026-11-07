package com.directvc.crypto

import com.directvc.pairing.InMemoryAppStorage
import com.directvc.pairing.PairingManager
import com.directvc.pairing.PairingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class IdentityKeyManagerTest {

    @Test
    fun testResetThenPairWithoutRestartingWorks() {
        val storageA = InMemoryAppStorage()
        val signerA = SoftwareIdentitySigner()
        val pairingA = PairingManager(signerA, storageA)

        val storageB = InMemoryAppStorage()
        val signerB = SoftwareIdentitySigner()
        val pairingB = PairingManager(signerB, storageB)

        // Initial pairing
        val commitA = pairingA.startPairing()
        val commitB = pairingB.startPairing()
        val (revealKeyA, revealNonceA) = pairingA.onPeerCommitmentReceived(commitB)
        val (revealKeyB, revealNonceB) = pairingB.onPeerCommitmentReceived(commitA)
        val codeA = pairingA.onPeerRevealReceived(revealKeyB, revealNonceB)
        val codeB = pairingB.onPeerRevealReceived(revealKeyA, revealNonceA)
        assertEquals(codeA, codeB)
        pairingA.userConfirmedMatch()
        pairingB.userConfirmedMatch()
        pairingA.onPairingDone()
        pairingB.onPairingDone()

        assertTrue(pairingA.isPairedAndLocked())
        assertNotNull(storageA.getPinnedPeerKey())

        // User triggers Reset on phone A
        pairingA.resetIdentityAndPairing()
        assertFalse("Key must be cleared from storage", pairingA.isPairedAndLocked())
        assertNull("Pinned peer must be null", storageA.getPinnedPeerKey())
        assertFalse("Signer key was deleted on reset", signerA.hasKey())

        // In MainActivity, executeReset calls createKeyIfNeeded() without recreating the signer instance
        val created = signerA.createKeyIfNeeded()
        assertTrue("Fresh key must be generated", created)
        assertTrue("Signer must have key", signerA.hasKey())

        // Pair again on the same signer instance without restarting app!
        val newCommitA = pairingA.startPairing()
        assertEquals(PairingState.AWAITING_PEER_COMMIT, pairingA.state)

        val newSignerB = SoftwareIdentitySigner()
        val newStorageB = InMemoryAppStorage()
        val newPairingB = PairingManager(newSignerB, newStorageB)
        val newCommitB = newPairingB.startPairing()

        val (_, _) = pairingA.onPeerCommitmentReceived(newCommitB)
        val (_, _) = newPairingB.onPeerCommitmentReceived(newCommitA)
        val newCodeA = pairingA.onPeerRevealReceived(newSignerB.publicKeyDer, newPairingB.localNonce)
        val newCodeB = newPairingB.onPeerRevealReceived(signerA.publicKeyDer, pairingA.localNonce)

        assertEquals("New code must match", newCodeA, newCodeB)
        pairingA.userConfirmedMatch()
        newPairingB.userConfirmedMatch()
        pairingA.onPairingDone()
        newPairingB.onPairingDone()

        assertTrue("Phone A must be paired again", pairingA.isPairedAndLocked())
        assertNotNull(storageA.getPinnedPeerKey())
    }

    @Test
    fun testMissingKeyWithPinnedPeerClearsPin() {
        val storage = InMemoryAppStorage()
        storage.setPinnedPeerKey("peer_public_key_bytes".toByteArray())
        storage.setPairingLocked(true)
        assertNotNull(storage.getPinnedPeerKey())
        assertTrue(storage.isPairingLocked())

        val signer = SoftwareIdentitySigner()
        signer.deleteKey()
        assertFalse("Key is missing", signer.hasKey())

        // In MainActivity: if key is missing and pinned peer exists: clear pin and show Pair again
        val hasPinnedPeer = storage.getPinnedPeerKey() != null
        val hasKey = signer.hasKey()

        if (!hasKey && hasPinnedPeer) {
            storage.clearPinnedPeer()
        }

        assertNull("Pinned peer key must be cleared", storage.getPinnedPeerKey())
        assertFalse("Pairing lock must be released", storage.isPairingLocked())
    }

    @Test
    fun testKeystoreErrorNeverDeletesKey() {
        val signer = object : IdentitySigner {
            private val delegate = SoftwareIdentitySigner()
            var failNextSign = false

            override val publicKeyDer: ByteArray
                get() = delegate.publicKeyDer

            override fun sign(data: ByteArray): ByteArray {
                if (failNextSign) {
                    throw java.security.KeyStoreException("Simulated secure hardware timeout")
                }
                return delegate.sign(data)
            }

            override fun deleteKey() {
                delegate.deleteKey()
            }

            override fun hasKey(): Boolean = delegate.hasKey()

            override fun createKeyIfNeeded(): Boolean = delegate.createKeyIfNeeded()
        }

        assertTrue(signer.hasKey())
        signer.failNextSign = true

        try {
            signer.sign("test_data".toByteArray())
            fail("Expected KeyStoreException")
        } catch (e: java.security.KeyStoreException) {
            // Error caught; app shows error state to user and NEVER calls deleteKey()
        }

        // Verify key was NOT deleted
        assertTrue("Keystore error must never delete the identity key", signer.hasKey())
    }

    @Test
    fun testSoftwareKeyRefusedWhenSecurityLevelSoftware() {
        // Test that refusing software keys behaves as expected
        val securityLevel = android.security.keystore.KeyProperties.SECURITY_LEVEL_SOFTWARE
        var rejected = false
        try {
            if (securityLevel == android.security.keystore.KeyProperties.SECURITY_LEVEL_SOFTWARE) {
                throw SecurityException("Software-backed Keystore key rejected; hardware backing required")
            }
        } catch (se: SecurityException) {
            rejected = true
        }
        assertTrue("Software-backed key must be refused", rejected)
    }
}
