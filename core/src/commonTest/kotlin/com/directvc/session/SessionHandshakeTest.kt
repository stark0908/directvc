package com.directvc.session

import com.directvc.common.SecurityException
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.json.JSONObject
import com.directvc.testing.assertEquals
import com.directvc.testing.assertFalse
import com.directvc.testing.assertNotNull
import com.directvc.testing.assertNull
import com.directvc.testing.assertTrue
import com.directvc.testing.fail
import kotlin.test.Test

class SessionHandshakeTest {

    @Test
    fun testSuccessfulHandshakeAndE2EEncryption() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        // Deterministic roles based on public key order
        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        assertTrue("One must be offerer and the other answerer", managerA.isOfferer != managerB.isOfferer)
        val offerer = if (managerA.isOfferer) managerA else managerB
        val answerer = if (managerA.isOfferer) managerB else managerA

        // 1. Both start session and create hello
        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()

        // 2. Both exchange hello and generate sigs
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)
        val sigAnswerer = answerer.handlePeerHello(helloOfferer)

        // Transcripts must be identical on both ends!
        assertTrue(offerer.transcript!!.contentEquals(answerer.transcript!!))

        // 3. Offerer pipelines encrypted offer immediately after sig
        val testOfferSdp = "v=0\r\no=- 12345 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n"
        val encOffer = offerer.createEncryptedOffer(testOfferSdp, gen = 1)

        // 4. Answerer receives encOffer before verifying sig -> holds it
        val heldResult = answerer.receiveEncryptedOffer(encOffer)
        assertNull("Answerer must hold offer until sig is verified", heldResult)
        assertNotNull(answerer.heldOfferPayload)

        // 5. Answerer receives and verifies offerer's sig
        val sigVerified = answerer.handlePeerSig(sigOfferer)
        assertTrue(sigVerified)

        // Now answerer processes held offer
        val decryptedOffer = answerer.processHeldOffer()
        assertNotNull(decryptedOffer)
        assertEquals(testOfferSdp, decryptedOffer!!.getString("sdp"))
        assertEquals(1, decryptedOffer.optInt("gen", 0))

        // 6. Answerer sends answer with offer_hash binding
        val testAnswerSdp = "v=0\r\no=- 54321 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n"
        val encAnswer = answerer.createEncryptedAnswer(testAnswerSdp, testOfferSdp, gen = 1)

        // 7. Offerer verifies answerer's sig first
        assertTrue(offerer.handlePeerSig(sigAnswerer))

        // Offerer decrypts answer and confirms offer_hash binding
        val decryptedAnswer = offerer.receiveEncryptedAnswer(encAnswer)
        assertNotNull(decryptedAnswer)
        assertEquals(testAnswerSdp, decryptedAnswer!!.getString("sdp"))
        assertEquals(HandshakeState.ACTIVE, offerer.state)

        // 8. Exchange encrypted ICE candidate
        val encIce = offerer.createEncryptedIceCandidate("video", 0, "candidate:1 1 UDP 2122260223 ...")
        val decIce = answerer.receiveEncryptedIceCandidate(encIce)
        assertNotNull(decIce)
        assertEquals("video", decIce!!.getString("mid"))
        assertEquals("candidate:1 1 UDP 2122260223 ...", decIce.getString("cand"))

        // 9. Erase session keys
        offerer.eraseSession()
        answerer.eraseSession()
        assertNull(offerer.sendKey)
        assertNull(offerer.recvKey)
        assertNull(answerer.sendKey)
        assertNull(answerer.recvKey)
    }

    @Test
    fun testRejectionWrongIdentityKey() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()
        val imposter = SoftwareIdentitySigner()

        // Device A expects Identity B, but imposter tries to connect
        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerImposter = SessionHandshakeManager(imposter, identityA.publicKeyDer)

        val helloA = managerA.startSession()
        val helloImposter = managerImposter.startSession()

        managerA.handlePeerHello(helloImposter)
        val sigImposter = managerImposter.handlePeerHello(helloA)

        try {
            managerA.handlePeerSig(sigImposter)
            fail("Expected SecurityException on wrong identity key")
        } catch (e: SecurityException) {
            // Expected
        }
        assertEquals(HandshakeState.FAILED, managerA.state)
    }

    @Test
    fun testRejectionReplayedHandshake() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        val helloA = managerA.startSession()
        val helloB = managerB.startSession()

        managerA.handlePeerHello(helloB)
        val sigB = managerB.handlePeerHello(helloA)

        // Verify valid first session
        assertTrue(managerA.handlePeerSig(sigB))

        // Attacker replays old sigB in a NEW session where A generated fresh local nonce
        val managerA2 = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        managerA2.startSession() // Fresh nonce!
        managerA2.handlePeerHello(helloB)

        try {
            managerA2.handlePeerSig(sigB) // Replayed signature against old transcript!
            fail("Expected SecurityException on replayed signature with fresh nonce")
        } catch (e: SecurityException) {
            // Expected
        }
        assertEquals(HandshakeState.FAILED, managerA2.state)
    }

    @Test
    fun testInvalidTagAndDuplicateAndLateAndWindowNeverEndSession() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        val offerer = if (managerA.isOfferer) managerA else managerB
        val answerer = if (managerA.isOfferer) managerB else managerA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)
        val sigAnswerer = answerer.handlePeerHello(helloOfferer)
        answerer.handlePeerSig(sigOfferer)
        offerer.handlePeerSig(sigAnswerer)

        // 1. Valid first message (ctr = 1)
        val msg1 = offerer.createEncryptedIceCandidate("v", 0, "c1", 1)
        assertEquals(1L, msg1.getLong("ctr"))
        val dec1 = answerer.receiveEncryptedIceCandidate(msg1)
        assertNotNull(dec1)
        assertEquals("c1", dec1!!.getString("cand"))
        assertEquals(1L, answerer.maxReceivedCounter)
        assertEquals(setOf(1L), answerer.getAcceptedCounters())

        // 2. Invalid Tag: tampered ciphertext on ctr = 2 must be dropped, leave counter unchanged, and NOT end session
        val msg2 = offerer.createEncryptedIceCandidate("v", 0, "c2", 1)
        val ctBytes = CryptoUtils.fromBase64Url(msg2.getString("ct"))
        ctBytes[0] = (ctBytes[0].toInt() xor 0xAA).toByte()
        val tamperedMsg2 = JSONObject().apply {
            put("t", "enc")
            put("ctr", 2L)
            put("ct", CryptoUtils.toBase64Url(ctBytes))
        }

        val tamperedResult = answerer.receiveEncryptedIceCandidate(tamperedMsg2)
        assertNull("Invalid tag must return null (dropped)", tamperedResult)
        assertFalse("Session must NOT fail on bad auth tag", answerer.state == HandshakeState.FAILED)
        assertNotNull("Session keys must NOT be erased on bad auth tag", answerer.recvKey)
        // Counter state must be completely unchanged
        assertEquals(1L, answerer.maxReceivedCounter)
        assertEquals(setOf(1L), answerer.getAcceptedCounters())

        // 3. Late Message: deliver ctr = 4, then late ctr = 3 (within 64-counter window)
        val msg3 = offerer.createEncryptedIceCandidate("v", 0, "c3", 1) // ctr 3
        val msg4 = offerer.createEncryptedIceCandidate("v", 0, "c4", 1) // ctr 4
        assertEquals(3L, msg3.getLong("ctr"))
        assertEquals(4L, msg4.getLong("ctr"))

        val dec4 = answerer.receiveEncryptedIceCandidate(msg4)
        assertNotNull(dec4)
        assertEquals("c4", dec4!!.getString("cand"))
        assertEquals(4L, answerer.maxReceivedCounter)
        assertEquals(setOf(1L, 4L), answerer.getAcceptedCounters())

        // Now msg3 arrives late: must be accepted and not end session
        val dec3 = answerer.receiveEncryptedIceCandidate(msg3)
        assertNotNull("Late message within window must be accepted", dec3)
        assertEquals("c3", dec3!!.getString("cand"))
        assertFalse("Session must not end on late message", answerer.state == HandshakeState.FAILED)
        assertEquals(4L, answerer.maxReceivedCounter)
        assertEquals(setOf(1L, 3L, 4L), answerer.getAcceptedCounters())

        // 4. Duplicate Message: resending ctr = 3 must return null, leave counters unchanged, not end session
        val dupResult = answerer.receiveEncryptedIceCandidate(msg3)
        assertNull("Duplicate non-offer must be dropped (null)", dupResult)
        assertFalse("Session must not end on duplicate", answerer.state == HandshakeState.FAILED)
        assertEquals(4L, answerer.maxReceivedCounter)
        assertEquals(setOf(1L, 3L, 4L), answerer.getAcceptedCounters())

        // 5. Older than 64-counter window: advance to ctr = 100, then test ctr = 35 <= (100 - 64 = 36)
        while (offerer.sendCounter < 100L) {
            offerer.createEncryptedIceCandidate("v", 0, "skip", 1)
        }
        val msg100 = offerer.createEncryptedIceCandidate("v", 0, "c100", 1)
        assertEquals(100L, msg100.getLong("ctr"))
        val dec100 = answerer.receiveEncryptedIceCandidate(msg100)
        assertNotNull(dec100)
        assertEquals("c100", dec100!!.getString("cand"))
        assertEquals(100L, answerer.maxReceivedCounter)

        // Fabricate valid ciphertext under answerer's recvKey with ctr = 35 (<= 36)
        val oldPlaintext = JSONObject().apply {
            put("t", "ice")
            put("gen", 1)
            put("mid", "v")
            put("mline", 0)
            put("cand", "old")
        }.toString().encodeToByteArray()
        val oldCiphertext = SessionCrypto.encryptAesGcm(offerer.sendKey!!, 35L, oldPlaintext)
        val msg35 = JSONObject().apply {
            put("t", "enc")
            put("ctr", 35L)
            put("ct", CryptoUtils.toBase64Url(oldCiphertext))
        }

        val oldResult = answerer.receiveEncryptedIceCandidate(msg35)
        assertNull("Message older than 64-counter window must be dropped", oldResult)
        assertFalse("Session must not end on out-of-window message", answerer.state == HandshakeState.FAILED)
        assertEquals(100L, answerer.maxReceivedCounter)
    }

    @Test
    fun testRepeatedOfferGetsSameAnswer() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        val offerer = if (managerA.isOfferer) managerA else managerB
        val answerer = if (managerA.isOfferer) managerB else managerA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)
        val sigAnswerer = answerer.handlePeerHello(helloOfferer)
        answerer.handlePeerSig(sigOfferer)
        offerer.handlePeerSig(sigAnswerer)

        val offerSdp = "v=0\r\no=- 1001 2 IN IP4 127.0.0.1\r\ns=-\r\n"
        val encOffer = offerer.createEncryptedOffer(offerSdp, gen = 1)

        // 1. Answerer receives offer and creates answer
        val decOffer1 = answerer.receiveEncryptedOffer(encOffer)
        assertNotNull(decOffer1)
        assertEquals(offerSdp, decOffer1!!.getString("sdp"))

        val answerSdp = "v=0\r\no=- 2002 2 IN IP4 127.0.0.1\r\ns=-\r\n"
        val encAnswer1 = answerer.createEncryptedAnswer(answerSdp, offerSdp, gen = 1)
        assertNotNull(encAnswer1)

        // 2. Offerer resends the identical encOffer (retransmitted offer with same ctr)
        val decOffer2 = answerer.receiveEncryptedOffer(encOffer)
        assertNotNull("Repeated offer must be returned so it gets answered again", decOffer2)
        assertEquals(offerSdp, decOffer2!!.getString("sdp"))

        val repeatedAnswer = answerer.getAnswerForOffer(decOffer2)
        assertNotNull("Must return existing answer for repeated offer", repeatedAnswer)
        assertEquals("Repeated answer must match original answer JSON", encAnswer1.toString(), repeatedAnswer.toString())
    }

    @Test
    fun testRejectionSwappedOfferHashBinding() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        val offerer = if (managerA.isOfferer) managerA else managerB
        val answerer = if (managerA.isOfferer) managerB else managerA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)
        val sigAnswerer = answerer.handlePeerHello(helloOfferer)

        val offerSdp = "v=0\r\noffer_fingerprint_A\r\n"
        offerer.createEncryptedOffer(offerSdp, 1)

        answerer.handlePeerSig(sigOfferer)
        offerer.handlePeerSig(sigAnswerer)

        // Answerer binds a DIFFERENT offer (tampered offer hash / swapped fingerprint)
        val wrongOfferSdp = "v=0\r\noffer_fingerprint_EVIL\r\n"
        val encAnswer = answerer.createEncryptedAnswer("v=0\r\nanswer_sdp", wrongOfferSdp, 1)

        try {
            offerer.receiveEncryptedAnswer(encAnswer)
            fail("Expected SecurityException on mismatched offer_hash")
        } catch (e: SecurityException) {
            // Expected
        }
        assertEquals(HandshakeState.FAILED, offerer.state)
    }

    @Test
    fun testRejectionProtocolVersionMismatch() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        managerA.startSession()

        val incompatibleHello = JSONObject().apply {
            put("t", "hello")
            put("n", CryptoUtils.toBase64Url(ByteArray(32)))
            put("e", CryptoUtils.toBase64Url(ByteArray(44)))
            put("proto", 999) // Incompatible future version
            put("app", "9.0.0")
        }

        try {
            managerA.handlePeerHello(incompatibleHello)
            fail("Expected ProtocolException on proto mismatch")
        } catch (e: ProtocolException) {
            // Expected
        }
        assertEquals(HandshakeState.UPDATE_NEEDED, managerA.state)
    }

    @Test
    fun oneSessionKeyIsGoneOnceTheSessionKeysExist() {
        val a = SoftwareIdentitySigner()
        val b = SoftwareIdentitySigner()
        val first = SessionHandshakeManager(a, b.publicKeyDer)
        val second = SessionHandshakeManager(b, a.publicKeyDer)
        first.startSession()
        assertNotNull(first.localEphemeralKeyPair)
        first.handlePeerHello(second.startSession())
        assertNull(first.localEphemeralKeyPair)
        second.eraseSession()
        assertNull(second.localEphemeralKeyPair)
    }
}
