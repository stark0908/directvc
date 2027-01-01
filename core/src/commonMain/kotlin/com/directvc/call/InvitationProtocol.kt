package com.directvc.call

import com.directvc.common.Lock
import com.directvc.common.bigEndian
import com.directvc.common.hold
import com.directvc.common.typeName
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import com.directvc.log.DeviceLog
import com.directvc.pairing.PeerKey
import com.directvc.json.JSONObject

enum class InvitationKind(val wireName: String, val signatureLabel: String, val requiresFreshness: Boolean) {
    REQUEST("call_request", "DirectVC-invite-v2", true),
    ACCEPT("call_accepted", "DirectVC-invite-accept-v2", true),
    DECLINE("call_declined", "DirectVC-invite-decline-v2", false),
    CANCEL("call_cancelled", "DirectVC-invite-cancel-v2", true),
    BUSY("call_busy", "DirectVC-invite-busy-v2", true);

    companion object {
        fun of(message: JSONObject): InvitationKind? = entries.firstOrNull { it.wireName == message.optString("t") }
    }
}

data class VerifiedInvitation(val kind: InvitationKind, val peer: PeerKey, val callId: String, val timestampMs: Long)

/** Signatures name both phones, so a message made for one phone is worthless to any other. */
class InvitationProtocol(private val localKey: () -> ByteArray, private val previousAttempt: () -> CallAttempt?) {
    private val lock = Lock()
    private val seen = mutableMapOf<PeerKey, LinkedHashSet<String>>()

    /** [from] says whose pinned key to check with; only the signature proves who sent the message. */
    fun verify(json: JSONObject, from: PeerKey, nowMs: Long): VerifiedInvitation? = lock.hold { check(json, from, nowMs) }

    private fun check(json: JSONObject, from: PeerKey, nowMs: Long): VerifiedInvitation? {
        try {
            val kind = InvitationKind.of(json) ?: return null
            val id = json.optString("call_id", "")
            val timestamp = json.optLong("ts", 0L)
            val signature = json.optString("sig", "")
            if (id.isBlank() || timestamp <= 0 || signature.isEmpty()) return null
            if (kind.requiresFreshness && kotlin.math.abs(nowMs - timestamp) > 600_000L) {
                DeviceLog.logError("InvitationSecurity", "StaleInvitationDropped")
                return null
            }
            if (!CryptoUtils.verifyEcdsaSignature(from.bytes(), bytes(kind, from.bytes(), localKey(), id, timestamp),
                    CryptoUtils.fromBase64Url(signature))) {
                DeviceLog.logError("InvitationSecurity", "SignatureVerificationFailed")
                return null
            }
            if (kind == InvitationKind.REQUEST) {
                val known = seen.getOrPut(from) { LinkedHashSet() }
                if (CallAttempt(from, id) == previousAttempt() || !known.add(id)) {
                    DeviceLog.logError("InvitationSecurity", "ReplayedInvitationDropped")
                    return null
                }
                if (known.size > 50) known.remove(known.first())
            }
            return VerifiedInvitation(kind, from, id, timestamp)
        } catch (e: Exception) {
            DeviceLog.logError("InvitationSecurity", e.typeName)
            return null
        }
    }

    companion object {
        /** Fixed-size parts and a length before the ID, so no two messages share the same bytes. */
        fun bytes(kind: InvitationKind, sender: ByteArray, receiver: ByteArray, id: String, timestamp: Long): ByteArray {
            val callId = id.encodeToByteArray()
            return kind.signatureLabel.encodeToByteArray() + CryptoUtils.computeSha256(sender) + CryptoUtils.computeSha256(receiver) +
                callId.size.bigEndian() + callId + timestamp.bigEndian()
        }

        fun message(kind: InvitationKind, to: PeerKey, id: String, timestamp: Long, signer: IdentitySigner): JSONObject =
            JSONObject().put("t", kind.wireName).put("call_id", id).put("ts", timestamp)
                .put("sig", CryptoUtils.toBase64Url(signer.sign(bytes(kind, signer.publicKeyDer, to.bytes(), id, timestamp))))
    }
}
