package com.directvc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UiVerificationTest {

    @Test
    fun testNoExcludedDependencies() {
        val buildGradle = listOf(
            File("build.gradle"),
            File("../build.gradle"),
            File("build.gradle.kts")
        ).firstOrNull { it.exists() }

        val appBuildGradle = listOf(
            File("app/build.gradle"),
            File("build.gradle")
        ).firstOrNull { it.exists() }

        val content = (buildGradle?.readText() ?: "") + (appBuildGradle?.readText() ?: "")

        assertFalse("Compose must not be used", content.contains("androidx.compose"))
        assertFalse("Material 3 must not be used", content.contains("material3"))
        assertFalse("zxing must not be used", content.contains("zxing"))
        assertFalse("material-icons-extended must not be used", content.contains("material-icons-extended"))
    }

    @Test
    fun testManifestHardeningAndNoCallAcceptance() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }

        assertTrue("Manifest must exist", manifestFile != null && manifestFile.exists())
        val manifest = manifestFile!!.readText()

        // Hardening checks
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))

        // Strictly out-of-scope items check (Section 1.2)
        assertFalse("No push notification/telemetry receivers", manifest.contains("com.google.firebase"))
        assertFalse("No boot receiver", manifest.contains("RECEIVE_BOOT_COMPLETED"))
        assertFalse("No ringtone or telecom incoming call ringing", manifest.contains("ACTION_INCOMING_CALL"))
    }

    @Test
    fun testCipherRejectionTeardownAndExitPolicy() {
        val mainActivityFile = listOf(
            File("src/main/java/com/directvc/MainActivity.kt"),
            File("app/src/main/java/com/directvc/MainActivity.kt")
        ).firstOrNull { it.exists() }
        assertTrue("MainActivity.kt must exist", mainActivityFile != null && mainActivityFile.exists())
        val code = mainActivityFile!!.readText()

        // Verify cipher rejection immediately ends call, stops camera/mic/peerconnection, shows reason, and Close exits
        val rejectBlock = code.substringAfter("override fun onCipherNegotiationRejected(reason: String) {")
            .substringBefore("override fun onCodecFailed")

        assertTrue("Must terminate call locally before showing error", rejectBlock.contains("terminateCallLocally(showEnded = false)"))
        assertTrue("Must display Security Rejection", rejectBlock.contains("\"Security Rejection\""))
        assertTrue("Must display reason", rejectBlock.contains("reason"))
        assertTrue("Action button must be Close", rejectBlock.contains("\"Close\""))
        assertTrue("Close action must call finish()", rejectBlock.contains("finish()"))
    }

    @Test
    fun testScreenLockProtectionForReset() {
        val mainActivityFile = listOf(
            File("src/main/java/com/directvc/MainActivity.kt"),
            File("app/src/main/java/com/directvc/MainActivity.kt")
        ).firstOrNull { it.exists() }
        assertTrue("MainActivity.kt must exist", mainActivityFile != null && mainActivityFile.exists())
        val code = mainActivityFile!!.readText()

        // Button click must invoke requestResetWithScreenLock
        assertTrue(code.contains("btnResetPairing.setOnClickListener { requestResetWithScreenLock() }"))

        val resetBlock = code.substringAfter("private fun requestResetWithScreenLock() {")
            .substringBefore("fun executeReset()")

        assertTrue("Must query isDeviceSecure", resetBlock.contains("keyguardManager?.isDeviceSecure"))
        assertTrue("Must reject insecure devices without screen lock", resetBlock.contains("\"Screen Lock Required\""))
        assertTrue("Must create confirm credential intent", resetBlock.contains("createConfirmDeviceCredentialIntent"))
        assertTrue("Must launch confirm intent", resetBlock.contains("resetLockLauncher.launch(confirmIntent)"))
    }

    @Test
    fun testCodecLogUsesStatsIdWithoutHardcodedFallback() {
        val diagFile = listOf(
            File("src/main/java/com/directvc/ui/CallDiagnosticsCollector.kt"),
            File("app/src/main/java/com/directvc/ui/CallDiagnosticsCollector.kt")
        ).firstOrNull { it.exists() }
        assertTrue("CallDiagnosticsCollector.kt must exist", diagFile != null && diagFile.exists())
        val code = diagFile!!.readText()

        val statsBlock = code.substringAfter("fun onStatsReport(report: RTCStatsReport)")
            .substringBefore("val deltaBytesSent")

        // Must look up codecId directly from statsMap
        assertTrue(statsBlock.contains("val codecId = stat.members[\"codecId\"] as? String"))
        assertTrue(statsBlock.contains("report.statsMap[codecId]"))
        assertTrue(statsBlock.contains("\"mimeType\""))
        // Must NOT have hardcoded video/H265 fallback
        assertFalse(statsBlock.contains("?: \"video/H265\""))
        assertFalse(statsBlock.contains("?: \"H265\""))
    }

    @Test
    fun testInCallMuteAndCameraOffIndicatorsUseCleanOverlay() {
        val layout = File("src/main/res/layout/activity_main.xml").readText()
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        assertTrue(layout.contains("@+id/iv_remote_mute_indicator"))
        assertTrue(layout.contains("android:background=\"#18181B\""))
        assertFalse(layout.contains("Audio continuing • Phone locked or in pocket"))
        assertFalse(mainActivity.contains("Audio continuing. Peer turned their camera off."))
        assertTrue(mainActivity.contains("onRemoteMuteStateChanged(isMuted: Boolean)"))
        assertTrue(mainActivity.contains("if (isLocalVideoExpanded) toggleVideoFocus()"))
    }

    @Test
    fun testVideoFocusSwapsTracksWithoutResizingSurfaceViews() {
        val layout = File("src/main/res/layout/activity_main.xml").readText()
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val remoteRenderer = layout.substringAfter("@+id/remote_video_view").substringBefore("</org.webrtc.SurfaceViewRenderer>")
        val localRenderer = layout.substringAfter("@+id/local_video_view").substringBefore("</org.webrtc.SurfaceViewRenderer>")
        assertTrue(remoteRenderer.contains("android:layout_width=\"match_parent\""))
        assertTrue(localRenderer.contains("android:layout_width=\"110dp\""))
        assertTrue(mainActivity.contains("engine?.attachLocalSink(remoteVideoView)"))
        assertTrue(mainActivity.contains("engine?.attachRemoteSink(localVideoView)"))
        assertFalse(mainActivity.contains("remoteVideoView.setZOrderMediaOverlay(isLocalVideoExpanded)"))
        assertFalse(mainActivity.contains("localVideoView.setZOrderMediaOverlay(!isLocalVideoExpanded)"))
    }

    @Test
    fun testRecoveryFailureReturnsInCallUiToStandby() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val waitingForPeerBlock = mainActivity.substringAfter("CallState.WAITING_FOR_PEER -> {")
            .substringBefore("CallState.HANDSHAKE -> {")
        assertTrue(waitingForPeerBlock.contains("oldState == CallState.RECOVERY_FAILED"))
        assertTrue(waitingForPeerBlock.contains("currentUiState is UiState.InCall"))
        assertTrue(waitingForPeerBlock.contains("standbyState(isPeerOnline)"))
    }

    @Test
    fun testPeerPresentRefreshesStandbyAfterCallEnded() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val peerPresentBlock = mainActivity.substringAfter("override fun onPeerPresent() {")
            .substringBefore("override fun onPeerLeft() {")
        val standbyRefresh = peerPresentBlock.indexOf("if (currentUiState is UiState.Standby)")
        val callEndedGuard = peerPresentBlock.indexOf("callStateMachine.currentState == CallState.CALL_ENDED")

        assertTrue("Existing standby UI must be reconciled before the CALL_ENDED early return", standbyRefresh >= 0 && standbyRefresh < callEndedGuard)
        assertTrue(peerPresentBlock.contains("standbyState(isPeerOnline = true)"))
    }

    @Test
    fun testInterruptedCallOffersRejoinAndRecoveryAcceptsFreshInvitation() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val incomingRequestBlock = mainActivity.substringAfter("private fun handleIncomingCallRequest(json: JSONObject) {")
            .substringBefore("private fun handleCallAccepted(json: JSONObject) {")
        val standbyBlock = mainActivity.substringAfter("private fun standbyState(")
            .substringBefore("private fun updatePresenceDots(")
        val standbyRenderBlock = mainActivity.substringAfter("is UiState.Standby -> {")
            .substringBefore("is UiState.OutgoingCall -> {")

        assertTrue(standbyBlock.contains("storage.getCallAttemptId() != null"))
        assertTrue(standbyBlock.contains("\"Rejoin\" else \"Start Call\""))
        assertTrue(standbyRenderBlock.contains("btnStartCall.text = state.actionText"))
        assertTrue(incomingRequestBlock.contains("CallState.CONNECTED, CallState.RECONNECTING"))
        assertTrue(incomingRequestBlock.contains("acceptIncomingCall(callId)"))
    }

    @Test
    fun testSessionRelayRequiresMatchingCallAttemptId() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val relayBlock = mainActivity.substringAfter("override fun onRelayMessageReceived(dataBase64: String) {")
            .substringBefore("private var activeInvitationCallId")

        assertTrue(relayBlock.contains("CallAttemptCorrelation.matches(json, activeCallAttemptId)"))
        assertTrue(relayBlock.contains("json.remove(CallAttemptCorrelation.FIELD)"))
    }

    @Test
    fun testHangupIsAvailableAcrossAnActiveCallAttempt() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val renderEndButton = mainActivity.substringAfter("private fun renderActiveCallEndButton() {")
            .substringBefore("private fun handleLocalPreviewTouch(")
        val cancelBlock = mainActivity.substringAfter("private fun handleCallCancelled(json: JSONObject) {")
            .substringBefore("private fun handlePairingRelay(")

        assertTrue(renderEndButton.contains("state is UiState.OutgoingCall"))
        assertTrue(renderEndButton.contains("state is UiState.Connecting && activeCallAttemptId != null"))
        assertFalse(renderEndButton.contains("state is UiState.InCall"))
        assertTrue(mainActivity.contains("private fun endActiveCallAttempt()"))
        assertTrue(mainActivity.contains("sendSignedCallCancellation(it)"))
        assertTrue(cancelBlock.contains("callId == activeCallAttemptId"))
        assertTrue(cancelBlock.contains("terminateCallLocally(showEnded = true)"))
    }

    @Test
    fun testLocalPreviewSupportsDragSnapAndStashRestore() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val touchBlock = mainActivity.substringAfter("private fun handleLocalPreviewTouch(view: View, event: MotionEvent): Boolean {")
            .substringBefore("private fun moveLocalPreview(")
        val snapBlock = mainActivity.substringAfter("private fun snapLocalPreview() {")
            .substringBefore("private fun restoreLocalPreview()")

        assertTrue(touchBlock.contains("ViewConfiguration.get(this).scaledTouchSlop"))
        assertTrue(touchBlock.contains("snapLocalPreview()"))
        assertTrue(touchBlock.contains("restoreLocalPreview()"))
        assertTrue(touchBlock.contains("view.performClick()"))
        assertTrue(mainActivity.contains("localVideoView.setOnClickListener { toggleVideoFocus() }"))
        assertTrue(snapBlock.contains("previewStashedSide = -1"))
        assertTrue(snapBlock.contains("previewStashedSide = 1"))
        assertTrue(snapBlock.contains("minByOrNull"))
    }

    @Test
    fun testBottomPreviewMakesRoomForVisibleControlsDock() {
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText()
        val bottomPositionBlock = mainActivity.substringAfter("private fun localPreviewBottomY(): Int {")
            .substringBefore("private fun updateAnchoredPreviewPosition()")
        val topPositionBlock = mainActivity.substringAfter("private fun localPreviewTopY(): Int {")
            .substringBefore("private fun localPreviewBottomY()")
        val anchoredPositionBlock = mainActivity.substringAfter("private fun updateAnchoredPreviewPosition() {")
            .substringBefore("private fun animateLocalPreviewTop(")
        val autoHideBlock = mainActivity.substringAfter("controlsAutoHideRunnable = Runnable {")
            .substringBefore("mainHandler.postDelayed(controlsAutoHideRunnable!!")
        val toggleBlock = mainActivity.substringAfter("private fun toggleInCallControls() {")
            .substringBefore("private fun renderInCallChromeVisibility()")
        val dockAnimationBlock = mainActivity.substringAfter("private fun animateControlsDock(show: Boolean) {")
            .substringBefore("private fun scheduleApprovalCheck()")

        assertTrue(bottomPositionBlock.contains("dockVisible"))
        assertTrue(bottomPositionBlock.contains("dockHeight"))
        assertTrue(bottomPositionBlock.contains("(16 * density).toInt()"))
        assertTrue(topPositionBlock.contains("if (areInCallOverlaysVisible()) 96 else 44"))
        assertTrue(anchoredPositionBlock.contains("previewTopAnchored"))
        assertTrue(anchoredPositionBlock.contains("previewBottomAnchored"))
        assertTrue(anchoredPositionBlock.contains("animateLocalPreviewTop"))
        assertTrue(autoHideBlock.contains("animateControlsDock(show = false)"))
        assertTrue(toggleBlock.contains("animateControlsDock(show = true)"))
        assertTrue(dockAnimationBlock.contains(".translationY("))
        assertTrue(dockAnimationBlock.contains(".alpha("))
        assertTrue(mainActivity.contains("duration = 320L"))
    }
}
