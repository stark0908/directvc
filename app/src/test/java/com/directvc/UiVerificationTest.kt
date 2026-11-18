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
        val layout = File("src/main/res/layout/environment_call.xml").readText()
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText().replace("views.", "").replace("local.", "")
        assertTrue(layout.contains("@+id/iv_remote_mute_indicator"))
        assertTrue(layout.contains("android:background=\"@color/call_surface\""))
        assertFalse(layout.contains("Audio continuing • Phone locked or in pocket"))
        assertFalse(mainActivity.contains("Audio continuing. Peer turned their camera off."))
        assertTrue(mainActivity.contains("if (isLocalVideoExpanded) toggleVideoFocus()"))
    }

    @Test
    fun testVideoFocusSwapsTracksWithoutResizingViews() {
        val layout = File("src/main/res/layout/environment_call.xml").readText()
        val mainActivity = File("src/main/java/com/directvc/MainActivity.kt").readText().replace("views.", "").replace("local.", "")
        val remoteRenderer = layout.substringAfter("@+id/remote_video_view").substringBefore("</org.webrtc.SurfaceViewRenderer>")
        val preview = layout.substringAfter("@+id/local_preview").substringBefore("</FrameLayout>")
        assertTrue(remoteRenderer.contains("android:layout_width=\"match_parent\""))
        assertTrue(preview.contains("android:layout_width=\"@dimen/preview_width\""))
        assertTrue(preview.contains("<com.directvc.ui.screens.TextureVideoRenderer"))
        assertTrue(mainActivity.contains("VideoSinks(remoteVideoView, localVideoView)"))
        assertTrue(mainActivity.contains("VideoSinks(localVideoView, remoteVideoView)"))
        assertFalse(mainActivity.contains("remoteVideoView.setZOrderMediaOverlay(isLocalVideoExpanded)"))
        assertFalse(mainActivity.contains("localVideoView.setZOrderMediaOverlay(!isLocalVideoExpanded)"))
    }

    @Test
    fun testPeerPresentRefreshesStandbyAfterCallEnded() {
        val mainActivity = File("src/main/java/com/directvc/app/AppGraph.kt").readText()
        val peerPresentBlock = mainActivity.substringAfter("override fun onPeerPresent() {")
            .substringBefore("override fun onPeerLeft() {")
        val standbyRefresh = peerPresentBlock.indexOf("if (currentUiState is UiState.Standby)")
        val callEndedGuard = peerPresentBlock.indexOf("callStateMachine.currentState == CallState.CALL_ENDED")

        assertTrue("Existing standby UI must be reconciled before the CALL_ENDED early return", standbyRefresh >= 0 && standbyRefresh < callEndedGuard)
        assertTrue(peerPresentBlock.contains("standbyState(isPeerOnline = true)"))
    }

    @Test
    fun testInterruptedCallHintIsPresented() {
        val owner = File("src/main/java/com/directvc/app/AppGraph.kt").readText()
        val standbyBlock = owner.substringAfter("fun standbyState(")
            .substringBefore("private fun updatePresenceDots(")
        val standbyRenderBlock = File("src/main/java/com/directvc/ui/screens/StandbyRenderer.kt").readText()

        assertTrue(standbyBlock.contains("storage.getCallAttemptId() != null"))
        assertTrue(standbyBlock.contains("\"Rejoin\" else \"Start Call\""))
        assertTrue(standbyRenderBlock.contains("btnStartCall.text = views.copy(state.actionText)"))
        // Rejoin decisions are exercised through CallControllerTest sequences.
    }

    @Test
    fun testSessionRelayRequiresMatchingCallAttemptId() {
        val mainActivity = File("src/main/java/com/directvc/app/AppGraph.kt").readText()
        val relayBlock = mainActivity.substringAfter("override fun onRelayMessageReceived(dataBase64: String) {")
            .substringBefore("private var activeInvitationCallId")

        assertTrue(relayBlock.contains("CallAttemptCorrelation.matches(json, activeCallAttemptId)"))
        assertTrue(relayBlock.contains("json.remove(CallAttemptCorrelation.FIELD)"))
    }

    @Test
    fun testLocalPreviewSupportsDragSnapAndStashRestore() {
        val mainActivity = File("src/main/java/com/directvc/ui/screens/CallChromeRenderer.kt").readText().replace("views.", "").replace("local.", "").replace("fun ", "private fun ")
        val touchBlock = mainActivity.substringAfter("private fun handleLocalPreviewTouch(view: View, event: MotionEvent): Boolean {")
            .substringBefore("private fun moveLocalPreview(")
        val snapBlock = mainActivity.substringAfter("private fun snapLocalPreview() {")
            .substringBefore("private fun restoreLocalPreview()")

        assertTrue(touchBlock.contains("ViewConfiguration.get(rootContainer.context).scaledTouchSlop"))
        assertTrue(touchBlock.contains("snapLocalPreview()"))
        assertTrue(touchBlock.contains("restoreLocalPreview()"))
        assertTrue(touchBlock.contains("view.performClick()"))
        assertTrue(File("src/main/java/com/directvc/MainActivity.kt").readText().contains("views.localPreview.setOnClickListener { toggleVideoFocus() }"))
        assertTrue(snapBlock.contains("previewStashedSide = -1"))
        assertTrue(snapBlock.contains("previewStashedSide = 1"))
        assertTrue(snapBlock.contains("cornerZone = (maxY - topY) / 10"))
    }

    @Test
    fun testBottomPreviewMakesRoomForVisibleControlsDock() {
        val mainActivity = File("src/main/java/com/directvc/ui/screens/CallChromeRenderer.kt").readText().replace("views.", "").replace("local.", "").replace("fun ", "private fun ")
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
            .substringBefore("private fun bindSettingsSheetSwipe(")

        assertTrue(bottomPositionBlock.contains("dockVisible"))
        assertTrue(bottomPositionBlock.contains("dockHeight"))
        assertTrue(bottomPositionBlock.contains("(16 * density).toInt()"))
        assertTrue(topPositionBlock.contains("(12 * density).toInt()"))
        assertTrue(anchoredPositionBlock.contains("previewTopAnchored"))
        assertTrue(anchoredPositionBlock.contains("previewBottomAnchored"))
        assertTrue(anchoredPositionBlock.contains("animateLocalPreviewTop"))
        assertTrue(autoHideBlock.contains("animateControlsDock(show = false)"))
        assertTrue(toggleBlock.contains("animateControlsDock(areInCallControlsVisible)"))
        assertTrue(dockAnimationBlock.contains("Fade().setDuration(220L)"))
        assertTrue(dockAnimationBlock.contains("generation == controlsAnimationGeneration"))
        assertTrue(mainActivity.contains("preview.animate().translationY(0f).setDuration(220L)"))
    }
}
