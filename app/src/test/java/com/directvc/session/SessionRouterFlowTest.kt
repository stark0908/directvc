package com.directvc.session

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestSessionScheduler : SessionScheduler {
    var currentTime: Long = 1000L
    private val scheduledTasks = mutableListOf<ScheduledTask>()

    data class ScheduledTask(val time: Long, val token: Any, val action: () -> Unit)

    override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) {
        cancel(token)
        scheduledTasks.add(ScheduledTask(currentTime + delayMs, token, action))
    }

    override fun cancel(token: Any) {
        scheduledTasks.removeAll { it.token == token }
    }

    override fun currentTimeMillis(): Long = currentTime

    fun advanceTimeBy(ms: Long) {
        currentTime += ms
        val ready = scheduledTasks.filter { it.time <= currentTime }.sortedBy { it.time }
        scheduledTasks.removeAll { it.time <= currentTime }
        for (task in ready) {
            task.action()
        }
    }
}

class SimulatedNetworkBus {
    private val queue = ArrayDeque<Pair<SimulatedPhone, JSONObject>>()
    private var delivering = false

    fun enqueue(target: SimulatedPhone, json: JSONObject) {
        queue.add(Pair(target, json))
        if (!delivering) {
            delivering = true
            try {
                while (queue.isNotEmpty()) {
                    val (p, msg) = queue.removeFirst()
                    p.deliverIncoming(msg)
                }
            } finally {
                delivering = false
            }
        }
    }
}

class SimulatedPhone(
    val name: String,
    val signer: SoftwareIdentitySigner,
    val peerPublicKey: ByteArray,
    val scheduler: TestSessionScheduler,
    val networkBus: SimulatedNetworkBus,
    var filterOutbound: (JSONObject) -> Boolean = { true }
) {
    lateinit var router: SessionRouter
    var peer: SimulatedPhone? = null
    var activeOfferSdp: String? = null
    var activeAnswerSdp: String? = null
    val receivedIceCandidates = mutableListOf<String>()
    var endOfCandidatesReceived = false
    var sessionActivated = false
    var handshakeFailedReason: String? = null
    var reconnectRequiredReason: String? = null
    val sentMessages = mutableListOf<JSONObject>()
    val receivedMessages = mutableListOf<JSONObject>()

    fun initRouter() {
        router = SessionRouter(
            localSigner = signer,
            pinnedPeerPublicKey = peerPublicKey,
            scheduler = scheduler,
            listener = object : SessionRouterListener {
                override fun sendRelayMessage(json: JSONObject) {
                    sentMessages.add(json)
                    if (filterOutbound(json)) {
                        peer?.let { networkBus.enqueue(it, json) }
                    }
                }

                override fun onCreateOffer(gen: Int, onOfferReady: (sdp: String) -> Unit) {
                    val sdp = "v=0\r\no=$name-$gen 1 IN IP4 127.0.0.1\r\ns=-\r\n"
                    activeOfferSdp = sdp
                    onOfferReady(sdp)
                }

                override fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (sdp: String) -> Unit) {
                    activeOfferSdp = sdp
                    val answer = "v=0\r\no=$name-ans-$gen 1 IN IP4 127.0.0.1\r\ns=-\r\n"
                    activeAnswerSdp = answer
                    onAnswerReady(answer)
                }

                override fun onAnswerReceived(sdp: String, gen: Int) {
                    activeAnswerSdp = sdp
                }

                override fun onIceCandidateReceived(mid: String, mline: Int, cand: String) {
                    receivedIceCandidates.add(cand)
                }

                override fun onEndOfCandidates() {
                    endOfCandidatesReceived = true
                }

                override fun onSessionActivated(isOfferer: Boolean) {
                    sessionActivated = true
                }

                override fun onProtocolMismatch(error: String) {}

                override fun onHandshakeFailed(reason: String) {
                    handshakeFailedReason = reason
                }

                override fun onReconnectRequired(reason: String) {
                    reconnectRequiredReason = reason
                }
            }
        )
    }

    fun deliverIncoming(json: JSONObject) {
        receivedMessages.add(json)
        router.onRelayMessageReceived(json)
    }
}

