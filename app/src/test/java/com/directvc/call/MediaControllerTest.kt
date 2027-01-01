package com.directvc.call

import com.directvc.session.TestWebRtcEngine
import com.directvc.ui.PeerMediaFacts
import com.directvc.ui.UiState
import org.junit.Assert.*
import org.junit.Test

class MediaControllerTest {
    private class Engine(val tracks: TestWebRtcEngine = TestWebRtcEngine()) : IWebRtcEngine by tracks {
        override var isCipherVerified = true
        var stops = 0
        var stopFailures = 0
        var screenEnabled = false
        val cameraTrackWrites = mutableListOf<Boolean>()
        override fun setVideoEnabled(enabled: Boolean) {
            cameraTrackWrites += enabled
            tracks.setVideoEnabled(enabled)
        }
        override fun stopScreenShare() {
            stops++
            if (stopFailures-- > 0) throw IllegalStateException("stop failed")
        }
        override fun setScreenShareTrackEnabled(enabled: Boolean) { screenEnabled = enabled }
    }
    private class Rig {
        val stopped = mutableListOf<ShareRequest>()
        val revoked = mutableListOf<String>()
        var sequence = 0
        val media = MediaController(stopped::add, revoked::add) { (++sequence).toString() }
        val engine = Engine()
        init { media.begin("a", true); media.attachEngine("a", engine); media.focus("a", true) }
        fun consent(): ShareRequest {
            val request = media.requestShare("a")!!
            assertTrue(media.consent(request, true))
            return request
        }
        fun share(): ShareRequest = consent().also { media.serviceResult(it, true) {} }
    }

    @Test fun focusAndNetworkRecoveryNeverOverrideUserChoices() {
        val rig = Rig()
        rig.media.mute("a", true)
        rig.media.camera("a", true)
        rig.media.bandwidth("a", true)
        rig.media.focus("a", false)
        rig.media.focus("a", true)
        rig.media.bandwidth("a", false)
        assertTrue(rig.media.state.micMuted)
        assertTrue(rig.media.state.cameraOff)
        assertFalse(rig.engine.tracks.audioTransmissionEnabled)
        assertFalse(rig.engine.tracks.videoTransmissionEnabled)
    }

    @Test fun everyTemporaryRestrictionIsVisibleWithoutChangingButtons() {
        val rig = Rig()
        rig.media.focus("a", false)
        rig.media.foreground("a", false)
        rig.media.bandwidth("a", true)
        val screen = rig.media.state.applyTo(UiState.InCall())
        assertFalse(screen.isMicMuted)
        assertFalse(screen.isCameraOff)
        assertEquals(4, screen.mediaRestrictions.size)
        assertTrue(screen.mediaRestrictions.any { it.contains("Mic paused") })
        assertTrue(screen.mediaRestrictions.any { it.contains("background") })
        assertTrue(screen.mediaRestrictions.any { it.contains("weak network") })
        assertFalse(rig.media.state.audioEnabled)
        assertFalse(rig.media.state.cameraEnabled)
    }

    @Test fun rejoinRetainsChoicesAndPeerFactsWhileNewCallResetsThem() {
        val rig = Rig()
        rig.media.mute("a", true)
        rig.media.camera("a", true)
        val peer = PeerMediaFacts(false, true, true, true)
        rig.media.peer("a", peer)
        rig.media.begin("b", false)
        assertTrue(rig.media.state.micMuted)
        assertTrue(rig.media.state.cameraOff)
        assertEquals(peer, rig.media.state.peer)
        rig.media.begin("c", true)
        assertFalse(rig.media.state.micMuted)
        assertFalse(rig.media.state.cameraOff)
        assertEquals(PeerMediaFacts(), rig.media.state.peer)
    }

    @Test fun oldCallFactsCannotChangeReplacementMedia() {
        val rig = Rig()
        rig.media.begin("b", true)
        val before = rig.media.state
        rig.media.focus("a", true)
        rig.media.permissions("a", false)
        rig.media.peer("a", PeerMediaFacts(micMuted = true))
        rig.media.route("a", UiState.AudioDevice.BLUETOOTH, setOf(UiState.AudioDevice.BLUETOOTH))
        rig.media.bandwidth("a", true)
        rig.media.attachEngine("a", rig.engine)
        assertEquals(before, rig.media.state)
        assertTrue(rig.revoked.isEmpty())
    }

    @Test fun permissionRevocationDisablesTracksBeforeNotifyingCallOwner() {
        val rig = Rig()
        var notified = false
        val media = MediaController(permissionRemoved = {
            assertFalse(rig.engine.tracks.audioTransmissionEnabled)
            assertFalse(rig.engine.tracks.videoTransmissionEnabled)
            notified = true
        })
        media.begin("a", true)
        media.attachEngine("a", rig.engine)
        media.focus("a", true)
        media.permissions("a", false)
        assertTrue(notified)
        assertEquals(listOf("a"), Rig().also { it.media.permissions("a", false); it.media.permissions("a", false) }.revoked)
    }

