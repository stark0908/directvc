package com.directvc.call

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.pairing.PeerKey
import com.directvc.json.JSONObject
import com.directvc.testing.*
import kotlin.test.Test

class InvitationProtocolTest {
    private val sender = SoftwareIdentitySigner()
    private val local = SoftwareIdentitySigner()
    private val from = PeerKey.of(sender.publicKeyDer)
    private val here = PeerKey.of(local.publicKeyDer)
    private fun protocol(previous: () -> CallAttempt? = { null }) = InvitationProtocol({ local.publicKeyDer }, previous)
    private fun message(kind: InvitationKind, id: String, ts: Long = 1000, signer: SoftwareIdentitySigner = sender, to: PeerKey = here) =
        InvitationProtocol.message(kind, to, id, ts, signer)

    @Test fun signedBytesHaveOneFixedLayoutForEveryKind() {
        for ((kind, label) in listOf(
            InvitationKind.REQUEST to "DirectVC-invite-v2", InvitationKind.ACCEPT to "DirectVC-invite-accept-v2",
            InvitationKind.DECLINE to "DirectVC-invite-decline-v2", InvitationKind.CANCEL to "DirectVC-invite-cancel-v2",
            InvitationKind.BUSY to "DirectVC-invite-busy-v2"
        )) {
            val expected = label.encodeToByteArray() + CryptoUtils.computeSha256(sender.publicKeyDer) +
                CryptoUtils.computeSha256(local.publicKeyDer) + byteArrayOf(0, 0, 0, 9) + "attempt-a".encodeToByteArray() +
                byteArrayOf(0, 0, 0, 0, 0, 0, 3, 0xE8.toByte())
            val signed = JSONObject().put("t", kind.wireName).put("call_id", "attempt-a").put("ts", 1000L)
                .put("sig", CryptoUtils.toBase64Url(sender.sign(expected)))
            assertEquals(VerifiedInvitation(kind, from, "attempt-a", 1000), protocol().verify(signed, from, 1000))
            assertNotNull(protocol().verify(message(kind, "attempt-a"), from, 1000))
        }
    }

    @Test fun aMessageForOnePhoneIsWorthlessToAnotherAndOldSignaturesAreRefused() {
        val third = SoftwareIdentitySigner()
        for (kind in InvitationKind.entries) {
            val message = message(kind, "a")
            assertNull("meant for another phone",
                InvitationProtocol({ third.publicKeyDer }, { null }).verify(message, from, 1000))
            assertNull("sent by someone else", protocol().verify(message, PeerKey.of(third.publicKeyDer), 1000))
            for (other in InvitationKind.entries.filter { it != kind })
                assertNull("used as $other", protocol().verify(JSONObject(message.toString()).put("t", other.wireName), from, 1000))
        }
        val v1 = JSONObject().put("t", "call_request").put("call_id", "a").put("ts", 1000L)
            .put("sig", CryptoUtils.toBase64Url(sender.sign("DirectVC-invite-v1a1000".encodeToByteArray())))
        assertNull(protocol().verify(v1, from, 1000))
    }

    @Test fun invalidSignaturesCannotConsumeReplayIdsAndVerifiedRequestsCannotReplay() {
        val verifier = protocol()
        val valid = message(InvitationKind.REQUEST, "a")
        assertNull(verifier.verify(message(InvitationKind.REQUEST, "a", signer = SoftwareIdentitySigner()), from, 1000))
        assertNotNull(verifier.verify(valid, from, 1000))
        assertNull(verifier.verify(valid, from, 1000))
        assertNull(verifier.verify(message(InvitationKind.REQUEST, "b").put("call_id", "other"), from, 1000))
    }

    @Test fun onePhoneCannotPushOutAnotherPhonesReplayEntries() {
        val verifier = protocol()
        val valid = message(InvitationKind.REQUEST, "a")
        assertNotNull(verifier.verify(valid, from, 1000))
        val noisy = SoftwareIdentitySigner()
        repeat(60) {
            assertNotNull(verifier.verify(message(InvitationKind.REQUEST, "n$it", signer = noisy), PeerKey.of(noisy.publicKeyDer), 1000))
        }
        assertNull(verifier.verify(valid, from, 1000))
        assertNotNull("The same ID from another phone is another call",
            verifier.verify(message(InvitationKind.REQUEST, "a", signer = noisy), PeerKey.of(noisy.publicKeyDer), 1000))
    }

    @Test fun storedAttemptBlocksReplayOnlyForItsPhone() {
        var hint: CallAttempt? = CallAttempt(from, "old")
        val verifier = protocol { hint }
        val old = message(InvitationKind.REQUEST, "old")
        assertNull(verifier.verify(old, from, 1000))
        hint = CallAttempt(here, "old")
        assertNotNull(verifier.verify(old, from, 1000))
    }

    @Test fun freshnessAppliesToEverythingExceptDeclines() {
        for (kind in InvitationKind.entries) {
            val message = message(kind, "a")
            assertNotNull(protocol().verify(message, from, 601000))
            if (kind == InvitationKind.DECLINE) assertNotNull(protocol().verify(message, from, 601001))
            else assertNull(protocol().verify(message, from, 601001))
        }
    }

    @Test fun malformedAndUnknownMessagesDoNotChangeReplayState() {
        val verifier = protocol()
        for (message in listOf(
            JSONObject(), JSONObject().put("t", "unknown"),
            message(InvitationKind.REQUEST, "a").put("sig", "!bad!"),
            message(InvitationKind.REQUEST, "a").put("ts", -1),
            message(InvitationKind.REQUEST, " ")
        )) assertNull(verifier.verify(message, from, 1000))
        assertNotNull(verifier.verify(message(InvitationKind.REQUEST, "a"), from, 1000))
    }
}
