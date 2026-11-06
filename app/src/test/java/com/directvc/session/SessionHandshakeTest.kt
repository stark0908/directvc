package com.directvc.session

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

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
        assertEquals(1, decryptedOffer.getInt("gen"))

        // 6. Answerer sends answer with offer_hash binding
        val testAnswerSdp = "v=0\r\no=- 54321 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n"
        val encAnswer = answerer.createEncryptedAnswer(testAnswerSdp, testOfferSdp, gen = 1)

        // 7. Offerer verifies answerer's sig first
        assertTrue(offerer.handlePeerSig(sigAnswerer))

        // Offerer decrypts answer and confirms offer_hash binding
        val decryptedAnswer = offerer.receiveEncryptedAnswer(encAnswer)
        assertEquals(testAnswerSdp, decryptedAnswer.getString("sdp"))
        assertEquals(HandshakeState.ACTIVE, offerer.state)

        // 8. Exchange encrypted ICE candidate
        val encIce = offerer.createEncryptedIceCandidate("video", 0, "candidate:1 1 UDP 2122260223 ...")
        val decIce = answerer.receiveEncryptedIceCandidate(encIce)
        assertEquals("video", decIce.getString("mid"))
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
    fun testRejectionTamperedCiphertext() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        val offerer = if (managerA.isOfferer) managerA else managerB
        val answerer = if (managerA.isOfferer) managerB else managerA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)
        answerer.handlePeerHello(helloOfferer)
        answerer.handlePeerSig(sigOfferer)

        val encOffer = offerer.createEncryptedOffer("v=0\r\nvalid_sdp", 1)

        // Tamper with ciphertext bytes
        val ctBase64 = encOffer.getString("ct")
        val ctBytes = CryptoUtils.fromBase64Url(ctBase64)
        ctBytes[0] = (ctBytes[0].toInt() xor 0x55).toByte()
        val tamperedEncOffer = JSONObject().apply {
            put("t", "enc")
            put("ctr", encOffer.getLong("ctr"))
            put("ct", CryptoUtils.toBase64Url(ctBytes))
        }

        try {
            answerer.decryptPayload(tamperedEncOffer)
            fail("Expected SecurityException on tampered ciphertext")
        } catch (e: SecurityException) {
            // Expected
        }
        assertEquals(HandshakeState.FAILED, answerer.state)
    }

    @Test
    fun testRejectionReorderedOrRepeatedCounter() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val managerA = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val managerB = SessionHandshakeManager(identityB, identityA.publicKeyDer)

        val offerer = if (managerA.isOfferer) managerA else managerB
        val answerer = if (managerA.isOfferer) managerB else managerA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)
        answerer.handlePeerHello(helloOfferer)
        answerer.handlePeerSig(sigOfferer)

        val msg1 = offerer.createEncryptedIceCandidate("v", 0, "c1", 1)
        val msg2 = offerer.createEncryptedIceCandidate("v", 0, "c2", 1)

        assertEquals(1L, msg1.getLong("ctr"))
        assertEquals(2L, msg2.getLong("ctr"))

        // Receive msg1 (ctr 1) -> OK
        val dec1 = answerer.receiveEncryptedIceCandidate(msg1)
        assertEquals("c1", dec1.getString("cand"))

        // Attempt to replay msg1 (repeated counter 1) -> must be rejected
        try {
            answerer.receiveEncryptedIceCandidate(msg1)
            fail("Expected SecurityException on repeated counter")
        } catch (e: SecurityException) {
            // Expected
        }
        assertEquals(HandshakeState.FAILED, answerer.state)

        // Fresh session to test out-of-order arrival (msg2 arrives, then msg1 arrives late)
        val mOfferer = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        val mAnswerer = SessionHandshakeManager(identityB, identityA.publicKeyDer)
        val hOff = mOfferer.startSession()
        val hAns = mAnswerer.startSession()
        val sOff = mOfferer.handlePeerHello(hAns)
        mAnswerer.handlePeerHello(hOff)
        mAnswerer.handlePeerSig(sOff)

        val pkt1 = mOfferer.createEncryptedIceCandidate("v", 0, "pkt1", 1)
        val pkt2 = mOfferer.createEncryptedIceCandidate("v", 0, "pkt2", 1)

        // Packet 2 arrives first (counter 2)
        val decPkt2 = mAnswerer.receiveEncryptedIceCandidate(pkt2)
        assertEquals("pkt2", decPkt2.getString("cand"))

        // Packet 1 arrives later (counter 1 < 2) -> must be rejected
        try {
            mAnswerer.receiveEncryptedIceCandidate(pkt1)
            fail("Expected SecurityException on older counter")
        } catch (e: SecurityException) {
            // Expected
        }
        assertEquals(HandshakeState.FAILED, mAnswerer.state)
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
}