class SessionRouterFlowTest {

    private fun setupTestPair(scheduler: TestSessionScheduler): Triple<SimulatedPhone, SimulatedPhone, SimulatedNetworkBus> {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()
        val networkBus = SimulatedNetworkBus()

        val phoneA = SimulatedPhone("phoneA", identityA, identityB.publicKeyDer, scheduler, networkBus)
        val phoneB = SimulatedPhone("phoneB", identityB, identityA.publicKeyDer, scheduler, networkBus)

        phoneA.peer = phoneB
        phoneB.peer = phoneA

        phoneA.initRouter()
        phoneB.initRouter()

        return Triple(phoneA, phoneB, networkBus)
    }

    @Test
    fun testFullHandshakeFlowEndToEnd() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        // Both initiate handshake on peer_present
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)
        assertTrue(phoneA.sessionActivated)
        assertTrue(phoneB.sessionActivated)
        assertNotNull(phoneA.router.activeHandshakeManager)
        assertNotNull(phoneB.router.activeHandshakeManager)

        // Verify transcripts and key consistency
        val hmOfferer = if (phoneA.router.isOfferer) phoneA.router.activeHandshakeManager!! else phoneB.router.activeHandshakeManager!!
        val hmAnswerer = if (phoneA.router.isOfferer) phoneB.router.activeHandshakeManager!! else phoneA.router.activeHandshakeManager!!
        assertTrue(hmOfferer.transcript!!.contentEquals(hmAnswerer.transcript!!))
        assertTrue(hmOfferer.sendKey!!.contentEquals(hmAnswerer.recvKey!!))
        assertTrue(hmOfferer.recvKey!!.contentEquals(hmAnswerer.sendKey!!))

        // Trickle ICE candidate
        phoneA.router.sendIceCandidate("0", 0, "candidate:1 1 UDP 2122260223 192.168.1.100 50000 typ host")
        assertEquals(1, phoneB.receivedIceCandidates.size)
        assertEquals("candidate:1 1 UDP 2122260223 192.168.1.100 50000 typ host", phoneB.receivedIceCandidates[0])

        // End of candidates
        phoneA.router.sendEndOfCandidates()
        assertTrue(phoneB.endOfCandidatesReceived)
    }

    @Test
    fun testLostHelloRecoversVia15sTimeout() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        // Drop initial hello from Phone A
        phoneA.filterOutbound = { json -> json.optString("t") != "hello" }

        phoneA.router.startHandshake()
        assertEquals(RouterState.HANDSHAKING, phoneA.router.state)
        assertNull(phoneA.reconnectRequiredReason)

        // Advance virtual time by 15 seconds
        scheduler.advanceTimeBy(15_000L)

        // Phone A times out and requests reconnect
        assertEquals(RouterState.FAILED, phoneA.router.state)
        assertEquals("Handshake timed out after 15 seconds", phoneA.reconnectRequiredReason)

        // Unblock network and restart handshake on reconnect
        phoneA.filterOutbound = { true }
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)
    }

    @Test
    fun testLostSigRecoversVia15sTimeout() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        // Drop sig from Phone B
        phoneB.filterOutbound = { json -> json.optString("t") != "sig" }

        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        assertNotEquals(RouterState.ACTIVE, phoneA.router.state)

        // Advance 15s
        scheduler.advanceTimeBy(15_000L)

        assertEquals("Handshake timed out after 15 seconds", phoneA.reconnectRequiredReason)

        // Reconnect and restart handshake succeeds
        phoneB.filterOutbound = { true }
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)
    }

    @Test
    fun testRepeatedHelloIgnored() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        val initialSentCountA = phoneA.sentMessages.size

        // Resend the same hello from Phone B to Phone A
        val helloFromB = phoneB.sentMessages.first { it.optString("t") == "hello" }
        networkBus.enqueue(phoneA, helloFromB)

        // Phone A should ignore it: no new messages sent, no change to state
        assertEquals(initialSentCountA, phoneA.sentMessages.size)
        assertEquals(RouterState.ACTIVE, phoneA.router.state)
    }

    @Test
    fun testNewNonceHelloRestartsUnfinishedHandshakeWithoutDeadlock() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        // Drop outbound messages from Phone B so Phone A remains in an unfinished handshake
        phoneB.filterOutbound = { false }

        // Phone A starts handshake and sends initial hello
        phoneA.router.startHandshake()
        val initialHelloA = phoneA.sentMessages.first { it.optString("t") == "hello" }

        // Phone B received initial hello, but Phone A has not received Phone B's reply
        assertEquals(1, phoneB.receivedMessages.size)
        assertEquals(RouterState.HANDSHAKING, phoneA.router.state)

        // Phone B unblocks network
        phoneB.filterOutbound = { true }

        // Phone A restarts its unfinished handshake with a NEW nonce (e.g. after timeout)
        phoneA.router.startHandshake()
        val restartedHelloA = phoneA.sentMessages.last { it.optString("t") == "hello" }
        assertNotEquals(initialHelloA.getString("n"), restartedHelloA.getString("n"))

        // Phone B receives restarted hello with new nonce: discards unfinished handshake, starts fresh session, and completes
        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)
    }

    @Test
    fun testForgedHelloDuringActiveSessionLeavesActiveKeysUntouched() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        // Complete normal handshake
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()
        assertEquals(RouterState.ACTIVE, phoneA.router.state)

        val activeSendKey = phoneA.router.activeHandshakeManager!!.sendKey!!.copyOf()
        val activeRecvKey = phoneA.router.activeHandshakeManager!!.recvKey!!.copyOf()

        // Block Phone A from sending attacker responses to legitimate Phone B
        phoneA.filterOutbound = { false }

        // Inject forged hello from unknown third party
        val forgedNonce = CryptoUtils.generateRandomNonce(32)
        val forgedEphem = SessionCrypto.generateEphemeralX25519()
        val forgedHello = JSONObject().apply {
            put("t", "hello")
            put("n", CryptoUtils.toBase64Url(forgedNonce))
            put("e", CryptoUtils.toBase64Url(forgedEphem.public.encoded))
            put("proto", SessionCrypto.PROTO_VERSION)
            put("app", SessionCrypto.APP_VERSION)
        }

        networkBus.enqueue(phoneA, forgedHello)

        // Active session keys MUST remain completely untouched!
        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertTrue(activeSendKey.contentEquals(phoneA.router.activeHandshakeManager!!.sendKey!!))
        assertTrue(activeRecvKey.contentEquals(phoneA.router.activeHandshakeManager!!.recvKey!!))
        assertNotNull(phoneA.router.pendingHandshakeManager)

        // Inject forged signature created by untrusted third party
        val untrustedSigner = SoftwareIdentitySigner()
        val forgedSigBytes = untrustedSigner.sign("forged_transcript".toByteArray(Charsets.UTF_8))
        val forgedSig = JSONObject().apply {
            put("t", "sig")
            put("s", CryptoUtils.toBase64Url(forgedSigBytes))
        }
        networkBus.enqueue(phoneA, forgedSig)

        // Pending handshake discarded due to verification failure, active session remains intact
        assertNull(phoneA.router.pendingHandshakeManager)
        assertTrue(activeSendKey.contentEquals(phoneA.router.activeHandshakeManager!!.sendKey!!))
        assertTrue(activeRecvKey.contentEquals(phoneA.router.activeHandshakeManager!!.recvKey!!))
    }

    @Test
    fun testForgedEncBeforeSigDroppedWithoutAbortingSession() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        // Hold outbound messages on both so we step through the sequence deterministically
        offerer.filterOutbound = { false }
        answerer.filterOutbound = { false }

        offerer.router.startHandshake()
        answerer.router.startHandshake()

        // 1. Both exchange hellos
        val helloOfferer = offerer.sentMessages.first { it.optString("t") == "hello" }
        val helloAnswerer = answerer.sentMessages.first { it.optString("t") == "hello" }

        networkBus.enqueue(answerer, helloOfferer)
        networkBus.enqueue(offerer, helloAnswerer)

        // Offerer has computed transcript and created pipelined offer, but peerSignatureVerified is false
        assertFalse(offerer.router.currentHandshakeManager!!.peerSignatureVerified)

        // 2. Deliver forged enc to offerer BEFORE answerer's sig arrives
        val forgedEnc = JSONObject().apply {
            put("t", "enc")
            put("ctr", 1L)
            put("ct", CryptoUtils.toBase64Url("random_garbage_ciphertext".toByteArray(Charsets.UTF_8)))
        }
        networkBus.enqueue(offerer, forgedEnc)

        // Offerer must NOT have aborted! State must still be HANDSHAKING
        assertEquals(RouterState.HANDSHAKING, offerer.router.state)
        assertNull(offerer.handshakeFailedReason)

        // 3. Deliver legitimate sig from answerer
        val sigAnswerer = answerer.sentMessages.first { it.optString("t") == "sig" }
        networkBus.enqueue(offerer, sigAnswerer)
        assertTrue(offerer.router.currentHandshakeManager!!.peerSignatureVerified)

        // 4. Deliver pipelined offer from offerer to answerer (held until offerer's sig verifies)
        val pipelinedOffer = offerer.sentMessages.first { it.optString("t") == "enc" }
        networkBus.enqueue(answerer, pipelinedOffer)

        // 5. Deliver offerer's sig to answerer -> answerer verifies sig, processes held offer, sends answer
        answerer.filterOutbound = { true }
        val sigOfferer = offerer.sentMessages.first { it.optString("t") == "sig" }
        networkBus.enqueue(answerer, sigOfferer)

        // 6. Answerer delivered answer to offerer; session completes on both ends
        assertEquals(RouterState.ACTIVE, offerer.router.state)
        assertEquals(RouterState.ACTIVE, answerer.router.state)
    }

    @Test
    fun testCrashRejoinWithNewHello() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        phoneA.router.startHandshake()
        phoneB.router.startHandshake()
        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)

        val oldKeyA = phoneA.router.activeHandshakeManager!!.sendKey!!.copyOf()

        // Phone B simulates crash: wipes state and creates fresh SessionRouter with same identity
        phoneB.initRouter()
        assertEquals(RouterState.IDLE, phoneB.router.state)

        // Phone B restarts handshake (crash rejoin)
        phoneB.router.startHandshake()

        // Phone A receives new hello from Phone B, stages pending, exchanges sig, verifies, promotes to active!
        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)

        val newKeyA = phoneA.router.activeHandshakeManager!!.sendKey!!.copyOf()
        assertFalse("Rejoin must derive fresh forward-secret session keys", oldKeyA.contentEquals(newKeyA))
        assertTrue(phoneA.router.activeHandshakeManager!!.sendKey!!.contentEquals(phoneB.router.activeHandshakeManager!!.recvKey!!))
    }

    @Test
    fun testIceRestart5sRetrySendsHigherGen() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        // Disconnect answerer incoming enc messages to simulate lost restart offer
        answerer.filterOutbound = { false }
        val initialSent = offerer.sentMessages.size

        // Offerer triggers ICE restart
        offerer.router.startIceRestart()
        assertEquals(2, offerer.router.iceGeneration)
        assertEquals(initialSent + 1, offerer.sentMessages.size)

        // Advance 5 seconds: offerer must retry with higher gen (gen = 3)
        scheduler.advanceTimeBy(5_000L)
        assertEquals(3, offerer.router.iceGeneration)
        assertEquals(initialSent + 2, offerer.sentMessages.size)

        // Advance another 5 seconds: offerer retries with gen = 4
        scheduler.advanceTimeBy(5_000L)
        assertEquals(4, offerer.router.iceGeneration)
        assertEquals(initialSent + 3, offerer.sentMessages.size)
    }
}
