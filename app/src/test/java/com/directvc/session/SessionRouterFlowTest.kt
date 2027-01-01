package com.directvc.session

import android.content.Intent
import android.media.projection.MediaProjection
import com.directvc.call.CallState
import com.directvc.call.CallStateListener
import com.directvc.call.CallStateMachine
import com.directvc.call.DataChannelController
import com.directvc.call.DataChannelListener
import com.directvc.call.DataPipe
import com.directvc.call.IWebRtcEngine
import com.directvc.call.RecoveryCoordinator
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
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
    var audioTransmissionEnabled = true
    var videoTransmissionEnabled = true

    override fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int?) {}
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
    override fun setAudioEnabled(enabled: Boolean) { audioTransmissionEnabled = enabled }
    override fun setVideoEnabled(enabled: Boolean) { videoTransmissionEnabled = enabled }
    override fun switchCamera(handler: CameraVideoCapturer.CameraSwitchHandler?) {}
    override fun requestKeyframe() {}
    override fun startScreenShare(mediaProjectionPermissionResultData: Intent, targetWidth: Int, targetHeight: Int, projectionCallback: MediaProjection.Callback) {}
    override fun updateScreenShareResolution(targetWidth: Int, targetHeight: Int) {}
    override fun setScreenShareTrackEnabled(enabled: Boolean) {}
    override fun stopScreenShare() {}
    override fun close() {
        isClosed = true
        closeCount++
    }
}

class TestDataPipe(override var isOpen: Boolean = false) : DataPipe {
    val sentJsons = mutableListOf<JSONObject>()
    var otherEnd: TestDataPipe? = null
    private var receive: ((ByteArray) -> Unit)? = null

    override fun send(data: ByteArray): Boolean {
        if (!isOpen) return false
        try {
            sentJsons.add(JSONObject(String(data, Charsets.UTF_8)))
        } catch (_: Exception) {}
        otherEnd?.let { if (it.isOpen) it.receive?.invoke(data) }
        return true
    }

    override fun listen(onState: () -> Unit, onMessage: (ByteArray) -> Unit) {
        receive = onMessage
    }

    override fun stopListening() {
        receive = null
    }

    override fun close() {
        isOpen = false
    }

