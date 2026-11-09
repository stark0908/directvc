package com.directvc.call

import org.junit.Assert.*
import org.junit.Test

class LocalMediaPolicyTest {
    @Test fun replacementEngineKeepsRetainedMuteAndCameraChoices() {
        val policy = LocalMediaPolicy()
        policy.isMicMuted = true
        policy.isCameraOff = true
        repeat(2) {
            val engine = com.directvc.session.TestWebRtcEngine()
            policy.applyTo(engine)
            assertFalse(engine.audioTransmissionEnabled)
            assertFalse(engine.videoTransmissionEnabled)
        }
    }

    @Test fun bandwidthRecoveryKeepsOtherRestrictions() {
        val policy = LocalMediaPolicy()
        policy.bandwidthPaused = true
        policy.isCameraOff = true
        policy.bandwidthPaused = false
        assertFalse(policy.cameraEnabled)
        policy.isCameraOff = false
        policy.hasAudioFocus = false
        assertFalse(policy.cameraEnabled)
        assertFalse(policy.screenEnabled)
        policy.hasAudioFocus = true
        policy.cameraForegroundAllowed = false
        assertFalse(policy.cameraEnabled)
        assertTrue(policy.screenEnabled)
    }

    @Test fun focusGainDoesNotOverrideUserMuteOrBandwidthPause() {
        val policy = LocalMediaPolicy()
        policy.isMicMuted = true
        policy.bandwidthPaused = true
        policy.hasAudioFocus = false
        policy.hasAudioFocus = true
        assertFalse(policy.audioEnabled)
        assertFalse(policy.cameraEnabled)
    }
}
