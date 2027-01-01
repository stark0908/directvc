package com.directvc.ui

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.directvc.R
import com.directvc.app.AppPresenter
import com.directvc.app.UiLocalState
import com.directvc.call.CallModel
import com.directvc.call.CallPhase
import com.directvc.net.PeerPresence
import com.directvc.ui.screens.CallChromeRenderer
import com.directvc.ui.screens.MainVideoFrame
import com.directvc.ui.screens.ScreenRenderer
import com.directvc.ui.screens.ScreenViews
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

private val PHONE = com.directvc.pairing.PeerKey.of(ByteArray(91) { 1 })
private val OTHER_PHONE = com.directvc.pairing.PeerKey.of(ByteArray(91) { 2 })

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenRendererTest {
    private val activity = Robolectric.buildActivity(Activity::class.java)
    private lateinit var views: ScreenViews
    private lateinit var chrome: CallChromeRenderer
    private lateinit var renderer: ScreenRenderer
    private val local = UiLocalState()
    private val actions = mutableListOf<UiAction>()
    private var model = ScreenModel(UiState.Pairing.EnterAddress)
    private val presenter = AppPresenter()

    @Before fun setUp() {
        activity.create()
        activity.get().setTheme(R.style.Theme_DirectVC)
        activity.get().setContentView(R.layout.activity_main)
        views = ScreenViews(activity.get().findViewById(R.id.root_container))
        chrome = CallChromeRenderer(views, local, Handler(Looper.getMainLooper()), actions::add)
        renderer = ScreenRenderer(views, local, chrome, actions::add)
    }

    @After fun tearDown() {
        chrome.detach()
        activity.destroy()
    }

    private fun render(state: UiState, id: String? = "call", phase: CallPhase = when (state) {
        is UiState.OutgoingCall -> CallPhase.OUTGOING
        is UiState.IncomingCall -> CallPhase.INCOMING
        is UiState.Connecting -> CallPhase.SETUP
        is UiState.InCall -> CallPhase.ACTIVE
        is UiState.CallEnded -> CallPhase.ENDED
        else -> CallPhase.IDLE
    }) {
        model = presenter.screen(state, CallModel(attemptId = id, phase = phase))
        renderer.render(model)
    }

    private val states: List<UiState> get() = listOf(
        UiState.PermissionRequired(listOf("camera")),
        UiState.PermissionRequired(listOf("camera"), true),
        UiState.Pairing.EnterAddress, UiState.Pairing.Connecting, UiState.Pairing.WaitingForPeer,
        UiState.Pairing.ExchangingCodes, UiState.Pairing.Confirming, UiState.Pairing.WindowClosed,
        UiState.Pairing.ServerUnreachable, UiState.Pairing.CompareCode("12345678", "pair"),
        UiState.Pairing.AwaitingApproval("12345678"), UiState.Pairing.AwaitingApproval(""),
        UiState.Pairing.Failed("Failed"), UiState.Pairing.SaveFailed, UiState.Pairing.DamagedRecord,
        UiState.Pairing.ServerRejected(), UiState.Pairing.InternalError,
        UiState.ConnectingToServer(0, "wss://example.test"), UiState.ConnectingToServer(5, "wss://example.test"),
        UiState.Standby(), UiState.Standby("Call Interrupted", "Try again", PeerPresence.READY, "Rejoin"),
        UiState.Standby("On another call", "Try again when the call is over.", PeerPresence.BUSY),
        UiState.OutgoingCall(attemptId = "call"), UiState.IncomingCall(attemptId = "call"),
        UiState.OutgoingCall("Bea", "call"), UiState.IncomingCall("Bea", "call"), UiState.Standby(phoneName = "Bea"),
        UiState.Pairing.ServerRejected("Bea"), UiState.Pairing.AwaitingApproval("12345678", phoneName = "Bea"), UiState.NamePhone(PHONE, "Person 2"), UiState.NamePhone(PHONE, "Person 3"),
        UiState.PhoneList(listOf(PhoneRow(PHONE, "Bea", PhoneStatus.READY), PhoneRow(OTHER_PHONE, "Cal", PhoneStatus.WAITING))),
        UiState.PhoneList(listOf(PhoneRow(PHONE, "Bea", PhoneStatus.OFFLINE), PhoneRow(OTHER_PHONE, "Cal", PhoneStatus.BUSY))),
        UiState.Connecting(), UiState.InCall(),
        UiState.InCall(isReconnecting = true, isMicMuted = true, isCameraOff = true,
            isScreenSharing = true, isRemoteCameraOff = true, isRemoteMicMuted = true,
            mediaRestrictions = listOf("Audio paused")),
        UiState.InCall(isInPictureInPicture = true),
        UiState.CallEnded(durationText = "01:23", attemptId = "call"), UiState.CallEnded(),
        UiState.Error("Error", "Message", "Retry", UiAction.RetryIdentity)
    )

    /** Properties rendered on the real XML tree, including hidden controls and their clickability. */
    private fun snapshot(): Map<Int, List<Any?>> {
        fun descendants(view: View): List<View> = listOf(view) +
            if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
        return descendants(views.rootContainer).filter { it.id != View.NO_ID }.associate { view ->
            view.id to listOf(view.visibility, view.isEnabled, view.isClickable, view.alpha, view.translationY,
                (view as? TextView)?.text?.toString(),
                (view as? ImageView)?.drawable?.let { shadowOf(it).createdFromResId },
                view.background?.let { shadowOf(it).createdFromResId })
        }
    }

    @Test fun everyScreenTransitionMatchesAFreshRender() {
        val clean = UiState.Error("Reset", "Reset", "Back", UiAction.ShowPairing)
        val expected = states.associateWith { target -> render(clean); render(target); snapshot() }
        for (source in states) for (target in states) {
            render(source)
            render(target)
            val actual = snapshot()
            for ((id, properties) in expected.getValue(target)) {
                assertEquals("${source.javaClass.simpleName} → $target: ${activity.get().resources.getResourceEntryName(id)}",
                    properties, actual[id])
            }
        }
        assertTrue("Rendering must not dispatch workflow actions", actions.isEmpty())
    }

    @Test fun aChangedDotKeepsTheRowsAndIsSpoken() {
        fun list(status: PhoneStatus) = UiState.PhoneList(listOf(PhoneRow(PHONE, "Bea", status), PhoneRow(OTHER_PHONE, "Cal", PhoneStatus.OFFLINE)))
        render(list(PhoneStatus.READY))
        val row = views.phoneList.getChildAt(0)
        assertEquals("Bea, ready", row.contentDescription)
        render(list(PhoneStatus.BUSY))
        assertSame(row, views.phoneList.getChildAt(0))
        assertEquals("Bea, on another call", row.contentDescription)
        assertEquals(View.GONE, views.viewDotPeer.visibility)
        row.performClick()
        assertEquals(listOf<UiAction>(UiAction.OpenPhone(PHONE)), actions)
    }

    @Test fun drawingTheNameScreenAgainKeepsWhatWasTyped() {
        render(UiState.NamePhone(PHONE, "Person 2"))
        views.inputPhoneName.setText(" ")
        views.btnStateAction.performClick()
        assertTrue("An empty name is refused", actions.isEmpty())
        views.inputPhoneName.setText("Bea")
        render(UiState.NamePhone(PHONE, "Person 2"))
        views.btnStateAction.performClick()
        assertEquals(listOf<UiAction>(UiAction.RenamePhone(PHONE, "Bea")), actions)
    }

    @Test fun pairingControlsBindAttemptIdsAndAreClearedOnExit() {
        render(UiState.Pairing.CompareCode("12345678", "old"))
        assertEquals("1234  5678", views.tvPairingCode.text.toString())
        views.btnMatchCode.performClick()
        views.btnRejectCode.performClick()
        assertEquals(listOf(UiAction.MatchCode("old"), UiAction.RejectCode("old")), actions)
        render(UiState.Pairing.AwaitingApproval("12345678"))
        assertEquals("directvc approve 12345678", views.tvApprovalCommand.text.toString())
        render(UiState.Pairing.AwaitingApproval("12345678", checking = true))
        assertEquals("Checking server approval…", views.tvAwaitingApproval.text.toString())
        render(UiState.Standby())
        assertEquals("", views.tvApprovalCommand.text.toString())
        assertFalse(views.btnMatchCode.performClick())
        assertFalse(views.btnRejectCode.performClick())
        assertEquals(2, actions.size)
    }

    @Test fun invitationSetupAndActiveHangupUseTheRenderedAttempt() {
        render(UiState.OutgoingCall(attemptId = "first"), "first")
        assertEquals(View.VISIBLE, views.btnCancelOutgoingCall.visibility)
        views.btnCancelOutgoingCall.performClick()
        assertEquals(UiAction.CancelCall("first"), actions.last())
        render(UiState.IncomingCall(attemptId = "second"), "second")
        assertEquals(View.GONE, views.btnCancelOutgoingCall.visibility)
        views.btnAcceptCall.performClick()
        views.btnDeclineCall.performClick()
        assertEquals(UiAction.AcceptCall("second"), actions[1])
        assertEquals(UiAction.DeclineCall("second"), actions[2])
        render(UiState.Connecting(), "second")
        assertEquals(View.VISIBLE, views.btnCancelOutgoingCall.visibility)
        views.btnCancelOutgoingCall.performClick()
        assertEquals(UiAction.CancelCall("second"), actions.last())
        render(UiState.Connecting("Ending call…"), "second", CallPhase.TERMINATING)
        assertEquals(View.GONE, views.btnCancelOutgoingCall.visibility)
        render(UiState.InCall(), "second")
        assertEquals(View.GONE, views.btnCancelOutgoingCall.visibility)
        views.btnEndCall.performClick()
        assertEquals(UiAction.CancelCall("second"), actions.last())
        render(UiState.Standby())
        assertFalse(views.btnEndCall.performClick())
    }

    @Test fun endedAndErrorsDispatchDataActionsAndClearOldDuration() {
        render(UiState.CallEnded(durationText = "03:45", attemptId = "ended"))
        assertEquals("Duration: 03:45", views.tvCallEndedDuration.text.toString())
        views.btnStartCall.performClick()
        views.btnStateAction.performClick()
        assertEquals(listOf(UiAction.CallAgain("ended"), UiAction.ReturnToStandby("ended")), actions)
        val retry = UiAction.RetryCleanup("ended")
        render(UiState.Error("Cleanup Failed", "Release failed", "Retry cleanup", retry))
        assertEquals(View.GONE, views.tvCallEndedDuration.visibility)
        assertEquals("", views.tvCallEndedDuration.text.toString())
        views.btnStateAction.performClick()
        assertEquals(retry, actions.last())
        render(UiState.Standby())
        assertFalse(views.btnStateAction.performClick())
    }

    @Test fun mediaOverlaysRespectPriorityAndPipRestoresChrome() {
        render(UiState.InCall(isRemoteOnHold = true, isRemoteCameraOff = true, isRemoteVideoPaused = true))
        assertEquals("Call on hold", views.tvRemotePausedTitle.text.toString())
        render(UiState.InCall(isRemoteCameraOff = true, isRemoteVideoPaused = true))
        assertEquals("Their camera is off", views.tvRemotePausedTitle.text.toString())
        render(UiState.InCall(isRemoteVideoPaused = true))
        assertEquals("Their video is paused", views.tvRemotePausedTitle.text.toString())
        assertSame(views.rootContainer, views.remoteVideoPausedOverlay.parent)
        chrome.toggleVideoFocus()
        assertSame(views.localPreview, views.remoteVideoPausedOverlay.parent)
        chrome.toggleVideoFocus()
        assertSame(views.rootContainer, views.remoteVideoPausedOverlay.parent)
        render(UiState.InCall(isInPictureInPicture = true, isScreenSharing = true,
            isRemoteMicMuted = true, mediaRestrictions = listOf("Paused")))
        listOf(views.controlsLayout, views.btnServerSettings, views.tvCallTimer, views.localPreview,
            views.ivRemoteMuteIndicator, views.tvMediaRestrictions, views.tvScreenShareIndicator).forEach {
            assertEquals(View.GONE, it.visibility)
        }
        render(UiState.InCall(isScreenSharing = true))
        assertEquals(View.VISIBLE, views.controlsLayout.visibility)
        assertEquals(View.VISIBLE, views.tvCallTimer.visibility)
        assertEquals(View.VISIBLE, views.tvScreenShareIndicator.visibility)
        assertEquals(View.GONE, views.remoteVideoPausedOverlay.visibility)
    }

    @Test fun delayedAutoHideCannotHideANewerScreen() {
        render(UiState.InCall())
        chrome.scheduleControlsAutoHide()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        render(UiState.Pairing.EnterAddress)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(View.VISIBLE, views.btnServerSettings.visibility)
        assertEquals(1f, views.btnServerSettings.alpha)
        assertEquals(View.GONE, views.controlsLayout.visibility)
        assertTrue(local.areInCallControlsVisible)
    }

    @Test fun permissionAndRecoveryButtonsUseTypedActions() {
        render(UiState.PermissionRequired(emptyList()))
        views.btnStateAction.performClick()
        render(UiState.PermissionRequired(emptyList(), true))
        views.btnStateAction.performClick()
        render(UiState.Pairing.SaveFailed)
        views.btnStateAction.performClick()
        render(UiState.Pairing.DamagedRecord)
        views.btnStateAction.performClick()
        render(UiState.Pairing.ServerRejected())
        views.btnStateAction.performClick()
        assertEquals(listOf(UiAction.RequestPermissions(false), UiAction.RequestPermissions(true),
            UiAction.RetryPairingSave, UiAction.ResetPairing, UiAction.Reconnect), actions)
    }
    @Test fun previewCanStashOnEitherEdgeAndRestoreInsideTheCallCanvas() {
        render(UiState.InCall())
        views.rootContainer.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        views.rootContainer.layout(0, 0, 1080, 1920)
        chrome.moveLocalPreview(-views.localPreview.width * 4 / 5, chrome.localPreviewTopY())
        chrome.snapLocalPreview()
        assertEquals(-1, local.previewStashedSide)
        chrome.restoreLocalPreview()
        assertEquals(0, local.previewStashedSide)
        val restored = views.localPreview.layoutParams as android.widget.FrameLayout.LayoutParams
        assertTrue(restored.leftMargin >= 0)
        assertEquals(chrome.localPreviewTopY(), restored.topMargin)
        chrome.moveLocalPreview(1080 - views.localPreview.width / 5, chrome.localPreviewTopY())
        chrome.snapLocalPreview()
        assertEquals(1, local.previewStashedSide)
        chrome.restoreLocalPreview()
        val right = views.localPreview.layoutParams as android.widget.FrameLayout.LayoutParams
        assertTrue(right.leftMargin + views.localPreview.width <= 1080)
        assertTrue(local.previewTopAnchored)
        assertFalse(local.previewBottomAnchored)
    }

    @Test fun aWidePictureIsShownWholeAndAnUprightOneFillsTheScreen() {
        activity.start().resume().visible()
        render(UiState.InCall())
        fun layout(width: Int, height: Int) {
            views.rootContainer.layoutParams = views.rootContainer.layoutParams.also { it.width = width; it.height = height }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(width to height, views.rootContainer.width to views.rootContainer.height)
        }
        fun picture() = views.remoteVideoView.layoutParams.let { it.width to it.height }
        val fills = android.view.ViewGroup.LayoutParams.MATCH_PARENT.let { it to it }
        val whole = android.view.ViewGroup.LayoutParams.WRAP_CONTENT.let { it to it }
        layout(1080, 2400)
        val frame = MainVideoFrame(views)
        var taps = 0
        frame.onTapBeside { taps++ }
        fun size(width: Int, height: Int, rotation: Int) {
            frame.onFrameResolutionChanged(width, height, rotation)
            shadowOf(Looper.getMainLooper()).idle()
        }
        size(1280, 720, 90) // a phone held upright sends its picture turned
        assertEquals(fills, picture())
        assertFalse(views.rootContainer.isClickable)
        size(1280, 720, 0)
        assertEquals(whole, picture())
        views.rootContainer.performClick()
        assertEquals(1, taps)
        size(1280, 720, 90)
        assertEquals(fills, picture())
        layout(2400, 1080)
        assertEquals(whole, picture())
    }

    @Test fun previewClearanceFollowsControlsAndFocusKeepsViewSizes() {
        render(UiState.InCall())
        views.rootContainer.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        views.rootContainer.layout(0, 0, 1080, 1920)
        val visibleTop = chrome.localPreviewTopY()
        val visibleBottom = chrome.localPreviewBottomY()
        val remote = views.remoteVideoView.layoutParams
        val preview = views.localPreview.layoutParams
        chrome.toggleVideoFocus()
        assertTrue(local.isLocalVideoExpanded)
        assertSame(remote, views.remoteVideoView.layoutParams)
        assertSame(preview, views.localPreview.layoutParams)
        chrome.toggleInCallControls()
        assertTrue(chrome.localPreviewTopY() < visibleTop)
        assertTrue(chrome.localPreviewBottomY() > visibleBottom)
        render(UiState.InCall(isInPictureInPicture = true))
        assertFalse(local.isLocalVideoExpanded)
        render(UiState.Standby())
        assertTrue(local.areInCallControlsVisible)
    }

    @Test @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun callStatusesAndControlsFitTheSmallPhoneWithoutCoveringPreview() {
        render(UiState.InCall(isReconnecting = true, isScreenSharing = true, isRemoteMicMuted = true, isRemoteCameraOff = true,
            mediaRestrictions = listOf("Mic paused – phone call", "Video paused – weak network")))
        fun layout() {
            views.rootContainer.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            views.rootContainer.layout(0, 0, 360, 640)
        }
        layout()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        layout()
        val statuses = listOf(views.tvCallTimer.parent as View, views.pbNetworkDrop, views.tvReconnectingBanner,
            views.tvMediaRestrictions, views.tvScreenShareIndicator)
        statuses.zipWithNext().forEach { (before, after) -> assertTrue(before.bottom <= after.top) }
        // Timer and remote-mute icon share one row without overlapping.
        assertSame(views.tvCallTimer.parent, views.ivRemoteMuteIndicator.parent)
        assertTrue(views.tvCallTimer.right <= views.ivRemoteMuteIndicator.left)
        assertTrue(views.localPreview.top >= views.callStatusContainer.bottom)
        val controls = listOf(views.btnMute, views.btnCameraToggle, views.btnScreenShare,
            views.btnSwitchCamera, views.btnEndCall)
        controls.forEach { assertTrue(it.width >= 48 && it.height >= 48) }
        controls.zipWithNext().forEach { (before, after) -> assertTrue(before.right + 8 <= after.left) }
        assertTrue(views.controlsLayout.left >= 0 && views.controlsLayout.right <= 360)
        assertFalse("Recovery progress must not cover the camera-off identity",
            android.graphics.Rect.intersects(boundsInRoot(views.pbNetworkDrop), boundsInRoot(views.tvPausedAvatarInitial)))
        assertTrue(actions.isEmpty())
    }

    @Test fun zeroAnimatorScaleAppliesChromeAndSheetStateImmediately() {
        android.provider.Settings.Global.putFloat(activity.get().contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        render(UiState.InCall())
        chrome.toggleInCallControls()
        assertEquals(View.GONE, views.controlsLayout.visibility)
        assertEquals(View.GONE, views.btnServerSettings.visibility)
        chrome.toggleInCallControls()
        assertEquals(View.VISIBLE, views.controlsLayout.visibility)
        assertEquals(1f, views.controlsLayout.alpha)
        chrome.animateSettingsSheet(show = true)
        assertEquals(View.VISIBLE, views.settingsModalBackdrop.visibility)
        assertEquals(0f, views.settingsModalSheet.translationY)
        chrome.animateSettingsSheet(show = false)
        assertEquals(View.GONE, views.settingsModalBackdrop.visibility)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(View.VISIBLE, views.btnServerSettings.visibility)
        assertTrue(actions.isEmpty())
    }

    private fun moments(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val event = android.view.MotionEvent.obtain(now, now, action, x, y, 0)
        chrome.handleLocalPreviewTouch(view, event)
        event.recycle()
    }

    @Test fun aDroppedPreviewGlidesToTheEdgeAndCanBeCaughtMidway() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true) // real frames, so halfway can be seen
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        activity.start().resume().visible()
        render(UiState.InCall())
        moments(600)
        val preview = views.localPreview
        fun seen() = (preview.layoutParams as android.widget.FrameLayout.LayoutParams).leftMargin + preview.translationX
        chrome.snapLocalPreview()
        moments(600)
        val edge = seen()
        touch(preview, android.view.MotionEvent.ACTION_DOWN, 200f, 200f)
        touch(preview, android.view.MotionEvent.ACTION_MOVE, 160f, 200f)
        touch(preview, android.view.MotionEvent.ACTION_CANCEL, 160f, 200f)
        assertEquals("It starts where it was let go", edge - 40, seen(), 1f)
        moments(64)
        val midway = seen()
        assertTrue("$midway", midway > edge - 40 && midway < edge)
        touch(preview, android.view.MotionEvent.ACTION_DOWN, 160f, 200f)
        moments(200)
        assertEquals("Held", midway, seen(), 1f)
        touch(preview, android.view.MotionEvent.ACTION_CANCEL, 160f, 200f)
        render(UiState.InCall(isMicMuted = true))
        assertEquals("A mute does not make it jump", midway, seen(), 1f)
        moments(600)
        assertEquals("Never stranded", edge, seen(), 0f)
    }

    @Test fun theSheetLeavesTheWayItCameAndCanTurnBack() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true) // real frames, so halfway can be seen
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        activity.start().resume().visible()
        render(UiState.Standby())
        val sheet = views.settingsModalSheet
        local.settingsOpen = true
        chrome.animateSettingsSheet(show = true)
        moments(64)
        assertTrue("Rising", sheet.translationY > 0f)
        render(UiState.Standby(presence = com.directvc.net.PeerPresence.READY))
        assertTrue("A new screen behind it does not make it jump", sheet.translationY > 0f)
        moments(600)
        assertEquals(0f, sheet.translationY)
        local.settingsOpen = false
        chrome.animateSettingsSheet(show = false)
        moments(64)
        val leaving = sheet.translationY
        assertTrue(leaving > 0f && views.settingsModalBackdrop.visibility == View.VISIBLE)
        local.settingsOpen = true
        chrome.animateSettingsSheet(show = true)
        assertEquals("Turns back from where it is", leaving, sheet.translationY, 1f)
        moments(600)
        assertEquals(0f, sheet.translationY)
        local.settingsOpen = false
        chrome.animateSettingsSheet(show = false)
        moments(64)
        chrome.detach()
        assertEquals("Leaving the app never leaves it half open", View.GONE, views.settingsModalBackdrop.visibility)
    }

    @Test fun aClosingSheetNeitherBlocksTapsNorComesBackByItself() {
        activity.start().resume().visible()
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        render(UiState.Standby())
        val sheet = views.settingsModalSheet
        val close = { local.settingsOpen = false; chrome.animateSettingsSheet(show = false) }
        chrome.bindSettingsSheetSwipe { close() }
        fun send(action: Int, y: Float): Boolean {
            val now = android.os.SystemClock.uptimeMillis()
            val event = android.view.MotionEvent.obtain(now, now, action, 100f, y, 0)
            return views.settingsModalBackdrop.dispatchTouchEvent(event).also { event.recycle() }
        }
        local.settingsOpen = true
        chrome.animateSettingsSheet(show = true)
        moments(600)
        val header = boundsInRoot(sheet).top + 10f
        assertTrue(send(android.view.MotionEvent.ACTION_DOWN, header))
        for (i in 1..4) { moments(16); send(android.view.MotionEvent.ACTION_MOVE, header - i * 60) }
        send(android.view.MotionEvent.ACTION_UP, header - 240)
        repeat(20) { moments(16); assertTrue("Stays on the bottom edge", sheet.translationY >= 0f) }
        moments(600)
        assertTrue(send(android.view.MotionEvent.ACTION_DOWN, header))
        moments(16)
        send(android.view.MotionEvent.ACTION_MOVE, header + 20)
        close() // Back, with the finger still down
        assertFalse("Taps reach the screen behind it", send(android.view.MotionEvent.ACTION_UP, header + 20))
        moments(600)
        assertEquals(View.GONE, views.settingsModalBackdrop.visibility)
    }

    @Test fun aPersonSlidesInFromTheRightAndTheListFromTheLeft() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true) // real frames, so halfway can be seen
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        activity.start().resume().visible()
        val list = UiState.PhoneList(listOf(PhoneRow(PHONE, "Bea", PhoneStatus.READY), PhoneRow(OTHER_PHONE, "Cal", PhoneStatus.OFFLINE)))
        render(list)
        assertEquals("Not available", views.phoneList.getChildAt(1).findViewById<TextView>(com.directvc.R.id.tv_row_phone_status).text.toString())
        render(UiState.Standby(phoneName = "Cal"))
        assertTrue(views.waitingLayout.translationX > 0f)
        assertEquals("Waiting for Cal…", views.tvWaitingText.text.toString())
        assertEquals("The title says the name", View.GONE, views.tvPhoneName.visibility)
        render(list.copy(serverLost = true))
        assertTrue(views.waitingLayout.translationX < 0f)
        assertEquals("Can’t connect right now. Still trying…", views.tvWaitingSubtext.text.toString())
        moments(600)
        assertEquals(0f, views.waitingLayout.translationX)
    }

    @Test fun springsSettleWithoutOvershootUnlessThrown() {
        val steps = (0..500).map { it / 1000f }
        assertTrue(steps.all { com.directvc.ui.screens.springOffset(100f, 0f, 1f, it) >= 0f })
        assertTrue(steps.any { com.directvc.ui.screens.springOffset(100f, -3000f, 0.8f, it) < 0f })
        assertEquals(100f, com.directvc.ui.screens.springOffset(100f, 500f, 0.8f, 0f), 0.01f)
        assertEquals(0f, com.directvc.ui.screens.springOffset(2000f, 8000f, 1f, 0.5f), 2f)
    }

    @Test fun rapidAnimatedChangesKeepLatestScreenAndActions() {
        activity.start().resume().visible()
        render(UiState.InCall())
        chrome.toggleInCallControls()
        chrome.toggleInCallControls()
        chrome.animateSettingsSheet(show = true)
        chrome.animateSettingsSheet(show = false)
        render(UiState.OutgoingCall(attemptId = "old"), "old")
        render(UiState.IncomingCall(attemptId = "new"), "new")
        views.btnAcceptCall.performClick()
        assertEquals(listOf(UiAction.AcceptCall("new")), actions)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(View.VISIBLE, views.btnServerSettings.visibility)
        assertEquals(1f, views.btnServerSettings.alpha)
        assertEquals(View.GONE, views.controlsLayout.visibility)
        assertEquals(View.VISIBLE, views.incomingCallActions.visibility)
        assertEquals(View.GONE, views.settingsModalBackdrop.visibility)
        assertEquals(0f, views.localPreview.translationY)
    }

    private fun boundsInRoot(view: View): android.graphics.Rect = android.graphics.Rect().also {
        view.getDrawingRect(it)
        views.rootContainer.offsetDescendantRectToMyCoords(view, it)
    }

    @Test @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun setupProgressDoesNotCoverTheIdentity() {
        render(UiState.ConnectingToServer(0, "wss://example.test"))
        repeat(2) {
            views.rootContainer.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            views.rootContainer.layout(0, 0, 360, 640)
        }
        assertEquals(View.VISIBLE, views.pbConnecting.visibility)
        // The progress ring circles the avatar: concentric, and the icon fits inside the ring's empty centre
        // (inner radius = width / innerRadiusRatio 2.12 in spinner_avatar_ring.xml).
        val ring = boundsInRoot(views.pbConnecting)
        val icon = boundsInRoot(views.tvPeerAvatarInitial)
        assertEquals(ring.centerX(), icon.centerX())
        assertEquals(ring.centerY(), icon.centerY())
        val iconHalfDiagonal = kotlin.math.hypot(icon.width() / 2.0, icon.height() / 2.0)
        assertTrue("Setup progress must not cover the identity", iconHalfDiagonal < ring.width() / 2.12)
        assertTrue(actions.isEmpty())
    }

}
