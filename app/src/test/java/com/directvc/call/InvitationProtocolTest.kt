package com.directvc.call

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InvitationProtocolTest {
    private val signer = SoftwareIdentitySigner()
    private fun protocol(previous: () -> String? = { null }) = InvitationProtocol({ signer.publicKeyDer }, previous)

    @Test fun messagesRemainCompatibleWithExistingWireSignatureLabels() {
        for ((kind, label) in listOf(
            InvitationKind.REQUEST to "DirectVC-invite-v1", InvitationKind.ACCEPT to "DirectVC-invite-accept-v1",
            InvitationKind.DECLINE to "DirectVC-invite-decline-v1", InvitationKind.CANCEL to "DirectVC-invite-cancel-v1"
        )) {
            val bytes = (label + "attempt-a" + "1000").toByteArray(Charsets.UTF_8)
            val legacy = JSONObject().put("t", kind.wireName).put("call_id", "attempt-a").put("ts", 1000L)
                .put("sig", CryptoUtils.toBase64Url(signer.sign(bytes)))
            assertEquals(VerifiedInvitation(kind, "attempt-a", 1000), protocol().verify(legacy, 1000))
            val encoded = InvitationProtocol.message(kind, "attempt-a", 1000, signer)
            assertTrue(CryptoUtils.verifyEcdsaSignature(signer.publicKeyDer, bytes,
                CryptoUtils.fromBase64Url(encoded.getString("sig"))))
        }
    }

    @Test fun invalidSignaturesCannotConsumeReplayIdsAndVerifiedRequestsCannotReplay() {
        val verifier = protocol()
        val valid = InvitationProtocol.message(InvitationKind.REQUEST, "a", 1000, signer)
        val forged = InvitationProtocol.message(InvitationKind.REQUEST, "a", 1000, SoftwareIdentitySigner())
        assertNull(verifier.verify(forged, 1000))
        assertNotNull(verifier.verify(valid, 1000))
        assertNull(verifier.verify(valid, 1000))
        val changed = InvitationProtocol.message(InvitationKind.REQUEST, "b", 1000, signer).put("call_id", "other")
        assertNull(verifier.verify(changed, 1000))
    }

    @Test fun storedAttemptHintBlocksReplayWithoutInventingAnActiveCall() {
        var hint: String? = "old"
        val verifier = protocol { hint }
        val old = InvitationProtocol.message(InvitationKind.REQUEST, "old", 1000, signer)
        assertNull(verifier.verify(old, 1000))
        hint = null
        assertNotNull(verifier.verify(old, 1000))
    }

    @Test fun freshnessRulesPreserveExistingDifferenceForDeclines() {
        for (kind in InvitationKind.entries) {
            val message = InvitationProtocol.message(kind, "a", 1000, signer)
            if (kind == InvitationKind.DECLINE) assertNotNull(protocol().verify(message, 601001))
            else assertNull(protocol().verify(message, 601001))
        }
        assertNotNull(protocol().verify(InvitationProtocol.message(InvitationKind.ACCEPT, "a", 1000, signer), 601000))
    }

    @Test fun malformedAndUnknownMessagesDoNotChangeReplayState() {
        val verifier = protocol()
        for (message in listOf(
            JSONObject(), JSONObject().put("t", "unknown"),
            InvitationProtocol.message(InvitationKind.REQUEST, "a", 1000, signer).put("sig", "!bad!"),
            InvitationProtocol.message(InvitationKind.REQUEST, "a", 1000, signer).put("ts", -1),
            InvitationProtocol.message(InvitationKind.REQUEST, " ", 1000, signer)
        )) assertNull(verifier.verify(message, 1000))
        assertNotNull(verifier.verify(InvitationProtocol.message(InvitationKind.REQUEST, "a", 1000, signer), 1000))
        assertNull(InvitationProtocol({ null }, { null }).verify(
            InvitationProtocol.message(InvitationKind.REQUEST, "b", 1000, signer), 1000))
    }
}