    fun deliver(json: JSONObject) {
        receive?.invoke(json.toString().toByteArray(Charsets.UTF_8))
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
    val queue = ArrayDeque<Pair<SimulatedPhone, JSONObject>>()
    var delivering = false
    var paused = false

    fun flush() {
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

    fun enqueue(target: SimulatedPhone, json: JSONObject) {
        queue.add(Pair(target, json))
        if (!paused) {
            flush()
        }
    }
}

class FakeSignalingDaemon(
    val scheduler: TestSessionScheduler,
    var connectDelayMs: Long = 300L
) {
    class Session(
        val phone: SimulatedPhone,
        val keyB64: String,
        var isConnecting: Boolean,
        var isConnected: Boolean,
        var isAuthenticated: Boolean
    )

    private val sessions = mutableMapOf<String, Session>()
    val closedWith4409 = mutableListOf<String>()

    fun isClientAuthenticated(phone: SimulatedPhone): Boolean {
        val keyB64 = CryptoUtils.toBase64Url(phone.signer.publicKeyDer)
        return sessions[keyB64]?.isAuthenticated == true
    }

    fun isClientConnected(phone: SimulatedPhone): Boolean {
        val keyB64 = CryptoUtils.toBase64Url(phone.signer.publicKeyDer)
        return sessions[keyB64]?.isConnected == true
    }

    fun connect(phone: SimulatedPhone) {
        val keyB64 = CryptoUtils.toBase64Url(phone.signer.publicKeyDer)
        val existing = sessions[keyB64]

        // Rule: SignalingClient.connect() does nothing if a socket is already connecting or open
        if (existing != null && (existing.isConnecting || existing.isConnected)) {
            return
        }

        val session = Session(phone, keyB64, isConnecting = true, isConnected = false, isAuthenticated = false)
        sessions[keyB64] = session

        // Rule: a connect takes time
        scheduler.postDelayed(connectDelayMs, session) {
            if (sessions[keyB64] === session) {
                session.isConnecting = false
                session.isConnected = true
                session.isAuthenticated = true

                phone.recoveryCoordinator.flushPendingRecoveryPayloadsIfReady()

                val peerKeyB64 = CryptoUtils.toBase64Url(phone.peerPublicKey)
                val peerSession = sessions[peerKeyB64]
                if (peerSession != null && peerSession.isAuthenticated) {
                    if (phone.callStateMachine.currentState == CallState.WAITING_FOR_PEER) {
                        phone.onPeerPresent()
                    }
                    if (peerSession.phone.callStateMachine.currentState == CallState.WAITING_FOR_PEER) {
                        peerSession.phone.onPeerPresent()
                    }
                }
            }
        }
    }

    fun forceSecondConnectionWithSameKey(phone: SimulatedPhone) {
        val keyB64 = CryptoUtils.toBase64Url(phone.signer.publicKeyDer)
        val existing = sessions[keyB64]
        if (existing != null && (existing.isConnected || existing.isConnecting)) {
            existing.isConnected = false
            existing.isConnecting = false
            existing.isAuthenticated = false
            closedWith4409.add(keyB64)
        }
        val newSession = Session(phone, keyB64, isConnecting = true, isConnected = false, isAuthenticated = false)
        sessions[keyB64] = newSession
        scheduler.postDelayed(connectDelayMs, newSession) {
            if (sessions[keyB64] === newSession) {
                newSession.isConnecting = false
                newSession.isConnected = true
                newSession.isAuthenticated = true
            }
        }
    }

    fun disconnect(phone: SimulatedPhone) {
        val keyB64 = CryptoUtils.toBase64Url(phone.signer.publicKeyDer)
        sessions.remove(keyB64)
    }

    fun sendRelay(fromPhone: SimulatedPhone, json: JSONObject) {
        val peerKeyB64 = CryptoUtils.toBase64Url(fromPhone.peerPublicKey)
        val peerSession = sessions[peerKeyB64]

        // Rule: the peer only receives relays while it is connected
        if (peerSession != null && peerSession.isConnected && peerSession.isAuthenticated) {
            peerSession.phone.deliverIncoming(json)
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
    var daemon: FakeSignalingDaemon? = null
    lateinit var router: SessionRouter
    var peer: SimulatedPhone? = null
    var activeOfferSdp: String? = null
    var activeAnswerSdp: String? = null
    val receivedIceCandidates = mutableListOf<String>()
    var endOfCandidatesReceived = false
    var sessionActivated = false
    var sessionReplaced = false
    var handshakeFailedReason: String? = null
    var handshakeTimedOut = false
    var remoteHangupCount = 0
    val sentMessages = mutableListOf<JSONObject>()
    val receivedMessages = mutableListOf<JSONObject>()

    var currentEngine: TestWebRtcEngine? = null
    val allCreatedEngines = mutableListOf<TestWebRtcEngine>()
    var lastOfferWasIceRestart: Boolean? = null
    val callStateMachine = CallStateMachine(scheduler = scheduler)
    val dataPipe = TestDataPipe()
    lateinit var dataChannelController: DataChannelController
    lateinit var recoveryCoordinator: RecoveryCoordinator

    var daemonAuthenticated = true

    var answersMade = 0
    var answersTaken = 0
    /** Set to answer only later, as real WebRTC does. */
    var heldAnswers: MutableList<() -> Unit>? = null

    var pendingRecoveryPayload: JSONObject?
        get() = recoveryCoordinator.pendingRecoveryPayloads.firstOrNull()
        set(value) {
            recoveryCoordinator.pendingRecoveryPayloads.clear()
            if (value != null) {
                recoveryCoordinator.pendingRecoveryPayloads.add(value)
            }
        }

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
        dataChannelController.channel = dataPipe

        router = SessionRouter(
            localSigner = signer,
            pinnedPeerPublicKey = peerPublicKey,
            scheduler = scheduler,
            listener = object : SessionRouterListener {
                override fun sendRelayMessage(json: JSONObject) {
                    recoveryCoordinator.sendRelayOrRecoveryPayload(json)
                }

                override fun sendTerminalMessage(json: JSONObject) {
                    recoveryCoordinator.sendTerminalPayload(json)
                }

                override fun onEndCallReceived() {
                    remoteHangupCount++
                    callStateMachine.transitionTo(CallState.CALL_ENDED)
                    recoveryCoordinator.stop()
                }

                override fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (sdp: String) -> Unit) {
                    lastOfferWasIceRestart = isIceRestart
                    if (!isIceRestart && callStateMachine.currentState != CallState.HANDSHAKE && callStateMachine.currentState != CallState.RECONNECTING) {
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
                    answersMade++
                    heldAnswers?.add { onAnswerReady(answer) } ?: onAnswerReady(answer)
                }

                override fun onAnswerReceived(sdp: String, gen: Int) {
                    answersTaken++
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
                    dataPipe.isOpen = true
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

                override fun onHandshakeTimeout() {
                    handshakeTimedOut = true
                    recoveryCoordinator.handleHandshakeTimeout()
                }

                override fun onPeerSignatureVerified() {
                    if (callStateMachine.currentState != CallState.RECONNECTING) {
                        callStateMachine.transitionTo(CallState.CONNECTING)
                    }
                }
            }
        )

        recoveryCoordinator = RecoveryCoordinator(
            callStateMachine = callStateMachine,
            sessionRouter = router,
            dataChannelController = dataChannelController,
            sendDaemonRelay = { json ->
                sentMessages.add(json)
                if (filterOutbound(json)) {
                    val d = daemon
                    if (d != null) {
                        d.sendRelay(this, json)
                    } else {
                        peer?.let { networkBus.enqueue(it, json) }
                    }
                }
            },
            isDaemonAuthenticated = { daemon?.isClientAuthenticated(this) ?: daemonAuthenticated },
            connectDaemon = {
                val d = daemon
                if (d != null) {
                    d.connect(this)
                } else {
                    daemonAuthenticated = true
                }
            },
            disconnectDaemon = {
                val d = daemon
                if (d != null) {
                    d.disconnect(this)
                } else {
                    daemonAuthenticated = false
                }
            },
            createEngine = { isOfferer ->
                createAndReplaceEngine(isOfferer)
                currentEngine!!
            },
            closeEngine = {
                currentEngine?.close()
                currentEngine = null
            }
        )

        callStateMachine.listener = object : CallStateListener {
            override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
                if (oldState == CallState.HANDSHAKE && newState == CallState.WAITING_FOR_PEER) {
                    handshakeTimedOut = true
                    recoveryCoordinator.handleHandshakeTimeout()
                } else if (newState == CallState.RECOVERY_FAILED) {
                    recoveryCoordinator.handleRecoveryFailure()
                }
            }
        }
    }

    fun onPeerPresent() {
        recoveryCoordinator.onPeerPresent()
    }

    fun createAndReplaceEngine(isOfferer: Boolean) {
        currentEngine?.close()
        val engine = TestWebRtcEngine()
        currentEngine = engine
        allCreatedEngines.add(engine)
    }

    fun sendRelayOrRecoveryPayload(json: JSONObject) {
        sentMessages.add(json)
        recoveryCoordinator.sendRelayOrRecoveryPayload(json)
    }

    fun flushPendingRecoveryOfferIfReady() {
        recoveryCoordinator.flushPendingRecoveryPayloadsIfReady()
    }

    fun handleConnectionLossTriggerReconnect() {
        recoveryCoordinator.triggerReconnect()
    }

    fun handleIncomingReconnect() {
        recoveryCoordinator.handleIncomingReconnect()
    }

    fun deliverIncoming(json: JSONObject) {
        receivedMessages.add(json)
        router.onRelayMessageReceived(json)
    }
}

class SessionRouterFlowTest {

    @Test
    fun remoteHangupUsesDaemonWhenOpenDataChannelDropsMessages() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, bus) = setupTestPair(scheduler)
        onPeersPresent(phoneA, phoneB, bus)
        phoneA.dataPipe.otherEnd = null
        assertTrue(phoneA.router.sendEndCall())
        assertEquals(CallState.CALL_ENDED, phoneB.callStateMachine.currentState)
        assertEquals(1, phoneB.remoteHangupCount)
        phoneB.recoveryCoordinator.triggerReconnect()
        phoneB.recoveryCoordinator.handleIncomingReconnect()
        scheduler.advanceTimeBy(65_000)
        assertEquals(CallState.CALL_ENDED, phoneB.callStateMachine.currentState)
    }

    @Test
    fun remoteHangupOverBothPathsIsHandledOnce() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, bus) = setupTestPair(scheduler)
        onPeersPresent(phoneA, phoneB, bus)
        assertTrue(phoneA.router.sendEndCall())
        assertEquals(1, phoneB.remoteHangupCount)
        assertEquals(CallState.CALL_ENDED, phoneB.callStateMachine.currentState)
    }

    @Test
    fun unencryptedOrForgedHangupCannotEndVerifiedSession() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, bus) = setupTestPair(scheduler)
        onPeersPresent(phoneA, phoneB, bus)
        phoneB.router.onRelayMessageReceived(JSONObject().put("t", "end_call"))
        phoneB.router.onRelayMessageReceived(JSONObject().put("t", "enc").put("ctr", 999).put("ct", "forged"))
        assertEquals(0, phoneB.remoteHangupCount)
        assertEquals(CallState.CONNECTED, phoneB.callStateMachine.currentState)
    }

    private fun setupTestPair(scheduler: TestSessionScheduler): Triple<SimulatedPhone, SimulatedPhone, SimulatedNetworkBus> {
        val identityA = SoftwareIdentitySigner()
        val identityB = SoftwareIdentitySigner()
        val networkBus = SimulatedNetworkBus()

        val phoneA = SimulatedPhone("phoneA", identityA, identityB.publicKeyDer, scheduler, networkBus)
        val phoneB = SimulatedPhone("phoneB", identityB, identityA.publicKeyDer, scheduler, networkBus)

        phoneA.peer = phoneB
        phoneB.peer = phoneA

        phoneA.dataPipe.otherEnd = phoneB.dataPipe
        phoneB.dataPipe.otherEnd = phoneA.dataPipe

        phoneA.initRouter()
        phoneB.initRouter()

        return Triple(phoneA, phoneB, networkBus)
    }

    private fun onPeersPresent(phoneA: SimulatedPhone, phoneB: SimulatedPhone, bus: SimulatedNetworkBus) {
        bus.paused = true
        phoneA.onPeerPresent()
        phoneB.onPeerPresent()
        bus.paused = false
        bus.flush()
    }

    @Test
    fun testSignalingOutageKeepsOriginalRecoveryDeadline() {
        val scheduler = TestSessionScheduler()
        val (a, b, bus) = setupTestPair(scheduler)
        onPeersPresent(a, b, bus)
        a.filterOutbound = { false }
        b.filterOutbound = { false }
        a.recoveryCoordinator.triggerReconnect()
        val engine = a.currentEngine!!
        scheduler.advanceTimeBy(30_000L)
        assertFalse(a.recoveryCoordinator.onServerUnreachable("offline"))
        assertEquals(CallState.RECONNECTING, a.callStateMachine.currentState)
        scheduler.advanceTimeBy(30_000L)
        assertEquals(CallState.WAITING_FOR_PEER, a.callStateMachine.currentState)
        assertTrue(engine.isClosed)
        assertTrue(a.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())
    }

    @Test
    fun testStopCancelsRestartAndIgnoresLateRecoveryWork() {
        val scheduler = TestSessionScheduler()
        val (a, b, bus) = setupTestPair(scheduler)
        onPeersPresent(a, b, bus)
        val offerer = if (a.router.isOfferer) a else b
        bus.paused = true
        offerer.recoveryCoordinator.triggerReconnect()
        val handshake = offerer.router.activeHandshakeManager!!
        offerer.pendingRecoveryPayload = JSONObject().put("t", "enc")
        offerer.recoveryCoordinator.stop()
        offerer.callStateMachine.transitionTo(CallState.CALL_ENDED)
        val sent = offerer.sentMessages.size
        scheduler.advanceTimeBy(70_000L)
        offerer.recoveryCoordinator.triggerReconnect()
        offerer.recoveryCoordinator.sendRelayOrRecoveryPayload(JSONObject().put("t", "enc"))
        assertEquals(sent, offerer.sentMessages.size)
        assertEquals(RouterState.IDLE, offerer.router.state)
        assertEquals(CallState.CALL_ENDED, offerer.callStateMachine.currentState)
        assertNull(handshake.sendKey)
        assertTrue(offerer.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())
    }

    @Test
    fun testRejoinStopsOldRecoveryWithoutDroppingSharedSignalingConnection() {
        val scheduler = TestSessionScheduler()
        val (a, b, bus) = setupTestPair(scheduler)
        onPeersPresent(a, b, bus)
        val engine = a.currentEngine!!
        a.recoveryCoordinator.stop(keepConnection = true)
        assertTrue(a.daemonAuthenticated)
        assertTrue(engine.isClosed)
        assertEquals(RouterState.IDLE, a.router.state)
        assertTrue(a.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())
    }

    @Test
    fun testOfferCallbackAfterResetIsIgnored() {
        val scheduler = TestSessionScheduler()
        val (a, b, _) = setupTestPair(scheduler)
        val offerer = if (a.router.isOfferer) a else b
        val answerer = if (a.router.isOfferer) b else a
        var ready: ((String) -> Unit)? = null
        val sent = mutableListOf<JSONObject>()
        val router = SessionRouter(offerer.signer, offerer.peerPublicKey,
            object : SessionRouterListener by offerer.router.listener {
                override fun sendRelayMessage(json: JSONObject) { sent.add(json) }
                override fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (String) -> Unit) {
                    ready = onOfferReady
                }
            }, scheduler)
        router.startHandshake()
        val peer = SessionHandshakeManager(answerer.signer, offerer.signer.publicKeyDer)
        router.onRelayMessageReceived(peer.startSession())
        assertNotNull(ready)
        router.reset()
        val before = sent.size
        ready!!.invoke("late SDP")
        assertEquals(before, sent.size)
        assertEquals(RouterState.IDLE, router.state)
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
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        // Drop initial hello from Phone A
        phoneA.filterOutbound = { json -> json.optString("t") != "hello" }

        phoneA.onPeerPresent()
        assertEquals(RouterState.HANDSHAKING, phoneA.router.state)
        assertEquals(CallState.HANDSHAKE, phoneA.callStateMachine.currentState)
        assertFalse(phoneA.handshakeTimedOut)

        // Advance virtual time by 15 seconds
        scheduler.advanceTimeBy(15_000L)

        // Phone A times out, resets router to IDLE, and enters WAITING_FOR_PEER (never RECONNECTING)
        assertEquals(RouterState.IDLE, phoneA.router.state)
        assertTrue(phoneA.handshakeTimedOut)
        assertEquals(CallState.WAITING_FOR_PEER, phoneA.callStateMachine.currentState)

        // Unblock network and on next peer_present a fresh handshake connects cleanly
        phoneA.filterOutbound = { true }
        onPeersPresent(phoneA, phoneB, networkBus)

        assertEquals(RouterState.ACTIVE, phoneA.router.state)
        assertEquals(RouterState.ACTIVE, phoneB.router.state)
    }

    @Test
    fun testLostSigRecoversVia15sTimeout() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        // Drop sig from Phone B
        phoneB.filterOutbound = { json -> json.optString("t") != "sig" }

        onPeersPresent(phoneA, phoneB, networkBus)

        assertNotEquals(RouterState.ACTIVE, phoneA.router.state)

        // Advance 15s
        scheduler.advanceTimeBy(15_000L)

        // Handshake timeout resets router to IDLE and enters WAITING_FOR_PEER (never RECONNECTING)
        assertEquals(RouterState.IDLE, phoneA.router.state)
        assertTrue(phoneA.handshakeTimedOut)
        assertEquals(CallState.WAITING_FOR_PEER, phoneA.callStateMachine.currentState)

        // Reconnect and next peer_present starts fresh handshake that succeeds
        phoneB.filterOutbound = { true }
        onPeersPresent(phoneA, phoneB, networkBus)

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
            put("e", CryptoUtils.toBase64Url(forgedEphem.publicKeyDer))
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
    fun aRestartOfferThatArrivesTwiceIsAnsweredAndTakenOnce() {
        val (phoneA, phoneB, _) = setupTestPair(TestSessionScheduler())
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()
        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA
        val held = mutableListOf<() -> Unit>()
        answerer.heldAnswers = held
        offerer.answersTaken = 0
        answerer.answersMade = 0

        // Over the direct line and through the server, before the answer is ready.
        offerer.callStateMachine.transitionTo(CallState.RECONNECTING)
        offerer.router.startIceRestart()
        val offer = offerer.sentMessages.last()
        answerer.deliverIncoming(offer)
        answerer.deliverIncoming(offer)
        assertEquals(1, answerer.answersMade)
        held.forEach { it() }
        assertEquals(1, offerer.answersTaken)

        // A later copy only repeats the same answer, and another one is never taken, also from older apps.
        answerer.deliverIncoming(offer)
        assertEquals(1, answerer.answersMade)
        val handshake = answerer.router.activeHandshakeManager!!
        offerer.deliverIncoming(handshake.createEncryptedAnswer("another", offerer.activeOfferSdp!!, 2))
        assertEquals(1, offerer.answersTaken)

        // The next restart works as usual.
        held.clear()
        offerer.router.startIceRestart()
        held.forEach { it() }
        assertEquals(2, offerer.answersTaken)
    }

    @Test
    fun theSecondCopyOfANewerOfferIsIgnoredWhileAnOlderAnswerFinishes() {
        val (phoneA, phoneB, _) = setupTestPair(TestSessionScheduler())
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()
        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA
        val held = mutableListOf<() -> Unit>()
        answerer.heldAnswers = held
        answerer.answersMade = 0
        offerer.callStateMachine.transitionTo(CallState.RECONNECTING)
        offerer.router.startIceRestart()
        offerer.router.startIceRestart()
        val newer = offerer.sentMessages.last()
        assertEquals(2, answerer.answersMade)
        held[0]()
        answerer.deliverIncoming(newer)
        assertEquals(2, answerer.answersMade)
    }

    @Test
    fun aSideThatHearsAgainStillAnswersOverTheServer() {
        val (phoneA, phoneB, _) = setupTestPair(TestSessionScheduler())
        phoneA.router.startHandshake()
        phoneB.router.startHandshake()
        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA
        offerer.answersTaken = 0

        // The answerer hears the offerer, but nothing it sends directly arrives.
        answerer.dataPipe.otherEnd = null
        offerer.callStateMachine.transitionTo(CallState.RECONNECTING)
        answerer.callStateMachine.transitionTo(CallState.RECONNECTING)
        answerer.recoveryCoordinator.keepBothPaths = true
        answerer.callStateMachine.transitionTo(CallState.CONNECTED)
        offerer.router.startIceRestart()
        assertEquals(1, offerer.answersTaken)
    }

    @Test
    fun testIceRestart5sRetrySendsHigherGen() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, _) = setupTestPair(scheduler)

        phoneA.router.startHandshake()
        phoneB.router.startHandshake()

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        offerer.callStateMachine.transitionTo(CallState.RECONNECTING)

        // Disconnect answerer incoming enc messages to simulate lost restart offer
        answerer.filterOutbound = { false }
        val initialSent = offerer.sentMessages.size

        // Offerer triggers ICE restart
        offerer.router.startIceRestart()
        assertEquals(2, offerer.router.iceGeneration)
        assertEquals(initialSent + 1, offerer.sentMessages.size)

        // Advance 5 seconds: offerer retransmits identical offer without incrementing gen (gen = 2)
        scheduler.advanceTimeBy(5_000L)
        assertEquals("Generation must not escalate on retry", 2, offerer.router.iceGeneration)
        assertEquals(initialSent + 2, offerer.sentMessages.size)

        // Advance another 5 seconds: offerer retransmits identical offer (gen = 2)
        scheduler.advanceTimeBy(5_000L)
        assertEquals("Generation must remain identical on retry", 2, offerer.router.iceGeneration)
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
        offerer.dataPipe.isOpen = false
        answerer.dataPipe.isOpen = false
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
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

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

        onPeersPresent(phoneA, phoneB, networkBus)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB

        // Case 1: Data channel is OPEN -> recovery enc payload must be sent over the data channel
        offerer.dataPipe.sentJsons.clear()
        offerer.handleConnectionLossTriggerReconnect()
        assertTrue("When data channel is open, recovery enc messages must be sent over it", offerer.dataPipe.sentJsons.isNotEmpty())

        // Case 2: Data channel is CLOSED -> recovery enc payload sent via daemon relay
        offerer.dataPipe.isOpen = false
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
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

        phoneB.dataPipe.sentJsons.clear()

        // Phone B receives reconnect from peer
        phoneB.handleIncomingReconnect()
        assertEquals(CallState.RECONNECTING, phoneB.callStateMachine.currentState)

        // Phone B must NOT send reconnect back to peer!
        val sentReconnects = phoneB.dataPipe.sentJsons.filter { it.optString("t") == "reconnect" }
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

        onPeersPresent(phoneA, phoneB, networkBus)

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
            put("e", CryptoUtils.toBase64Url(forgedEphem.publicKeyDer))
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

    @Test
    fun testDataChannelReportsOpenDeliversNothingRecoveryCompletesThroughDaemon() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        assertEquals(CallState.CONNECTED, offerer.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, answerer.callStateMachine.currentState)

        // Trigger network loss and recovery on offerer
        offerer.handleConnectionLossTriggerReconnect()
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)

        // Dead path still reports OPEN and accepts sends, but delivers nothing
        offerer.dataPipe.isOpen = true
        offerer.dataPipe.otherEnd = null
        offerer.dataPipe.sentJsons.clear()

        val offerGenBefore = offerer.router.iceGeneration
        answerer.receivedMessages.clear()

        // Trigger offer retry or startIceRestart
        offerer.router.startIceRestart()

        // Data channel accepted send
        assertTrue("Data channel accepted send", offerer.dataPipe.sentJsons.isNotEmpty())

        // BUT data channel delivered nothing to answerer:
        // Recovery enc offer must have reached answerer through daemon!
        val daemonDeliveredOffers = answerer.receivedMessages.filter {
            val decrypted = answerer.router.activeHandshakeManager?.decryptPayload(it)
            decrypted?.optString("t") == "offer"
        }
        assertTrue("Recovery offer must reach answerer through daemon despite dead data channel", daemonDeliveredOffers.isNotEmpty())

        // Answerer created and sent answer back via daemon, offerer receives it
        assertEquals("Recovery completes with new ice gen", offerGenBefore + 1, offerer.router.iceGeneration)
    }

    @Test
    fun testBothPathsDeliverDuplicateIgnoredAndAnswerAppliedOnce() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        offerer.handleConnectionLossTriggerReconnect()
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)

        // Offerer starts ICE restart
        val lastSentEncOffer = offerer.sentMessages.last { it.optString("t") == "enc" }

        // Deliver second copy of identical offer to answerer (simulating duplicate delivery)
        answerer.deliverIncoming(lastSentEncOffer)

        // Answerer generated answer
        val lastSentEncAnswer = answerer.sentMessages.last { it.optString("t") == "enc" }

        // Offerer receives duplicate copy of the exact same answer
        val answerGenBefore = offerer.router.iceGeneration
        offerer.deliverIncoming(lastSentEncAnswer)
        offerer.deliverIncoming(lastSentEncAnswer) // second copy (duplicate)

        // Verify duplicate was dropped by decryptPayload and not applied twice
        assertEquals(answerGenBefore, offerer.router.iceGeneration)
    }

    @Test
    fun testLostHelloAndLostSigRecoverFreshHandshakeBothTimerOrders() {
        // --- Case 1: Lost Hello with Router timer firing first ---
        run {
            val scheduler = TestSessionScheduler()
            val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

            // Block hellos so neither receives hello
            phoneA.filterOutbound = { it.optString("t") != "hello" }
            phoneB.filterOutbound = { it.optString("t") != "hello" }

            onPeersPresent(phoneA, phoneB, networkBus)

            assertEquals(CallState.HANDSHAKE, phoneA.callStateMachine.currentState)
            assertEquals(CallState.HANDSHAKE, phoneB.callStateMachine.currentState)

            // Advance 15s: router timer fires
            scheduler.advanceTimeBy(15_000L)

            // Both phones must reset router and return to WAITING_FOR_PEER (never RECONNECTING)
            assertEquals(RouterState.IDLE, phoneA.router.state)
            assertEquals(RouterState.IDLE, phoneB.router.state)
            assertEquals(CallState.WAITING_FOR_PEER, phoneA.callStateMachine.currentState)
            assertEquals(CallState.WAITING_FOR_PEER, phoneB.callStateMachine.currentState)
            assertNull("Engine must be closed on handshake timeout", phoneA.currentEngine)
            assertNull("Engine must be closed on handshake timeout", phoneB.currentEngine)

            // Allow messages again and simulate next peer_present
            phoneA.filterOutbound = { true }
            phoneB.filterOutbound = { true }
            onPeersPresent(phoneA, phoneB, networkBus)

            // Both start fresh handshake and connect cleanly!
            assertEquals(CallState.CONNECTED, phoneA.callStateMachine.currentState)
            assertEquals(CallState.CONNECTED, phoneB.callStateMachine.currentState)
            assertEquals(RouterState.ACTIVE, phoneA.router.state)
            assertEquals(RouterState.ACTIVE, phoneB.router.state)
        }

        // --- Case 2: Lost Hello with CallStateMachine timer firing first ---
        run {
            val scheduler = TestSessionScheduler()
            val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

            phoneA.filterOutbound = { it.optString("t") != "hello" }
            phoneB.filterOutbound = { it.optString("t") != "hello" }
            onPeersPresent(phoneA, phoneB, networkBus)

            // Trigger CallStateMachine timeout
            phoneA.callStateMachine.triggerTimeout()
            phoneB.callStateMachine.triggerTimeout()

            assertEquals(RouterState.IDLE, phoneA.router.state)
            assertEquals(RouterState.IDLE, phoneB.router.state)
            assertEquals(CallState.WAITING_FOR_PEER, phoneA.callStateMachine.currentState)
            assertEquals(CallState.WAITING_FOR_PEER, phoneB.callStateMachine.currentState)

            phoneA.filterOutbound = { true }
            phoneB.filterOutbound = { true }
            onPeersPresent(phoneA, phoneB, networkBus)

            assertEquals(CallState.CONNECTED, phoneA.callStateMachine.currentState)
            assertEquals(CallState.CONNECTED, phoneB.callStateMachine.currentState)
        }

        // --- Case 3: Lost Sig with Router timer firing first ---
        run {
            val scheduler = TestSessionScheduler()
            val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

            phoneA.filterOutbound = { it.optString("t") != "sig" }
            phoneB.filterOutbound = { it.optString("t") != "sig" }

            onPeersPresent(phoneA, phoneB, networkBus)

            // Advance 15s: router handshake timeout fires
            scheduler.advanceTimeBy(15_000L)

            assertEquals(RouterState.IDLE, phoneA.router.state)
            assertEquals(RouterState.IDLE, phoneB.router.state)
            assertEquals(CallState.WAITING_FOR_PEER, phoneA.callStateMachine.currentState)
            assertEquals(CallState.WAITING_FOR_PEER, phoneB.callStateMachine.currentState)

            phoneA.filterOutbound = { true }
            phoneB.filterOutbound = { true }
            onPeersPresent(phoneA, phoneB, networkBus)

            assertEquals(CallState.CONNECTED, phoneA.callStateMachine.currentState)
            assertEquals(CallState.CONNECTED, phoneB.callStateMachine.currentState)
        }

        // --- Case 4: Lost Sig with CallStateMachine timer firing first ---
        run {
            val scheduler = TestSessionScheduler()
            val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

            phoneA.filterOutbound = { it.optString("t") != "sig" }
            phoneB.filterOutbound = { it.optString("t") != "sig" }
            onPeersPresent(phoneA, phoneB, networkBus)

            phoneA.callStateMachine.triggerTimeout()
            phoneB.callStateMachine.triggerTimeout()

            assertEquals(RouterState.IDLE, phoneA.router.state)
            assertEquals(RouterState.IDLE, phoneB.router.state)
            assertEquals(CallState.WAITING_FOR_PEER, phoneA.callStateMachine.currentState)
            assertEquals(CallState.WAITING_FOR_PEER, phoneB.callStateMachine.currentState)

            phoneA.filterOutbound = { true }
            phoneB.filterOutbound = { true }
            onPeersPresent(phoneA, phoneB, networkBus)

            assertEquals(CallState.CONNECTED, phoneA.callStateMachine.currentState)
            assertEquals(CallState.CONNECTED, phoneB.callStateMachine.currentState)
        }
    }

    @Test
    fun testRecoveryTimeoutOffererAndAnswererEngineClosedRouterResetNoRestart() {
        val scheduler = TestSessionScheduler()
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        assertEquals(CallState.CONNECTED, offerer.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, answerer.callStateMachine.currentState)

        // Disconnect path -> both enter RECONNECTING
        offerer.handleConnectionLossTriggerReconnect()
        answerer.handleIncomingReconnect()

        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)
        assertEquals(CallState.RECONNECTING, answerer.callStateMachine.currentState)

        val offererEngine = offerer.currentEngine
        val answererEngine = answerer.currentEngine
        assertNotNull(offererEngine)
        assertNotNull(answererEngine)
        assertFalse(offererEngine!!.isClosed)
        assertFalse(answererEngine!!.isClosed)

        // Block network delivery so recovery fails
        offerer.filterOutbound = { false }
        answerer.filterOutbound = { false }

        // Advance time by 60s (recovery limit)
        scheduler.advanceTimeBy(60_000L)

        // 1. Both engines must be closed
        assertTrue("Offerer engine must be closed on recovery failure", offererEngine.isClosed)
        assertTrue("Answerer engine must be closed on recovery failure", answererEngine.isClosed)
        assertNull(offerer.currentEngine)
        assertNull(answerer.currentEngine)

        // 2. Both routers must be reset to IDLE
        assertEquals("Offerer router must be reset to IDLE", RouterState.IDLE, offerer.router.state)
        assertEquals("Answerer router must be reset to IDLE", RouterState.IDLE, answerer.router.state)

        // 3. Queued recovery messages must be cleared
        assertTrue("Offerer queued recovery messages cleared", offerer.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())
        assertTrue("Answerer queued recovery messages cleared", answerer.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())

        // 4. Both must be in WAITING_FOR_PEER
        assertEquals(CallState.WAITING_FOR_PEER, offerer.callStateMachine.currentState)
        assertEquals(CallState.WAITING_FOR_PEER, answerer.callStateMachine.currentState)

        // 5. Advance another 10s: recovery retry timer must NOT restart recovery
        val sentCountBefore = offerer.sentMessages.size
        scheduler.advanceTimeBy(10_000L)
        assertEquals("No recovery messages may be sent after recovery failure", sentCountBefore, offerer.sentMessages.size)
        assertEquals(RouterState.IDLE, offerer.router.state)

        // 6. Next peer_present starts a fresh handshake and connects cleanly!
        offerer.filterOutbound = { true }
        answerer.filterOutbound = { true }

        onPeersPresent(offerer, answerer, networkBus)

        assertEquals(CallState.CONNECTED, offerer.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, answerer.callStateMachine.currentState)
        assertEquals(RouterState.ACTIVE, offerer.router.state)
        assertEquals(RouterState.ACTIVE, answerer.router.state)
    }

    @Test
    fun testDeadDataChannelOnBothOffererAndAnswererWithManyEncMessagesQueuedBeforeAuth() {
        val scheduler = TestSessionScheduler()
        val daemon = FakeSignalingDaemon(scheduler, connectDelayMs = 300L)
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        assertEquals(CallState.CONNECTED, offerer.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, answerer.callStateMachine.currentState)

        // Both phones use fake signaling daemon for recovery
        offerer.daemon = daemon
        answerer.daemon = daemon

        // Initial state before recovery: disconnected from daemon (Section 2.1 disconnect-on-connect)
        assertFalse(daemon.isClientAuthenticated(offerer))
        assertFalse(daemon.isClientAuthenticated(answerer))

        // Both data channels report OPEN but deliver nothing (dead path)
        offerer.dataPipe.isOpen = true
        offerer.dataPipe.otherEnd = null
        answerer.dataPipe.isOpen = true
        answerer.dataPipe.otherEnd = null

        val initialIceGen = offerer.router.iceGeneration

        // Trigger network loss: offerer triggers reconnect, answerer receives reconnect
        offerer.handleConnectionLossTriggerReconnect()
        answerer.handleIncomingReconnect()

        // 1. Both phones must enter RECONNECTING and initiate daemon connection
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)
        assertEquals(CallState.RECONNECTING, answerer.callStateMachine.currentState)

        // 2. Because connect takes time (300ms), neither is authenticated yet
        assertFalse(daemon.isClientAuthenticated(offerer))
        assertFalse(daemon.isClientAuthenticated(answerer))

        // 3. Offerer queues many enc messages (e.g. 5 candidates)
        for (i in 1..5) {
            val candJson = JSONObject().apply {
                put("t", "enc")
                put("type", "candidate")
                put("cand", "candidate:test-$i 1 UDP 2122260223 192.168.1.$i 50000 typ host")
            }
            offerer.recoveryCoordinator.sendRelayOrRecoveryPayload(candJson)
        }

        // 4. Answerer also queues many enc messages before auth
        for (i in 1..5) {
            val ansCand = JSONObject().apply {
                put("t", "enc")
                put("type", "candidate")
                put("cand", "candidate:ans-$i 1 UDP 2122260223 192.168.1.${100+i} 50000 typ host")
            }
            answerer.recoveryCoordinator.sendRelayOrRecoveryPayload(ansCand)
        }

        // Both have many enc messages queued before auth!
        assertTrue("Offerer must have >= 6 queued recovery payloads", offerer.recoveryCoordinator.pendingRecoveryPayloads.size >= 6)
        assertTrue("Answerer must have >= 5 queued recovery payloads", answerer.recoveryCoordinator.pendingRecoveryPayloads.size >= 5)

        // Advance 300ms: daemons authenticate
        scheduler.advanceTimeBy(300L)

        assertTrue(daemon.isClientAuthenticated(offerer))
        assertTrue(daemon.isClientAuthenticated(answerer))

        // Offerer retries restart offer at 5s retry interval (Section 2.2) to connected peer
        scheduler.advanceTimeBy(5_000L)

        // All queued messages were drained and flushed
        assertTrue("Offerer queued recovery payloads must be drained after auth", offerer.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())
        assertTrue("Answerer queued recovery payloads must be drained after auth", answerer.recoveryCoordinator.pendingRecoveryPayloads.isEmpty())

        // Recovery succeeded: restart offer delivered via daemon and answer applied
        assertTrue("Recovery completes with incremented ice gen", offerer.router.iceGeneration > initialIceGen)
        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)
    }

    @Test
    fun testRecoveryFailureReturnsToWaitingForPeerAndNextPeerPresentStartsFreshHandshake() {
        val scheduler = TestSessionScheduler()
        val daemon = FakeSignalingDaemon(scheduler, connectDelayMs = 200L)
        val (phoneA, phoneB, networkBus) = setupTestPair(scheduler)

        onPeersPresent(phoneA, phoneB, networkBus)

        val offerer = if (phoneA.router.isOfferer) phoneA else phoneB
        val answerer = if (phoneA.router.isOfferer) phoneB else phoneA

        assertEquals(CallState.CONNECTED, offerer.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, answerer.callStateMachine.currentState)

        // Both phones use fake signaling daemon for recovery
        offerer.daemon = daemon
        answerer.daemon = daemon

        // Disconnect path -> both enter RECONNECTING
        offerer.handleConnectionLossTriggerReconnect()
        answerer.handleIncomingReconnect()

        assertEquals(CallState.RECONNECTING, offerer.callStateMachine.currentState)
        assertEquals(CallState.RECONNECTING, answerer.callStateMachine.currentState)

        val engineOffererBefore = offerer.currentEngine
        val engineAnswererBefore = answerer.currentEngine
        assertNotNull(engineOffererBefore)
        assertNotNull(engineAnswererBefore)

        // Block network delivery so recovery fails
        offerer.filterOutbound = { false }
        answerer.filterOutbound = { false }

        // Advance 60s: recovery fails
        scheduler.advanceTimeBy(60_000L)

        // Verification for CHECKLIST.md line 203:
        // 1. Both phones return automatically to Waiting for Peer
        assertEquals(CallState.WAITING_FOR_PEER, offerer.callStateMachine.currentState)
        assertEquals(CallState.WAITING_FOR_PEER, answerer.callStateMachine.currentState)

        // 2. Both engines closed
        assertTrue(engineOffererBefore!!.isClosed)
        assertTrue(engineAnswererBefore!!.isClosed)
        assertNull(offerer.currentEngine)
        assertNull(answerer.currentEngine)

        // 3. Both routers reset to IDLE
        assertEquals(RouterState.IDLE, offerer.router.state)
        assertEquals(RouterState.IDLE, answerer.router.state)

        // 4. Daemon reconnect was initiated by handleRecoveryFailure()
        scheduler.advanceTimeBy(200L)
        assertTrue(daemon.isClientAuthenticated(offerer))
        assertTrue(daemon.isClientAuthenticated(answerer))

        // 5. Next peer_present arrives: starts a fresh handshake and connects cleanly!
        offerer.filterOutbound = { true }
        answerer.filterOutbound = { true }

        // Use networkBus for P2P handshake simulation
        offerer.daemon = null
        answerer.daemon = null

        onPeersPresent(offerer, answerer, networkBus)

        assertEquals(CallState.CONNECTED, offerer.callStateMachine.currentState)
        assertEquals(CallState.CONNECTED, answerer.callStateMachine.currentState)
        assertEquals(RouterState.ACTIVE, offerer.router.state)
        assertEquals(RouterState.ACTIVE, answerer.router.state)
    }

    @Test
    fun testSecondConnectionWithSameKeyClosesFirstWith4409() {
        val scheduler = TestSessionScheduler()
        val daemon = FakeSignalingDaemon(scheduler, connectDelayMs = 200L)
        val (phoneA, _, _) = setupTestPair(scheduler)

        phoneA.daemon = daemon

        daemon.connect(phoneA)
        scheduler.advanceTimeBy(200L)
        assertTrue(daemon.isClientAuthenticated(phoneA))

        // Second connection with same key arrives
        daemon.forceSecondConnectionWithSameKey(phoneA)
        val keyB64 = CryptoUtils.toBase64Url(phoneA.signer.publicKeyDer)
        assertTrue("Second connection with same key must close first with 4409", daemon.closedWith4409.contains(keyB64))
    }
}