    @Test fun lateConsentAfterEndOrReplacementIsDiscarded() {
        val rig = Rig()
        val request = rig.media.requestShare("a")!!
        assertNull(rig.media.requestShare("a"))
        rig.media.end("a")
        rig.media.begin("b", true)
        assertFalse(rig.media.consent(request, true))
        assertEquals(SharePhase.IDLE, rig.media.state.sharePhase)
        assertEquals(listOf(request), rig.stopped)
    }

    @Test fun consentDenialAndServiceFailureReturnToInactive() {
        val rig = Rig()
        val denied = rig.media.requestShare("a")!!
        assertFalse(rig.media.consent(denied, false))
        assertEquals(SharePhase.IDLE, rig.media.state.sharePhase)
        val failed = rig.consent()
        rig.media.serviceResult(failed, false) { fail("Capture must not start") }
        assertFalse(rig.media.state.sharing)
        assertNotNull(rig.media.state.error)
        assertEquals(listOf(denied, failed), rig.stopped)
    }

    @Test fun staleAndDuplicateServiceAcknowledgementsCannotStartCapture() {
        val rig = Rig()
        val old = rig.consent()
        rig.media.stopShare("a")
        val current = rig.consent()
        var starts = 0
        rig.media.serviceResult(old, true) { starts++ }
        assertEquals(SharePhase.STARTING, rig.media.state.sharePhase)
        rig.media.serviceResult(current, true) { starts++ }
        rig.media.serviceResult(current, true) { starts++ }
        assertEquals(1, starts)
        assertTrue(rig.media.state.sharing)
        rig.media.projectionStopped(old)
        assertTrue(rig.media.state.sharing)
    }

    @Test fun indicatorRequiresCaptureSuccessAndFailureReleasesCapturedEngine() {
        val rig = Rig()
        val request = rig.consent()
        assertFalse(rig.media.state.sharing)
        rig.media.serviceResult(request, true) {
            assertSame(rig.engine, it)
            assertFalse(rig.media.state.sharing)
            throw IllegalStateException("capture failed")
        }
        assertFalse(rig.media.state.sharing)
        assertEquals(1, rig.engine.stops)
        assertEquals(listOf(request), rig.stopped)
    }

    @Test fun serviceResultAfterCallEndCannotStartCaptureOrSetAnErrorOnNewCall() {
        val rig = Rig()
        val request = rig.consent()
        rig.media.end("a")
        rig.media.begin("b", true)
        val before = rig.media.state
        rig.media.serviceResult(request, true) { fail("Late capture") }
        assertEquals(before, rig.media.state)
        assertEquals(0, rig.engine.stops)
    }

    @Test fun callEndingDuringCaptureStartupReleasesLateCaptureAndCannotShowActive() {
        val rig = Rig()
        val request = rig.consent()
        rig.media.serviceResult(request, true) {
            rig.media.end("a")
            rig.media.begin("b", true)
        }
        assertFalse(rig.media.state.sharing)
        assertEquals("b", rig.media.state.attemptId)
        assertTrue(rig.engine.stops > 0)
        assertNull(rig.media.state.error)
    }

    @Test fun failedShareReleaseBlocksReplacementAndRetriesOnlyFailedRelease() {
        val rig = Rig()
        val request = rig.share()
        rig.engine.stopFailures = 1
        try { rig.media.stopShare("a"); fail("Cleanup failure must reach call owner") }
        catch (_: IllegalStateException) {}
        assertFalse(rig.media.state.sharing)
        assertNull(rig.media.requestShare("a"))
        assertEquals(listOf(request), rig.stopped)
        rig.media.end("a")
        assertEquals(2, rig.engine.stops)
        assertEquals(listOf(request), rig.stopped)
        assertNull(rig.media.state.attemptId)
    }

    @Test fun systemStopAndReplacementReleaseOnlyTheOriginalCapture() {
        val rig = Rig()
        val request = rig.share()
        rig.media.projectionStopped(request)
        rig.media.projectionStopped(request)
        assertFalse(rig.media.state.sharing)
        assertEquals(1, rig.engine.stops)
        val second = rig.share()
        rig.media.attachEngine("a", Engine())
        assertEquals(2, rig.engine.stops)
        rig.media.projectionStopped(second)
        assertEquals(2, rig.engine.stops)
    }

