package com.directvc.ui

import com.directvc.testing.*
import kotlin.test.Test

class PeerMediaFactsTest {
    @Test fun allPeerIndicatorsSurviveRecoveryAndReconstructedScreen() {
        val facts = PeerMediaFacts(cameraOn = false, micMuted = true, audioPaused = true, videoPaused = true)
        val active = facts.applyTo(UiState.InCall(isMicMuted = true))
        val recovering = active.copy(isReconnecting = true)
        val restored = facts.applyTo(UiState.InCall(isMicMuted = true))
        assertTrue(recovering.isRemoteOnHold)
        assertTrue(recovering.isRemoteVideoPaused)
        assertEquals(active, restored)
        assertTrue(restored.isRemoteCameraOff)
        assertTrue(restored.isRemoteMicMuted)
        assertFalse(restored.isReconnecting)
    }
}
