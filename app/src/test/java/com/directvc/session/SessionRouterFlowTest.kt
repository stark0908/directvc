package com.directvc.session

import android.content.Intent
import android.media.projection.MediaProjection
import com.directvc.call.CallState
import com.directvc.call.CallStateMachine
import com.directvc.call.DataChannelController
import com.directvc.call.DataChannelListener
import com.directvc.call.IDataChannelWrapper
import com.directvc.call.IWebRtcEngine
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.media.VideoConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription?) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}

class TestWebRtcEngine : IWebRtcEngine {
    override var isClosed: Boolean = false
    override var dataChannel: DataChannel? = null
    var createOfferCount = 0
    var lastOfferWasIceRestart: Boolean? = null
    var createAnswerCount = 0
    var closeCount = 0

    override fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int) {}
    override fun createOffer(sdpObserver: SdpObserver, isIceRestart: Boolean) {
        createOfferCount++
        lastOfferWasIceRestart = isIceRestart
        sdpObserver.onCreateSuccess(SessionDescription(SessionDescription.Type.OFFER, "v=0\r\no=test-offer 1 IN IP4 127.0.0.1\r\ns=-\r\n"))
    }
    override fun createAnswer(sdpObserver: SdpObserver) {
        createAnswerCount++
        sdpObserver.onCreateSuccess(SessionDescription(SessionDescription.Type.ANSWER, "v=0\r\no=test-ans 1 IN IP4 127.0.0.1\r\ns=-\r\n"))
    }
    override fun setLocalDescription(sdp: SessionDescription, sdpObserver: SdpObserver) { sdpObserver.onSetSuccess() }
    override fun setRemoteDescription(sdp: SessionDescription, sdpObserver: SdpObserver) { sdpObserver.onSetSuccess() }
    override fun addRemoteIceCandidate(candidate: IceCandidate) {}
    override fun setAudioEnabled(enabled: Boolean) {}
    override fun setVideoEnabled(enabled: Boolean) {}
    override fun switchCamera(handler: CameraVideoCapturer.CameraSwitchHandler?) {}
    override fun requestKeyframe() {}
    override fun applyThermalMitigation(scaleDownTo720p: Boolean, targetFps: Int) {}
    override fun startScreenShare(mediaProjectionPermissionResultData: Intent, targetWidth: Int, targetHeight: Int, projectionCallback: MediaProjection.Callback) {}
    override fun updateScreenShareResolution(targetWidth: Int, targetHeight: Int) {}
    override fun stopScreenShare() {}
    override fun close() {
        isClosed = true
        closeCount++
    }
}