    @Test fun backgroundCameraRestrictionDoesNotPauseSharingButFocusAndBandwidthDo() {
        val rig = Rig()
        rig.share()
        rig.media.foreground("a", false)
        assertFalse(rig.media.state.cameraEnabled)
        assertTrue(rig.engine.screenEnabled)
        assertFalse(rig.media.state.restrictions.any { it.contains("background") })
        rig.media.bandwidth("a", true)
        assertFalse(rig.engine.screenEnabled)
        rig.media.bandwidth("a", false)
        rig.media.focus("a", false)
        assertFalse(rig.engine.screenEnabled)
    }

    @Test fun cameraPolicyNeverWritesToTheSharedTrackAndResumesAfterStopping() {
        val rig = Rig()
        val request = rig.consent()
        rig.media.foreground("a", false)
        rig.engine.cameraTrackWrites.clear()
        rig.media.serviceResult(request, true) {}
        rig.media.camera("a", true)
        rig.media.foreground("a", true)
        assertTrue(rig.engine.screenEnabled)
        assertTrue(rig.engine.cameraTrackWrites.isEmpty())
        rig.media.projectionStopped(request)
        assertEquals(listOf(false), rig.engine.cameraTrackWrites)
    }

    @Test fun closedOrUnverifiedEngineCannotCreateShareAndTrackAvailabilityIsVisible() {
        val rig = Rig()
        rig.engine.isCipherVerified = false
        rig.media.refreshEngine("a")
        assertNull(rig.media.requestShare("a"))
        assertFalse(rig.engine.tracks.audioTransmissionEnabled)
        assertTrue(rig.media.state.restrictions.any { it.contains("Connecting sound and video") })
    }

    @Test fun encoderFailureStopsSharingAndReportsVideoAvailabilityUntilEngineReplacement() {
        val rig = Rig()
        rig.share()
        rig.media.videoUnavailable("a")
        assertFalse(rig.media.state.sharing)
        assertFalse(rig.engine.tracks.videoTransmissionEnabled)
        assertTrue(rig.engine.tracks.audioTransmissionEnabled)
        assertTrue(rig.media.state.restrictions.any { it.contains("Your video can’t be sent") })
        assertNull(rig.media.requestShare("a"))
        rig.media.attachEngine("a", Engine())
        assertTrue(rig.media.state.cameraEnabled)
    }

    @Test fun routeFailureKeepsConfirmedDeviceAndAvailability() {
        val rig = Rig()
        rig.media.route("a", UiState.AudioDevice.SPEAKER, setOf(UiState.AudioDevice.SPEAKER))
        rig.media.route("a", UiState.AudioDevice.SPEAKER, setOf(UiState.AudioDevice.SPEAKER), failed = true)
        val screen = rig.media.state.applyTo(UiState.InCall())
        assertEquals(UiState.AudioDevice.SPEAKER, screen.audioDevice)
        assertFalse(screen.isBluetoothAvailable)
        assertTrue(screen.mediaRestrictions.contains("Couldn’t switch the sound"))
        rig.media.route("a", UiState.AudioDevice.WIRED, setOf(UiState.AudioDevice.WIRED))
        assertEquals(UiState.AudioDevice.WIRED, rig.media.state.route)
        assertNull(rig.media.state.routeError)
    }

    @Test fun canceledServiceRegistrationDiscardsResultAndOldCancelCannotRemoveNewRequest() {
        val requests = ShareServiceRequests()
        val old = ShareRequest("a", "1")
        val current = ShareRequest("a", "2")
        var acknowledgements = 0
        requests.register(old) { fail("Old callback") }
        requests.cancel(old)
        assertFalse(requests.current(old))
        requests.complete(old, true)
        requests.register(current) { acknowledgements++ }
        requests.cancel(old)
        requests.complete(old, true)
        requests.complete(current, true)
        requests.complete(current, true)
        assertEquals(1, acknowledgements)
        assertTrue(requests.current(current))
    }

    @Test fun disposalRunsDespiteStopFailureAndDisposedCaptureIsNeverStoppedAgain() {
        var stops = 0
        var disposals = 0
        val cleanup = CaptureRelease({ stops++; throw IllegalStateException() }, { disposals++ })
        cleanup.run()
        cleanup.run()
        assertEquals(1, stops)
        assertEquals(1, disposals)
    }

    @Test fun failedDisposalRemainsRetryableWithoutRepeatingSuccessfulStop() {
        var stops = 0
        var disposals = 0
        val cleanup = CaptureRelease({ stops++ }, { if (++disposals == 1) throw IllegalStateException() })
        try { cleanup.run(); fail("Must report failed disposal") } catch (_: IllegalStateException) {}
        cleanup.run()
        assertEquals(1, stops)
        assertEquals(2, disposals)
    }
}
