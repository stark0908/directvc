package com.directvc.pairing

import com.directvc.crypto.IdentitySigner
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.ui.UiState
import org.junit.Assert.*
import org.junit.Test

class PairingRecoveryTest {
    private fun record(approved: Boolean = true, code: String? = null) =
        PairingRecord(SoftwareIdentitySigner().publicKeyDer, true, approved, code)

    @Test fun classificationPreservesValidAndLegacyRecords() {
        assertEquals(PairingRecordStatus.UNPAIRED, PairingRecord(null, false, false, null).status())
        for (code in listOf(null, "12345678", "١٢٣٤٥٦٧٨")) {
            assertEquals(PairingRecordStatus.APPROVED, record(code = code).status())
            assertEquals(PairingRecordStatus.PENDING_APPROVAL, record(approved = false, code = code).status())
        }
    }

    @Test fun partialInvalidAndUnreadableRecordsAreDamaged() {
        val valid = record()
        for (damaged in listOf(
            valid.copy(pinnedPeerKey = null), valid.copy(locked = false),
            valid.copy(pinnedPeerKey = byteArrayOf(1, 2, 3)),
            valid.copy(pendingCode = ""), valid.copy(pendingCode = "1234567x"),
            valid.copy(pendingCode = "123456789"), valid.copy(readable = false),
            PairingRecord(null, false, false, "12345678"), PairingRecord(null, false, true, null)
        )) {
            assertEquals(PairingRecordStatus.DAMAGED, damaged.status())
        }
    }

    @Test fun damagedRecordBlocksWorkflowAndSurvivesCancelledRecovery() {
        val storage = InMemoryAppStorage()
        val damaged = PairingRecord(null, true, true, null)
        storage.writePairingRecord(damaged)
        val signer = SoftwareIdentitySigner()
        val manager = PairingManager(signer, storage)
        val controller = PairingConnectionController(manager, storage)
        assertEquals(UiState.Pairing.DamagedRecord, controller.blockingState())
        assertFalse(manager.isPairedAndLocked())
        assertTrue(controller.requiresScreenLockForPairAgain())
        for (mode in listOf("pair", "call")) {
            assertEquals(UiState.Pairing.DamagedRecord, controller.onAuthenticated(mode))
            assertEquals(UiState.Pairing.DamagedRecord, controller.onForbidden(mode))
        }
        assertThrows(IllegalStateException::class.java) { manager.startPairing() }
        assertTrue(controller.beginReset())
        assertFalse(controller.completeReset(confirmed = false))
        assertTrue(damaged.matches(storage.getPairingRecord()))
        assertTrue(signer.hasKey())
        assertTrue(controller.beginReset())
        assertTrue(controller.completeReset(confirmed = true))
        assertEquals(PairingRecordStatus.UNPAIRED, manager.recordStatus())
        assertFalse(signer.hasKey())
    }

    @Test fun serverRejectionPreservesApprovedPairingAndCanBeCheckedAgain() {
        val storage = InMemoryAppStorage()
        val original = record(code = "12345678")
        storage.writePairingRecord(original)
        val signer = SoftwareIdentitySigner()
        val controller = PairingConnectionController(PairingManager(signer, storage), storage)
        assertEquals(UiState.Pairing.ServerRejected, controller.onForbidden("call"))
        assertTrue(original.matches(storage.getPairingRecord()))
        assertTrue(signer.hasKey())
        assertNull(controller.onAuthenticated("call"))
        assertTrue(storage.isServerApproved())
        assertNull(storage.getPendingApprovalCode())
        assertArrayEquals(original.pinnedPeerKey, storage.getPinnedPeerKey())
    }

    @Test fun approvedPairAgainRequiresOneCurrentConfirmedResetRequest() {
        val storage = InMemoryAppStorage()
        val original = record()
        storage.writePairingRecord(original)
        val signer = SoftwareIdentitySigner()
        val controller = PairingConnectionController(PairingManager(signer, storage), storage)
        assertTrue(controller.requiresScreenLockForPairAgain())
        assertFalse(controller.completeReset(confirmed = true)) // no credential request was launched
        assertTrue(controller.beginReset())
        assertFalse(controller.beginReset())
        assertFalse(controller.completeReset(confirmed = false))
        assertFalse(controller.completeReset(confirmed = true)) // a cancelled request cannot be reused
        assertTrue(original.matches(storage.getPairingRecord()))
        assertTrue(signer.hasKey())
        assertTrue(controller.beginReset())
        assertTrue(controller.completeReset(confirmed = true))
        assertFalse(controller.completeReset(confirmed = true))
        assertFalse(signer.hasKey())
    }

    @Test fun unapprovedPairAgainClearsPairingWithoutDeletingIdentity() {
        val storage = InMemoryAppStorage()
        storage.writePairingRecord(record(approved = false))
        val signer = SoftwareIdentitySigner()
        val manager = PairingManager(signer, storage)
        val controller = PairingConnectionController(manager, storage)
        assertFalse(controller.requiresScreenLockForPairAgain())
        assertTrue(manager.resetPairing())
        assertTrue(signer.hasKey())
        manager.startPairing()
        assertEquals(PairingState.AWAITING_PEER_COMMIT, manager.state)
    }

    @Test fun changedRecordAndRecreatedControllerCannotUseOldCredentialResult() {
        val storage = InMemoryAppStorage()
        storage.writePairingRecord(record())
        val signer = SoftwareIdentitySigner()
        val manager = PairingManager(signer, storage)
        val controller = PairingConnectionController(manager, storage)
        assertTrue(controller.beginReset())
        val replacement = record()
        storage.writePairingRecord(replacement)
        assertFalse(controller.completeReset(confirmed = true))
        assertTrue(replacement.matches(storage.getPairingRecord()))
        assertTrue(controller.beginReset())
        assertFalse(PairingConnectionController(manager, storage).completeReset(confirmed = true))
        assertTrue(replacement.matches(storage.getPairingRecord()))
        assertTrue(signer.hasKey())
    }

    @Test fun identityDeletionFailureKeepsResetFenceAndCanBeRetried() {
        val storage = InMemoryAppStorage()
        storage.writePairingRecord(record())
        val delegate = SoftwareIdentitySigner()
        var failDeletion = true
        val signer = object : IdentitySigner by delegate {
            override fun deleteKey() {
                if (failDeletion) throw java.security.KeyStoreException("Device unavailable")
                delegate.deleteKey()
            }
        }
        val manager = PairingManager(signer, storage)
        val controller = PairingConnectionController(manager, storage)
        assertTrue(controller.beginReset())
        assertFalse(controller.completeReset(confirmed = true))
        assertTrue(signer.hasKey())
        assertEquals(UiState.Pairing.SaveFailed, controller.blockingState())
        assertThrows(IllegalStateException::class.java) { manager.startPairing() }
        failDeletion = false
        assertEquals(PairingWrite.ResetIdentity, manager.retrySave())
        assertFalse(signer.hasKey())
        assertNull(controller.blockingState())
    }
}
