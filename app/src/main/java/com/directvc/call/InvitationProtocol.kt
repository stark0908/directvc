package com.directvc.call

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import com.directvc.log.DeviceLog
import org.json.JSONObject

enum class InvitationKind(val wireName: String, val signatureLabel: String, val requiresFreshness: Boolean) {
    REQUEST("call_request", "DirectVC-invite-v1", true),
    ACCEPT("call_accepted", "DirectVC-invite-accept-v1", true),
    DECLINE("call_declined", "DirectVC-invite-decline-v1", false),
    CANCEL("call_cancelled", "DirectVC-invite-cancel-v1", true)
}

data class VerifiedInvitation(val kind: InvitationKind, val callId: String, val timestampMs: Long)

/** Preserves existing wire labels, freshness rules and bounded request replay protection. */
class InvitationProtocol(private val peerKey: () -> ByteArray?, private val previousAttempt: () -> String?) {
    private val seen = LinkedHashSet<String>()

    @Synchronized
    fun verify(json: JSONObject, nowMs: Long): VerifiedInvitation? {
        try {
            val kind = InvitationKind.entries.firstOrNull { it.wireName == json.optString("t") } ?: return null
            val id = json.optString("call_id", "")
            val timestamp = json.optLong("ts", 0L)
            val signature = json.optString("sig", "")
            if (id.isBlank() || timestamp <= 0 || signature.isEmpty()) return null
            if (kind.requiresFreshness && kotlin.math.abs(nowMs - timestamp) > 600_000L) {
                DeviceLog.logError("InvitationSecurity", "StaleInvitationDropped")
                return null
            }
            val key = peerKey() ?: return null
            if (!CryptoUtils.verifyEcdsaSignature(key, bytes(kind, id, timestamp), CryptoUtils.fromBase64Url(signature))) {
                DeviceLog.logError("InvitationSecurity", "SignatureVerificationFailed")
                return null
            }
            if (kind == InvitationKind.REQUEST) {
                if (id == previousAttempt() || !seen.add(id)) {
                    DeviceLog.logError("InvitationSecurity", "ReplayedInvitationDropped")
                    return null
                }
                if (seen.size > 50) seen.remove(seen.first())
            }
            return VerifiedInvitation(kind, id, timestamp)
        } catch (e: Exception) {
            DeviceLog.logError("InvitationSecurity", e.javaClass.simpleName)
            return null
        }
    }

    companion object {
        private fun bytes(kind: InvitationKind, id: String, timestamp: Long) =
            kind.signatureLabel.toByteArray(Charsets.UTF_8) + id.toByteArray(Charsets.UTF_8) + timestamp.toString().toByteArray(Charsets.UTF_8)

        fun message(kind: InvitationKind, id: String, timestamp: Long, signer: IdentitySigner): JSONObject =
            JSONObject().put("t", kind.wireName).put("call_id", id).put("ts", timestamp)
                .put("sig", CryptoUtils.toBase64Url(signer.sign(bytes(kind, id, timestamp))))
    }
}
