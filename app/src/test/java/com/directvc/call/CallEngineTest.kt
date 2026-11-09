package com.directvc.call

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.DataChannel
import java.nio.ByteBuffer

class CallEngineTest {

    @Test
    fun testCallStateMachineTransitions() {
        var lastOldState: CallState? = null
        var lastNewState: CallState? = null

        val listener = object : CallStateListener {
            override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
                lastOldState = oldState
                lastNewState = newState
            }
        }

        // Test state transitions without Android Looper
        val sm = CallStateMachine(listener)
        assertEquals(CallState.IDLE, sm.currentState)

        sm.transitionTo(CallState.WAITING_FOR_SERVER)
        assertEquals(CallState.WAITING_FOR_SERVER, sm.currentState)
        assertEquals(CallState.IDLE, lastOldState)
        assertEquals(CallState.WAITING_FOR_SERVER, lastNewState)

        sm.transitionTo(CallState.WAITING_FOR_PEER)
        assertEquals(CallState.WAITING_FOR_PEER, sm.currentState)

        sm.transitionTo(CallState.HANDSHAKE)
        assertEquals(CallState.HANDSHAKE, sm.currentState)

        sm.transitionTo(CallState.CONNECTING)
        assertEquals(CallState.CONNECTING, sm.currentState)

        sm.transitionTo(CallState.CONNECTED)
        assertEquals(CallState.CONNECTED, sm.currentState)

        sm.transitionTo(CallState.RECONNECTING)
        assertEquals(CallState.RECONNECTING, sm.currentState)

