package com.directvc.call

import org.junit.Assert.*
import org.junit.Test

class LocalMediaPolicyTest {
    @Test fun replacementEngineKeepsRetainedMuteAndCameraChoices() {
        var policy = LocalMediaPolicy()
        policy = policy.copy(isMicMuted = true)
        policy = policy.copy(isCameraOff = true)
        repeat(2) {
            val engine = com.directvc.session.TestWebRtcEngine()
            policy.applyTo(engine)
            assertFalse(engine.audioTransmissionEnabled)
            assertFalse(engine.videoTransmissionEnabled)
        }
    }

    @Test fun bandwidthRecoveryKeepsOtherRestrictions() {
        var policy = LocalMediaPolicy()
        policy = policy.copy(bandwidthPaused = true)
        policy = policy.copy(isCameraOff = true)
        policy = policy.copy(bandwidthPaused = false)
        assertFalse(policy.cameraEnabled)
        policy = policy.copy(isCameraOff = false)
        policy = policy.copy(hasAudioFocus = false)
        assertFalse(policy.cameraEnabled)
        assertFalse(policy.screenEnabled)
        policy = policy.copy(hasAudioFocus = true)
        policy = policy.copy(cameraForegroundAllowed = false)
        assertFalse(policy.cameraEnabled)
        assertTrue(policy.screenEnabled)
    }

    @Test fun focusGainDoesNotOverrideUserMuteOrBandwidthPause() {
        var policy = LocalMediaPolicy()
        policy = policy.copy(isMicMuted = true)
        policy = policy.copy(bandwidthPaused = true)
        policy = policy.copy(hasAudioFocus = false)
        policy = policy.copy(hasAudioFocus = true)
        assertFalse(policy.audioEnabled)
        assertFalse(policy.cameraEnabled)
    }
}
