package com.directvc.session

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HandshakeResenderTest {

    @Test
    fun testDroppedHelloRecoveredByResendAsIdenticalBytes() {
        val sentMessages = mutableListOf<String>()
        val resender = HandshakeResender(
            sendAction = { sentMessages.add(it) },
            intervalMs = 2000L,
            handler = null
        )

        val signerA = SoftwareIdentitySigner()
        val signerB = SoftwareIdentitySigner()
        val hmClientA = SessionHandshakeManager(signerA, signerB.publicKeyDer)
        val hmClientB = SessionHandshakeManager(signerB, signerA.publicKeyDer)

        // Both clients start their sessions
        val helloA = hmClientA.startSession()
        val helloB = hmClientB.startSession()
        val helloAB64 = CryptoUtils.toBase64Url(helloA.toString().toByteArray(Charsets.UTF_8))

        // Start resender on Client A
        resender.startResendingHello(helloAB64)
        assertTrue(resender.isResending())

        // Simulate: Initial transmission of helloA is dropped on the network!
        // Client B has only sent helloB, but not received helloA.

        // 2 seconds later: Resender fires tick
        val resent = resender.resendTick()
        assertEquals(1, resent.size)
        assertEquals("Resent message must be byte-identical to original hello", helloAB64, resent[0])

        // Now Client B receives the resent helloA
        val receivedHello = JSONObject(String(CryptoUtils.fromBase64Url(resent[0]), Charsets.UTF_8))
        val sigB = hmClientB.handlePeerHello(receivedHello)
        assertNotNull(sigB)

        // Client A receives Peer Hello and acknowledges
        resender.onPeerHelloReceived()
        assertFalse("Resender must stop resending hello after peer hello received", resender.isResending())
        assertEquals(0, resender.resendTick().size)
    }

    @Test
    fun testDroppedSigAndOfferRecoveredByResendPreservingCounter() {
        val sentMessages = mutableListOf<String>()
        val resender = HandshakeResender(
            sendAction = { sentMessages.add(it) },
            intervalMs = 2000L,
            handler = null
        )

        val signerA = SoftwareIdentitySigner()
        val signerB = SoftwareIdentitySigner()
        val mA = SessionHandshakeManager(signerA, signerB.publicKeyDer)
        val mB = SessionHandshakeManager(signerB, signerA.publicKeyDer)

        val offerer = if (mA.isOfferer) mA else mB
        val answerer = if (mA.isOfferer) mB else mA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()

        val sigAnswerer = answerer.handlePeerHello(helloOfferer)
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)

        val offerSdp = "v=0\r\no=- 12345 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"
        val encOffer = offerer.createEncryptedOffer(offerSdp, gen = 1)
        val sigOffererB64 = CryptoUtils.toBase64Url(sigOfferer.toString().toByteArray(Charsets.UTF_8))
        val offerB64 = CryptoUtils.toBase64Url(encOffer.toString().toByteArray(Charsets.UTF_8))

        // Offerer starts resending sig & offer
        resender.startResendingSigAndOffer(sigOffererB64, offerB64)
        assertTrue(resender.isResending())

        // Simulate: initial network drop.
        // Timer fires at 2 seconds
        val resent1 = resender.resendTick()
        assertEquals(2, resent1.size)
        assertEquals(sigOffererB64, resent1[0])
        assertEquals(offerB64, resent1[1])

        // Inspect offer payload: counter must remain 1 (identical bytes, counter nonce preserved)
        val resentOfferJson = JSONObject(String(CryptoUtils.fromBase64Url(resent1[1]), Charsets.UTF_8))
        assertEquals(1L, resentOfferJson.getLong("ctr"))

        // Answerer receives the resent sig and offer
        val resentSigJson = JSONObject(String(CryptoUtils.fromBase64Url(resent1[0]), Charsets.UTF_8))
        assertTrue(answerer.handlePeerSig(resentSigJson))

        val heldOffer = answerer.receiveEncryptedOffer(resentOfferJson)
        assertNotNull(heldOffer)
        val answerSdp = "v=0\r\no=- 54321 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"
        val encAnswer = answerer.createEncryptedAnswer(answerSdp, offerSdp, gen = 1)

        // Offerer receives answer and acknowledges
        assertTrue(offerer.handlePeerSig(sigAnswerer))
        val decAnswer = offerer.receiveEncryptedAnswer(encAnswer)
        assertNotNull(decAnswer)

        resender.onPeerSigReceived()
        resender.onAnswerReceived()
        assertFalse(resender.isResending())
    }

    @Test
    fun testMarkEndOfCandidates() {
        val signerA = SoftwareIdentitySigner()
        val signerB = SoftwareIdentitySigner()
        val mA = SessionHandshakeManager(signerA, signerB.publicKeyDer)
        val mB = SessionHandshakeManager(signerB, signerA.publicKeyDer)

        val offerer = if (mA.isOfferer) mA else mB
        val answerer = if (mA.isOfferer) mB else mA

        val helloOfferer = offerer.startSession()
        val helloAnswerer = answerer.startSession()
        val sigAnswerer = answerer.handlePeerHello(helloOfferer)
        val sigOfferer = offerer.handlePeerHello(helloAnswerer)

        val offerSdp = "v=0\r\no=- 12345 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"
        val encOffer = offerer.createEncryptedOffer(offerSdp, gen = 1)
        answerer.receiveEncryptedOffer(encOffer)
        assertTrue(answerer.handlePeerSig(sigOfferer))
        val decOffer = answerer.processHeldOffer()
        assertNotNull(decOffer)

        val answerSdp = "v=0\r\no=- 54321 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"
        val encAnswer = answerer.createEncryptedAnswer(answerSdp, offerSdp, gen = 1)
        offerer.handlePeerSig(sigAnswerer)
        val decAnswer = offerer.receiveEncryptedAnswer(encAnswer)
        assertNotNull(decAnswer)

        // Both active
        assertEquals(HandshakeState.ACTIVE, offerer.state)
        assertEquals(HandshakeState.ACTIVE, answerer.state)

        // Section 2.1: End of candidates is marked by an enc message with cand = ""
        val endOfCandidatesMsg = offerer.createEncryptedIceCandidate(mid = "", mline = 0, cand = "")
        val decMsg = answerer.receiveEncryptedIceCandidate(endOfCandidatesMsg)

        assertNotNull(decMsg)
        assertEquals("ice", decMsg!!.getString("t"))
        assertEquals("", decMsg.getString("cand"))
        assertTrue("cand string must be empty to mark end of candidates", decMsg.getString("cand").isEmpty())
    }
}