        sm.transitionTo(CallState.CALL_ENDED)
        assertEquals(CallState.CALL_ENDED, sm.currentState)
    }

    @Test
    fun testMediaWatchdogAudioLoss() {
        var audioReconnectTriggered = false
        var keyframeRequested = false
        var decoderStallReinit = false
        var videoPaused = false
        var videoResumed = false

        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() { audioReconnectTriggered = true }
            override fun onRequestKeyframe() { keyframeRequested = true }
            override fun onDecoderStallReinit() { decoderStallReinit = true }
            override fun onBandwidthLowPauseVideo() { videoPaused = true }
            override fun onBandwidthRecoveredResumeVideo() { videoResumed = true }
        }

        val watchdog = MediaWatchdog(listener)

        // Sample 1: Audio packets flowing
        watchdog.onStatsSample(audioPacketsReceived = 50, videoPacketsReceived = 100, framesDecoded = 100, estimatedBandwidthKbps = 2500)
        assertFalse(audioReconnectTriggered)

        // 3 consecutive seconds without new audio packets (packets count stays at 50)
        watchdog.onStatsSample(audioPacketsReceived = 50, videoPacketsReceived = 110, framesDecoded = 110, estimatedBandwidthKbps = 2500)
        assertFalse(audioReconnectTriggered)
        watchdog.onStatsSample(audioPacketsReceived = 50, videoPacketsReceived = 120, framesDecoded = 120, estimatedBandwidthKbps = 2500)
        assertFalse(audioReconnectTriggered)
        watchdog.onStatsSample(audioPacketsReceived = 50, videoPacketsReceived = 130, framesDecoded = 130, estimatedBandwidthKbps = 2500)

        // 3 seconds threshold reached -> must trigger reconnect!
        assertTrue("3 seconds without audio must trigger reconnect", audioReconnectTriggered)
    }

    @Test
    fun testMediaWatchdogAudioLossSuppressedWhenPeerPaused() {
        var audioReconnectTriggered = false
        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() { audioReconnectTriggered = true }
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() {}
            override fun onBandwidthRecoveredResumeVideo() {}
        }

        val watchdog = MediaWatchdog(listener)
        // Peer reported audio pause
        watchdog.updatePeerState(cameraOn = true, paused = true, videoPaused = false)

        // 4 consecutive seconds without audio packets
        for (i in 1..4) {
            watchdog.onStatsSample(audioPacketsReceived = 10, videoPacketsReceived = 10, framesDecoded = 10, estimatedBandwidthKbps = 2000)
        }

        // When paused, missing audio packets must NOT trigger false reconnect
        assertFalse("Missing audio must not trigger reconnect when peer paused", audioReconnectTriggered)
    }

    @Test
    fun testMediaWatchdogBandwidthHierarchy() {
        var videoPaused = false
        var videoResumed = false

        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() {}
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() { videoPaused = true }
            override fun onBandwidthRecoveredResumeVideo() { videoResumed = true }
        }

        val watchdog = MediaWatchdog(listener)

        // Normal bandwidth
        watchdog.onStatsSample(10, 10, 10, 2000)
        assertFalse(videoPaused)

        // Severe bandwidth collapse (< 350 kbps)
        watchdog.onStatsSample(20, 20, 20, 300)
        assertTrue("Bandwidth < 350 kbps must pause video to protect audio", videoPaused)

        // Bandwidth recovers above 500 kbps for 5 seconds
        for (i in 1..4) {
            watchdog.onStatsSample(20 + i * 10L, 20, 20, 600)
            assertFalse("Video should not resume before 5 seconds of stable bandwidth", videoResumed)
        }
        watchdog.onStatsSample(70, 20, 20, 600) // 5th second
        assertTrue("Video must resume after 5 seconds above 500 kbps", videoResumed)
    }

    @Test
    fun testMediaWatchdogDoesNotHardPauseVideoWhenBandwidthPolicyDisabled() {
        var videoPaused = false
        var videoResumed = false

        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() {}
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() { videoPaused = true }
            override fun onBandwidthRecoveredResumeVideo() { videoResumed = true }
        }

        val watchdog = MediaWatchdog(listener, bandwidthVideoPauseEnabled = false)
        repeat(10) {
            watchdog.onStatsSample(10L + it, 10L + it, 10L + it, 279)
        }

        assertFalse("Low estimated bandwidth must not permanently disable video", videoPaused)
        assertFalse(videoResumed)
    }

    @Test
    fun testMediaWatchdogMultiCallResetPreventsPrematureReconnect() {
        var audioReconnectTriggered = false
        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() { audioReconnectTriggered = true }
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() {}
            override fun onBandwidthRecoveredResumeVideo() {}
        }

        val watchdog = MediaWatchdog(listener)

        // Call 1 ends with 3700 audio packets
        watchdog.onStatsSample(3700, 3000, 1500, 2000)

        // Call 2 starts! Reset is called.
        watchdog.reset()

        // Call 2 starts with new PeerConnection starting from 50 packets, then 100, 150
        watchdog.onStatsSample(50, 50, 25, 2000)
        watchdog.onStatsSample(100, 100, 50, 2000)
        watchdog.onStatsSample(150, 150, 75, 2000)

        // Must NOT trigger reconnect!
        assertFalse("Watchdog reset must prevent false 3-second abort on subsequent calls", audioReconnectTriggered)
    }

    @Test
    fun testMediaWatchdogHandlesPacketCounterWrapWithoutReset() {
        var audioReconnectTriggered = false
        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() { audioReconnectTriggered = true }
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() {}
            override fun onBandwidthRecoveredResumeVideo() {}
        }

        val watchdog = MediaWatchdog(listener)

        // Call 1 had 5000 packets
        watchdog.onStatsSample(5000, 5000, 2500, 2000)

        // Without manual reset, PeerConnection drops and restarts at 0
        watchdog.onStatsSample(10, 10, 5, 2000)
        watchdog.onStatsSample(20, 20, 10, 2000)
        watchdog.onStatsSample(30, 30, 15, 2000)

        assertFalse("Counter reset to lower value must be handled gracefully without triggering reconnect", audioReconnectTriggered)
    }

    @Test
    fun audioCounterResetRestartsGracePeriod() {
        var reconnects = 0
        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() { reconnects++ }
            override fun onRequestKeyframe() {}
            override fun onDecoderStallReinit() {}
            override fun onBandwidthLowPauseVideo() {}
            override fun onBandwidthRecoveredResumeVideo() {}
        }
        val watchdog = MediaWatchdog(listener)
        watchdog.onStatsSample(5000, 0, 0, 2000)
        watchdog.onStatsSample(0, 0, 0, 2000)
        repeat(4) { watchdog.onStatsSample(0, 0, 0, 2000) }
        assertEquals(0, reconnects)
    }

    @Test
    fun testDataChannelMessageFormats() {
        var endCallReceived = false
        var cameraState: Boolean? = null
        var pausedState: Boolean? = null
        var videoPausedState: Boolean? = null
        var remoteMicMuted: Boolean? = null
        var reconnectReceived = false

        val listener = object : DataChannelListener {
            override fun onEndCallReceived() { endCallReceived = true }
            override fun onCameraStateChanged(isOn: Boolean) { cameraState = isOn }
            override fun onRemoteMuteStateChanged(isMuted: Boolean) { remoteMicMuted = isMuted }
            override fun onPausedStateChanged(isPaused: Boolean) { pausedState = isPaused }
            override fun onVideoPausedStateChanged(isVideoPaused: Boolean) { videoPausedState = isVideoPaused }
            override fun onReconnectRequested() { reconnectReceived = true }
            override fun onEncryptedMessageReceived(encJson: JSONObject) {}
            override fun onKeyframeRequested() {}
        }

        // Verify JSON message schema
        val msgEndCall = JSONObject().apply { put("t", "end_call") }
        assertEquals("end_call", msgEndCall.getString("t"))

        val msgCamera = JSONObject().apply { put("t", "camera"); put("on", false) }
        assertEquals("camera", msgCamera.getString("t"))
        assertFalse(msgCamera.getBoolean("on"))

        val controller = DataChannelController(listener)
        val muteBytes = JSONObject().put("t", "mute").put("on", true)
            .toString().toByteArray(Charsets.UTF_8)
        controller.onMessage(DataChannel.Buffer(ByteBuffer.wrap(muteBytes), false))
        assertEquals(true, remoteMicMuted)

        val msgPaused = JSONObject().apply { put("t", "paused"); put("on", true) }
        assertTrue(msgPaused.getBoolean("on"))

        val msgVideoPaused = JSONObject().apply { put("t", "video_paused"); put("on", true) }
        assertTrue(msgVideoPaused.getBoolean("on"))

        val msgReconnect = JSONObject().apply { put("t", "reconnect") }
        assertEquals("reconnect", msgReconnect.getString("t"))

        val msgQuality1080p = JSONObject().apply { put("t", "quality_pref"); put("pref", "1080p") }
        assertEquals("quality_pref", msgQuality1080p.getString("t"))
        assertEquals("1080p", msgQuality1080p.getString("pref"))

        val msgQuality720p = JSONObject().apply { put("t", "quality_pref"); put("pref", "720p") }
        assertEquals("quality_pref", msgQuality720p.getString("t"))
        assertEquals("720p", msgQuality720p.getString("pref"))
    }

    @Test
    fun dataChannelDropsMessagesFromOlderCallAttempt() {
        var reconnectCount = 0
        val listener = object : DataChannelListener {
            override fun onEndCallReceived() {}
            override fun onCameraStateChanged(isOn: Boolean) {}
            override fun onPausedStateChanged(isPaused: Boolean) {}
            override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {}
            override fun onReconnectRequested() { reconnectCount++ }
            override fun onEncryptedMessageReceived(encJson: JSONObject) {}
            override fun onKeyframeRequested() {}
        }
        val controller = DataChannelController(listener) { "attempt-new" }

        val stale = JSONObject().put("t", "reconnect").put("call_id", "attempt-old")
            .toString().toByteArray(Charsets.UTF_8)
        val current = JSONObject().put("t", "reconnect").put("call_id", "attempt-new")
            .toString().toByteArray(Charsets.UTF_8)

        controller.onMessage(DataChannel.Buffer(ByteBuffer.wrap(stale), false))
        assertEquals(0, reconnectCount)

        controller.onMessage(DataChannel.Buffer(ByteBuffer.wrap(current), false))
        assertEquals(1, reconnectCount)
    }

    @Test
    fun testMediaWatchdogDecoderStallRecovery() {
        var decoderStalled = false
        var keyframeRequested = false
        val listener = object : MediaWatchdogListener {
            override fun onAudioLostTriggerReconnect() {}
            override fun onRequestKeyframe() { keyframeRequested = true }
            override fun onDecoderStallReinit() { decoderStalled = true }
            override fun onBandwidthLowPauseVideo() {}
            override fun onBandwidthRecoveredResumeVideo() {}
        }

        val watchdog = MediaWatchdog(listener)

        // Initial sample
        watchdog.onStatsSample(audioPacketsReceived = 10, videoPacketsReceived = 50, framesDecoded = 50, estimatedBandwidthKbps = 2000)

        // 3 consecutive seconds: video packets keep arriving (50 -> 60 -> 70 -> 80), but framesDecoded is frozen at 50!
        watchdog.onStatsSample(audioPacketsReceived = 20, videoPacketsReceived = 60, framesDecoded = 50, estimatedBandwidthKbps = 2000)
        assertFalse(decoderStalled)
        watchdog.onStatsSample(audioPacketsReceived = 30, videoPacketsReceived = 70, framesDecoded = 50, estimatedBandwidthKbps = 2000)
        assertFalse(decoderStalled)
        watchdog.onStatsSample(audioPacketsReceived = 40, videoPacketsReceived = 80, framesDecoded = 50, estimatedBandwidthKbps = 2000)

        assertTrue("Decoder stall must be detected after 3 seconds of packets with 0 frames decoded", decoderStalled)
        assertTrue("Keyframe must be requested on decoder stall", keyframeRequested)
    }

    @Test
    fun testCallStateMachineInfiniteWaitingNoTimedOut() {
        val listener = object : CallStateListener {
            override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {}
        }
        val sm = CallStateMachine(listener)

        // Waiting states must remain in waiting state without auto-transitioning to TIMED_OUT
        sm.transitionTo(CallState.WAITING_FOR_SERVER)
        assertEquals(CallState.WAITING_FOR_SERVER, sm.currentState)

        sm.transitionTo(CallState.WAITING_FOR_PEER)
        assertEquals(CallState.WAITING_FOR_PEER, sm.currentState)
    }
}