class TestDataChannelWrapper(
    var state: DataChannel.State = DataChannel.State.OPEN
) : IDataChannelWrapper {
    val sentJsons = mutableListOf<JSONObject>()
    var observer: DataChannel.Observer? = null

    override fun state(): DataChannel.State = state

    override fun send(buffer: DataChannel.Buffer): Boolean {
        if (state != DataChannel.State.OPEN) return false
        val bytes = ByteArray(buffer.data.remaining())
        buffer.data.get(bytes)
        try {
            sentJsons.add(JSONObject(String(bytes, Charsets.UTF_8)))
        } catch (_: Exception) {}
        return true
    }

    override fun registerObserver(observer: DataChannel.Observer) {
        this.observer = observer
    }

    override fun unregisterObserver() {
        this.observer = null
    }

    override fun close() {
        state = DataChannel.State.CLOSED
    }

    fun deliver(json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        val buf = DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), false)
        observer?.onMessage(buf)
    }
}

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
    var sessionReplaced = false
    var handshakeFailedReason: String? = null
    var reconnectRequiredReason: String? = null
    val sentMessages = mutableListOf<JSONObject>()
    val receivedMessages = mutableListOf<JSONObject>()

    var currentEngine: TestWebRtcEngine? = null
    val allCreatedEngines = mutableListOf<TestWebRtcEngine>()
    var lastOfferWasIceRestart: Boolean? = null
    val callStateMachine = CallStateMachine()
    val dataChannelWrapper = TestDataChannelWrapper(DataChannel.State.CLOSED)
    lateinit var dataChannelController: DataChannelController

    var daemonAuthenticated = true
    var pendingRecoveryPayload: JSONObject? = null

    fun initRouter() {
        dataChannelController = DataChannelController(object : DataChannelListener {
            override fun onEndCallReceived() {}
            override fun onCameraStateChanged(isOn: Boolean) {}
            override fun onPausedStateChanged(isPaused: Boolean) {}
            override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {}
            override fun onReconnectRequested() {
                handleIncomingReconnect()
            }
            override fun onEncryptedMessageReceived(encJson: JSONObject) {
                deliverIncoming(encJson)
            }
            override fun onKeyframeRequested() {}
        })
        dataChannelController.channelWrapper = dataChannelWrapper

        router = SessionRouter(
            localSigner = signer,
            pinnedPeerPublicKey = peerPublicKey,
            scheduler = scheduler,
            listener = object : SessionRouterListener {
                override fun sendRelayMessage(json: JSONObject) {
                    sendRelayOrRecoveryPayload(json)
                }

                override fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (sdp: String) -> Unit) {
                    lastOfferWasIceRestart = isIceRestart
                    if (!isIceRestart && callStateMachine.currentState != CallState.RECONNECTING) {
                        callStateMachine.transitionTo(CallState.CONNECTING)
                    }
                    val sdp = "v=0\r\no=$name-$gen 1 IN IP4 127.0.0.1\r\ns=-\r\n"
                    activeOfferSdp = sdp
                    currentEngine?.createOffer(SimpleSdpObserver(), isIceRestart = isIceRestart)
                    onOfferReady(sdp)
                }

                override fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (sdp: String) -> Unit) {
                    if (gen <= 1 && callStateMachine.currentState != CallState.RECONNECTING) {
                        callStateMachine.transitionTo(CallState.CONNECTING)
                    }
                    activeOfferSdp = sdp
                    val answer = "v=0\r\no=$name-ans-$gen 1 IN IP4 127.0.0.1\r\ns=-\r\n"
                    activeAnswerSdp = answer
                    currentEngine?.createAnswer(SimpleSdpObserver())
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
                    dataChannelWrapper.state = DataChannel.State.OPEN
                    callStateMachine.transitionTo(CallState.CONNECTED)
                }

                override fun onSessionReplaced(isOfferer: Boolean) {
                    sessionReplaced = true
                    createAndReplaceEngine(isOfferer)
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

    fun onPeerPresent() {
        if (callStateMachine.currentState == CallState.RECONNECTING) {
            flushPendingRecoveryOfferIfReady()
            return
        }
        createAndReplaceEngine(router.isOfferer)
        callStateMachine.transitionTo(CallState.HANDSHAKE)
        router.startHandshake()
    }

    fun createAndReplaceEngine(isOfferer: Boolean) {
        currentEngine?.close()
        val engine = TestWebRtcEngine()
        currentEngine = engine
        allCreatedEngines.add(engine)
    }

    fun sendRelayOrRecoveryPayload(json: JSONObject) {
        sentMessages.add(json)
        val isEnc = json.optString("t") == "enc"
        if (isEnc && dataChannelController.isDataChannelOpen()) {
            if (dataChannelController.sendEncryptedPayload(json)) {
                if (filterOutbound(json)) {
                    peer?.let { networkBus.enqueue(it, json) }
                }
                return
            }
        }

        if (daemonAuthenticated) {
            if (filterOutbound(json)) {
                peer?.let { networkBus.enqueue(it, json) }
            }
        } else {
            if (isEnc) {
                pendingRecoveryPayload = json
            }
        }
    }

    fun flushPendingRecoveryOfferIfReady() {
        val pending = pendingRecoveryPayload ?: return
        if (daemonAuthenticated) {
            if (filterOutbound(pending)) {
                peer?.let { networkBus.enqueue(it, pending) }
            }
            pendingRecoveryPayload = null
        }
    }

    fun handleConnectionLossTriggerReconnect() {
        if (callStateMachine.currentState == CallState.RECONNECTING) {
            return
        }
        callStateMachine.transitionTo(CallState.RECONNECTING)
        dataChannelController.sendReconnect()
        router.startIceRestart()
    }

    fun handleIncomingReconnect() {
        if (callStateMachine.currentState == CallState.RECONNECTING) {
            return
        }
        callStateMachine.transitionTo(CallState.RECONNECTING)
        router.startIceRestart()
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

    @Test
    fun testIceRestartSetsIceRestartFlagAndStaysInReconnecting() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        phoneA.createAndReplaceEngine(phoneA.router.isOfferer)
        phoneB.createAndReplaceEngine(phoneB.router.isOfferer)
        phoneA.callStateMachine.transitionTo(CallState.HANDSHAKE)
        phoneB.callStateMachine.transitionTo(CallState.HANDSHAKE)

        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        assertEquals(CallState.CONNECTED, phoneA.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, phoneB.callStateMachine.currentState)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        // Simulate network loss triggering reconnect
        offerer.handleConnectionLossTriggerReconnect()
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)

        // Verify that the offerer's engine received createOffer with isIceRestart == true
        assertTrue("createOffer must be called with isIceRestart == true", offerer.lastOfferWasIceRestart == true)
        assertTrue("Underlying engine must have recorded isIceRestart == true", offerer.currentEngine?.lastOfferWasIceRestart == true)

        // Offerer must STAY in RECONNECTING (never transition to CONNECTING with 20s timeout)
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)

        // Hold data channel so answerer receives the restart offer via network bus
        offerer.dataChannelWrapper.state = DataChannel.State.CLOSED
        answerer.dataChannelWrapper.state = DataChannel.State.CLOSED
        answerer.handleIncomingReconnect()
        assertEquals(CallState.RECONNECTING, answerer.callStateMachine.currentState)

        // Deliver restart offer to answerer
        val restartOffer = offerer.sentMessages.last { it.optString("t") == "enc" }
        networkBus.enqueue(answerer, restartOffer)

        // Answerer must also STAY in RECONNECTING
        assertEquals(CallState.RECONNECTING, answerer.callStateMachine.currentState)

        // Deliver restart answer to offerer
        val restartAnswer = answerer.sentMessages.last { it.optString("t") == "enc" }
        networkBus.enqueue(offerer, restartAnswer)

        // Offerer accepted answer and stays in RECONNECTING until media reconnects
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)
    }

    @Test
    fun testOldEngineClosedAndOnlyOnePeerConnectionExists() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        phoneA.onPeerPresent()
        phoneB.onPeerPresent()

        val engine1 = phoneA.currentEngine
        assertNotNull(engine1)
        assertFalse(engine1!!.isClosed)

        // Rejoin / replace session: must close old engine first
        phoneA.onPeerPresent()
        assertTrue("Previous engine must be closed", engine1.isClosed)
        val engine2 = phoneA.currentEngine
        assertNotNull(engine2)
        assertFalse(engine2!!.isClosed)
        assertNotEquals(engine1, engine2)

        // Count unclosed engines across all created engines
        val unclosedCount = phoneA.allCreatedEngines.count { !it.isClosed }
        assertEquals("Only one unclosed WebRTC engine may exist at any time", 1, unclosedCount)

        // peer_present during RECONNECTING must NOT create another engine
        phoneA.handleConnectionLossTriggerReconnect()
        assertEquals(CallState.RECONNECTING, phoneA.callStateMachine.currentState)
        val engineBeforePeerPresent = phoneA.currentEngine

        phoneA.onPeerPresent()
        assertEquals("peer_present during recovery must not create a new engine", engineBeforePeerPresent, phoneA.currentEngine)
        assertEquals(1, phoneA.allCreatedEngines.count { !it.isClosed })
    }

    @Test
    fun testDataChannelPathUsedForRecoveryWhenOpenOtherwiseDaemon() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        phoneA.onPeerPresent()
        phoneB.onPeerPresent()

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB

        // Case 1: Data channel is OPEN -> recovery enc payload must be sent over the data channel
        offerer.dataChannelWrapper.sentJsons.clear()
        offerer.handleConnectionLossTriggerReconnect()
        assertTrue("When data channel is open, recovery enc messages must be sent over it", offerer.dataChannelWrapper.sentJsons.isNotEmpty())

        // Case 2: Data channel is CLOSED -> recovery enc payload sent via daemon relay
        offerer.dataChannelWrapper.state = DataChannel.State.CLOSED
        val sentBefore = offerer.sentMessages.size
        offerer.router.startIceRestart()
        val sentAfter = offerer.sentMessages.size
        assertTrue("When data channel is closed, recovery payload must be sent to daemon", sentAfter > sentBefore)

        // Case 3: Neither ready (daemon unauthenticated) -> payload is held until authenticated
        offerer.daemonAuthenticated = false
        offerer.pendingRecoveryPayload = null
        offerer.router.startIceRestart()
        assertNotNull("Recovery offer must be held if daemon is unauthenticated", offerer.pendingRecoveryPayload)

        // Once daemon authenticates, flush pending offer
        offerer.daemonAuthenticated = true
        offerer.flushPendingRecoveryOfferIfReady()
        assertNull("Pending recovery offer must be flushed after authentication", offerer.pendingRecoveryPayload)
    }

    @Test
    fun testReconnectDoesNotLoopAndAlreadyReconnectingIgnoresIt() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        phoneA.onPeerPresent()
        phoneB.onPeerPresent()

        phoneB.dataChannelWrapper.sentJsons.clear()

        // Phone B receives reconnect from peer
        phoneB.handleIncomingReconnect()
        assertEquals(CallState.RECONNECTING, phoneB.callStateMachine.currentState)

        // Phone B must NOT send reconnect back to peer!
        val sentReconnects = phoneB.dataChannelWrapper.sentJsons.filter { it.optString("t") == "reconnect" }
        assertEquals("Receiving reconnect must not send one back (no loops)", 0, sentReconnects.size)

        // Phone B receives ANOTHER reconnect while already in RECONNECTING -> must ignore it
        val routerRestartGenBefore = phoneB.router.iceGeneration
        phoneB.handleIncomingReconnect()
        assertEquals("Already reconnecting phone must ignore subsequent reconnects", routerRestartGenBefore, phoneB.router.iceGeneration)
    }

    @Test
    fun testForgedHelloDuringSessionDoesNotBlockValidEncMessagesAndTimesOut() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        phoneA.onPeerPresent()
        phoneB.onPeerPresent()

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        val activeEngineCount = answerer.currentEngine?.createOfferCount ?: 0

        // Attacker injects forged hello into answerer during active call
        // Attacker is a 3rd party, so answerer's hello/sig response is not delivered to offerer
        answerer.filterOutbound = { msg ->
            val type = msg.optString("t")
            type != "hello" && type != "sig"
        }
        val forgedNonce = CryptoUtils.generateRandomNonce(32)
        val forgedEphem = SessionCrypto.generateEphemeralX25519()
        val forgedHello = JSONObject().apply {
            put("t", "hello")
            put("n", CryptoUtils.toBase64Url(forgedNonce))
            put("e", CryptoUtils.toBase64Url(forgedEphem.public.encoded))
            put("proto", SessionCrypto.PROTO_VERSION)
            put("app", SessionCrypto.APP_VERSION)
        }
        answerer.deliverIncoming(forgedHello)

        // Verify: NO new offer or WebRTC change on answerer!
        assertEquals("Forged hello must not cause new offer before sig verifies", activeEngineCount, answerer.currentEngine?.createOfferCount ?: 0)
        assertNotNull(answerer.router.pendingHandshakeManager)

        // Legitimate offerer trickles an ICE candidate on the active session
        val candMsg = "candidate:42 1 UDP 2122260223 192.168.1.1 50000 typ host"
        val encCand = offerer.router.activeHandshakeManager!!.createEncryptedIceCandidate("0", 0, candMsg)

        // Deliver legitimate enc candidate to answerer while pending handshake is staged
        answerer.deliverIncoming(encCand)

        // Must NOT be blocked! Active session must receive and process it
        assertTrue("Valid enc messages must reach active session despite pending handshake", answerer.receivedIceCandidates.contains(candMsg))

        // Advance 15s: pending handshake times out and clears, active session continues untouched
        scheduler.advanceTimeBy(15_000L)
        assertNull("Uncompleted pending handshake must time out and clear", answerer.router.pendingHandshakeManager)
        assertEquals(RouterState.ACTIVE, answerer.router.state)
    }

    @Test
    fun testAnswerChecksGenAndOfferHash() {
        val identity1 = SoftwareIdentitySigner()
        val identity2 = SoftwareIdentitySigner()

        val is1Lower = CryptoUtils.compareByteArrays(identity1.publicKeyDer, identity2.publicKeyDer) < 0
        val identityOfferer = if (is1Lower) identity1 else identity2
        val identityAnswerer = if (is1Lower) identity2 else identity1

        val offerer = SessionHandshakeManager(identityOfferer, identityAnswerer.publicKeyDer)
        val answerer = SessionHandshakeManager(identityAnswerer, identityOfferer.publicKeyDer)

        val helloA = offerer.startSession()
        val helloB = answerer.startSession()

        val sigB = answerer.handlePeerHello(helloA)
        val sigA = offerer.handlePeerHello(helloB)

        val offerSdpGen1 = "v=0\r\no=offerer-1 1 IN IP4 127.0.0.1\r\ns=-\r\n"
        val encOfferGen1 = offerer.createEncryptedOffer(offerSdpGen1, gen = 1)

        val offerSdpGen2 = "v=0\r\no=offerer-2 1 IN IP4 127.0.0.1\r\ns=-\r\n"
        val encOfferGen2 = offerer.createEncryptedOffer(offerSdpGen2, gen = 2)

        answerer.handlePeerSig(sigA)
        offerer.handlePeerSig(sigB)

        // 1. Answer with older gen (gen = 1 when currentOfferGen = 2) must be dropped
        val oldGenAnswer = answerer.createEncryptedAnswer("v=0\r\no=ans-1\r\n", offerSdpGen1, gen = 1)
        val dropped = offerer.receiveEncryptedAnswer(oldGenAnswer)
        assertNull("Answer for older gen must be dropped", dropped)

        // 2. Valid answer with current gen (gen = 2) and matching offer_hash must be accepted
        val validAnswer = answerer.createEncryptedAnswer("v=0\r\no=ans-2\r\n", offerSdpGen2, gen = 2)
        val accepted = offerer.receiveEncryptedAnswer(validAnswer)
        assertNotNull("Valid answer with matching gen and offer_hash must be accepted", accepted)
        assertEquals(2, accepted!!.getInt("gen"))

        // 3. Tampered offer_hash on answer must throw SecurityException and abort session
        val tamperedOfferHashAnswer = answerer.createEncryptedAnswer("v=0\r\no=ans-2\r\n", "v=0\r\nwrong_offer\r\n", gen = 2)
        try {
            offerer.receiveEncryptedAnswer(tamperedOfferHashAnswer)
            fail("Expected SecurityException on mismatched offer_hash")
        } catch (_: SecurityException) {}
    }

    @Test
    fun testConcurrentSendsNeverReuseCounter() {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()

        val manager = SessionHandshakeManager(identityA, identityB.publicKeyDer)
        manager.startSession()

        // Derive test keys
        val sharedSecret = ByteArray(32) { 0x01 }
        val transcript = ByteArray(32) { 0x02 }
        val (sendKey, recvKey) = SessionCrypto.deriveSessionKeys(sharedSecret, transcript)

        // Access sendKey via reflection or test helper
        val sendKeyField = SessionHandshakeManager::class.java.getDeclaredField("sendKey")
        sendKeyField.isAccessible = true
        sendKeyField.set(manager, sendKey)

        val allocatedCounters = ConcurrentHashMap.newKeySet<Long>()
        val threadCount = 50
        val executor = Executors.newFixedThreadPool(10)

        for (i in 1..threadCount) {
            executor.submit {
                val payload = JSONObject().apply { put("test", i) }
                val enc = manager.encryptPayload(payload)
                val ctr = enc.getLong("ctr")
                allocatedCounters.add(ctr)
            }
        }

        executor.shutdown()
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))

        // All 50 counters must be strictly unique, from 1 to 50
        assertEquals("All allocated counters must be strictly unique", threadCount, allocatedCounters.size)
        for (expectedCtr in 1L..threadCount.toLong()) {
            assertTrue("Counter $expectedCtr must have been allocated exactly once", allocatedCounters.contains(expectedCtr))
        }
    }
}
