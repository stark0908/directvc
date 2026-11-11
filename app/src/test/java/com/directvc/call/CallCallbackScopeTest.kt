package com.directvc.call

import com.directvc.media.CodecErrorHandler
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.*

class CallCallbackScopeTest {
    private class Receiver : WebRtcEventListener, CodecErrorHandler {
        val calls = mutableListOf<String>()
        override fun onLocalDescriptionCreated(sdp: SessionDescription) { calls.add("sdp") }
        override fun onLocalIceCandidateGathered(candidate: IceCandidate) { calls.add("ice") }
        override fun onIceGatheringCompleted() { calls.add("gathered") }
        override fun onP2PMediaConnected() { calls.add("connected") }
        override fun onConnectionLostTriggerReconnect() { calls.add("lost") }
        override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) { calls.add("verified") }
        override fun onCipherNegotiationRejected(reason: String) { calls.add("rejected") }
        override fun onVideoEncoderFatalError(status: VideoCodecStatus) { calls.add("encoder") }
        override fun onVideoDecoderFatalError(status: VideoCodecStatus) { calls.add("decoder") }
    }

    @Test fun queuedOldEngineCallbacksCannotAffectReplacementInSameAttemptAndPhase() {
        val queue = ArrayDeque<() -> Unit>()
        val scope = CallCallbackScope({ queue.addLast(it) }) { true }
        val attempt = scope.begin("a")
        val receiver = Receiver()
        val old = EngineCallbacks(scope, scope.newEngine(attempt), receiver, receiver)
        old.onP2PMediaConnected()
        old.onLocalIceCandidateGathered(IceCandidate("0", 0, "candidate"))
        old.onIceGatheringCompleted()
        old.onVideoDecoderFatalError(VideoCodecStatus.ERROR)
        val current = EngineCallbacks(scope, scope.newEngine(attempt), receiver, receiver)
        current.onP2PMediaConnected()
        current.onMediaCiphersVerified("srtp", "dtls")
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(listOf("connected", "verified"), receiver.calls)
        old.onCipherNegotiationRejected("late rejection")
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(2, receiver.calls.size)
    }

    @Test fun oldSdpAndHandshakeResultsCannotAffectNewAttemptOrClosedAttempt() {
        val queue = ArrayDeque<() -> Unit>()
        var active = true
        val scope = CallCallbackScope({ queue.addLast(it) }) { active }
        val oldAttempt = scope.begin("old")
        val oldEngine = scope.newEngine(oldAttempt)
        val delivered = mutableListOf<String>()
        scope.post(oldAttempt) { delivered.add("old handshake") }
        scope.post(oldEngine) { delivered.add("old sdp") }
        val current = scope.begin("new")
        scope.post(current) { delivered.add("new handshake") }
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(listOf("new handshake"), delivered)
        scope.post(current) { delivered.add("late success") }
        active = false // Termination is authoritative before physical cleanup.
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, delivered.size)
        active = true
        scope.post(current) { delivered.add("released") }
        scope.invalidate()
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, delivered.size)
    }

    @Test fun cleanupAttemptsEveryReleaseAndRetriesOnlyFailures() {
        var first = 0
        var second = 0
        var third = 0
        val cleanup = CallCleanup("a", listOf(
            { first++ },
            { second++; if (second == 1) error("busy") },
            { third++ }
        ))
        try { cleanup.run(); fail("Cleanup failure must be reported") } catch (_: IllegalStateException) {}
        assertEquals(listOf(1, 1, 1), listOf(first, second, third))
        cleanup.run()
        cleanup.run()
        assertEquals(listOf(1, 2, 1), listOf(first, second, third))
    }

    @Test fun asynchronousEffectFailureBecomesTaggedFailureAndStaleWorkIsNeverInvoked() {
        val failures = mutableListOf<String>()
        val scope = CallCallbackScope({ it() }, failed = { id, _ -> failures.add(id) }) { true }
        val attempt = scope.begin("a")
        scope.post(attempt) { error("SDP application failed") }
        assertEquals(listOf("a"), failures)
        scope.begin("b")
        scope.post(attempt) { error("stale effect must never run") }
        assertEquals(listOf("a"), failures)
    }
}
