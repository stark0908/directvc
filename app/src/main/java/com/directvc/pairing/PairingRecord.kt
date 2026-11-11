package com.directvc.pairing

import com.directvc.crypto.CryptoUtils

enum class PairingRecordStatus { UNPAIRED, PENDING_APPROVAL, APPROVED, DAMAGED }

data class PairingRecord(
    val pinnedPeerKey: ByteArray?,
    val locked: Boolean,
    val approved: Boolean,
    val pendingCode: String?,
    val readable: Boolean = true
) {
    fun status(): PairingRecordStatus {
        if (!readable) return PairingRecordStatus.DAMAGED
        if (pinnedPeerKey == null && !locked && !approved && pendingCode == null) return PairingRecordStatus.UNPAIRED
        if (pinnedPeerKey == null || !locked || pendingCode != null &&
            (pendingCode.length != 8 || pendingCode.any { !it.isDigit() })) {
            return PairingRecordStatus.DAMAGED
        }
        try {
            CryptoUtils.decodePublicKey(pinnedPeerKey)
        } catch (_: java.security.GeneralSecurityException) {
            return PairingRecordStatus.DAMAGED
        }
        return if (approved) PairingRecordStatus.APPROVED else PairingRecordStatus.PENDING_APPROVAL
    }

    fun matches(other: PairingRecord): Boolean =
        pinnedPeerKey.contentEquals(other.pinnedPeerKey) && locked == other.locked &&
            approved == other.approved && pendingCode == other.pendingCode && readable == other.readable
}

sealed class PairingWrite {
    data class Save(val record: PairingRecord) : PairingWrite()
    object Clear : PairingWrite()
    object ResetIdentity : PairingWrite()
}

/** Process-only fence: a failed commit may already have changed preference memory. */
class PairingWriteSession {
    var pending: PairingWrite? = null
        private set

    fun persist(write: PairingWrite, commit: () -> Boolean): Boolean {
        pending = write
        val saved = try {
            commit()
        } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("PairingStorage", e.javaClass.simpleName)
            false
        }
        if (saved) pending = null
        return saved
    }
}
