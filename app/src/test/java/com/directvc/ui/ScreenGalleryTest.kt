package com.directvc.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import com.directvc.R
import com.directvc.app.AppPresenter
import com.directvc.app.UiLocalState
import com.directvc.call.CallModel
import com.directvc.call.CallPhase
import com.directvc.net.PeerPresence
import com.directvc.ui.screens.CallChromeRenderer
import com.directvc.ui.screens.ScreenRenderer
import com.directvc.ui.screens.ScreenViews
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

private val PHONE = com.directvc.pairing.PeerKey.of(ByteArray(91) { 1 })
private val OTHER_PHONE = com.directvc.pairing.PeerKey.of(ByteArray(91) { 2 })

/**
 * Renders every screen state from the real layout and renderers to PNG files, plus an index.html.
 * Not a regression test: it only runs when Gradle is given -Pscreenshots, for example
 *   ./gradlew testDebugUnitTest --tests '*ScreenGalleryTest' -Pscreenshots
 * Output: app/build/screenshots/index.html. Video surfaces render black; fonts may differ from a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h915dp-xhdpi")
class ScreenGalleryTest {
    private val screens: List<Pair<String, UiState>> = listOf(
        "permission_required" to UiState.PermissionRequired(listOf("camera", "microphone")),
        "permission_denied_permanently" to UiState.PermissionRequired(listOf("camera"), true),
        "pairing_enter_address" to UiState.Pairing.EnterAddress,
        "pairing_connecting" to UiState.Pairing.Connecting,
        "pairing_waiting_for_peer" to UiState.Pairing.WaitingForPeer,
        "pairing_exchanging_codes" to UiState.Pairing.ExchangingCodes,
        "pairing_compare_code" to UiState.Pairing.CompareCode("12345678", "pair"),
        "pairing_confirming" to UiState.Pairing.Confirming,
        "pairing_awaiting_approval" to UiState.Pairing.AwaitingApproval("12345678"),
        "pairing_awaiting_approval_checking" to UiState.Pairing.AwaitingApproval("12345678", checking = true),
        "pairing_window_closed" to UiState.Pairing.WindowClosed,
        "pairing_server_unreachable" to UiState.Pairing.ServerUnreachable,
        "pairing_failed" to UiState.Pairing.Failed("Codes didn't match – pairing cancelled"),
        "pairing_save_failed" to UiState.Pairing.SaveFailed,
        "pairing_damaged_record" to UiState.Pairing.DamagedRecord,
        "pairing_server_rejected" to UiState.Pairing.ServerRejected(),
        "pairing_internal_error" to UiState.Pairing.InternalError,
        "connecting_to_server" to UiState.ConnectingToServer(0, "wss://example.test"),
        "connecting_to_server_retry" to UiState.ConnectingToServer(5, "wss://example.test"),
        "standby_waiting" to UiState.Standby(),
        "standby_peer_online" to UiState.Standby("User is Online", "Ready to call", PeerPresence.READY),
        "standby_missed_call" to UiState.Standby("Missed Call", "User tried to call you", PeerPresence.READY),
        "standby_no_answer" to UiState.Standby("No Answer", "User didn't answer", PeerPresence.READY),
        "standby_call_interrupted" to UiState.Standby("Call Interrupted", "Try again", PeerPresence.READY, "Rejoin"),
        "standby_on_another_call" to UiState.Standby("On another call", "Try again when the call is over.", PeerPresence.BUSY),
        "standby_named" to UiState.Standby("User is Online", "Ready to call", PeerPresence.READY, phoneName = "Bea"),
        "incoming_call_named" to UiState.IncomingCall("Bea", "call"),
        "phone_list" to UiState.PhoneList(PhoneStatus.values().mapIndexed { i, status ->
            PhoneRow(if (i % 2 == 0) PHONE else OTHER_PHONE, listOf("Bea", "Cal at home", "Person 3", "A name of 24 characters")[i], status) }),
        "name_phone" to UiState.NamePhone(PHONE, "Person 2"),
        "outgoing_call" to UiState.OutgoingCall(attemptId = "call"),
        "incoming_call" to UiState.IncomingCall(attemptId = "call"),
        "connecting_call" to UiState.Connecting(),
        "in_call" to UiState.InCall(),
        "in_call_reconnecting_all_off" to UiState.InCall(isReconnecting = true, isMicMuted = true, isCameraOff = true,
            isScreenSharing = true, isRemoteCameraOff = true, isRemoteMicMuted = true,
            mediaRestrictions = listOf("Mic paused – phone call")),
        "in_call_sharing" to UiState.InCall(isScreenSharing = true),
        "in_call_restrictions" to UiState.InCall(mediaRestrictions = listOf("Mic paused – phone call",
            "Camera paused – app in background", "Video paused – weak network")),
        "in_call_reconnecting_camera_on" to UiState.InCall(isReconnecting = true, isRemoteMicMuted = true,
            mediaRestrictions = listOf("Mic paused – phone call", "Video paused – weak network")),
        "in_call_pip" to UiState.InCall(isInPictureInPicture = true),
        "in_call_pip_camera_off" to UiState.InCall(isInPictureInPicture = true, isRemoteCameraOff = true),
        "in_call_pip_reconnecting" to UiState.InCall(isInPictureInPicture = true, isReconnecting = true,
            isRemoteCameraOff = true, isScreenSharing = true, isRemoteMicMuted = true),
        "call_ended" to UiState.CallEnded(durationText = "01:23", attemptId = "call"),
        "call_ended_permission_removed" to UiState.CallEnded("Call Ended", "Permission removed", "00:42", "call"),
        "settings_standby" to UiState.Standby(),
        "settings_phones" to UiState.Standby(),
        "settings_call" to UiState.InCall(),
        "standby_named_waiting" to UiState.Standby(phoneName = "Bea"),
        "standby_server_lost" to UiState.Standby("Server unreachable", "Server unreachable, retrying"),
        "name_phone_earlier" to UiState.NamePhone(PHONE, "Person 1", isEarlier = true),
        "pairing_failed_other_left" to UiState.Pairing.Failed("The other person stopped pairing, or their connection dropped. Ask them before you try again."),
        "call_ended_no_path" to UiState.CallEnded(com.directvc.call.CallOutcome.NO_DIRECT_PATH.title,
            com.directvc.call.CallOutcome.NO_DIRECT_PATH.message, "00:00", "call"),
        "error" to UiState.Error("The server is full", "Too many connections are open right now. Try again in a minute.", "Try again", UiAction.RetryConnection)
    )

    @Test fun renderGallery() = renderGallery("normal")

    @Test fun renderLargeFontGallery() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        renderGallery("font130")
    }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun renderSmallPhoneGallery() = renderGallery("small")

    @Test @Config(qualifiers = "w240dp-h135dp-xhdpi")
    fun renderPipGallery() = renderGallery("pip")

    private fun renderGallery(variant: String) {
        assumeTrue("Run with -Pscreenshots", System.getProperty("directvc.screenshots") == "true")
        android.provider.Settings.Global.putFloat(org.robolectric.RuntimeEnvironment.getApplication().contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val out = File("build/screenshots/$variant").apply { deleteRecursively(); mkdirs() }
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_DirectVC)
        activity.setContentView(R.layout.activity_main)
        controller.start().resume().visible()
        val views = ScreenViews(activity.findViewById(R.id.root_container))
        val local = UiLocalState()
        val chrome = CallChromeRenderer(views, local, Handler(Looper.getMainLooper()), {})
        val renderer = ScreenRenderer(views, local, chrome, {})
        val presenter = AppPresenter()
        val root = activity.window.decorView
        val metrics = activity.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        val galleryScreens = if (variant == "pip") screens.filter { it.first.startsWith("in_call_pip") } else screens
        for ((name, state) in galleryScreens) {
            val phase = when (state) {
                is UiState.OutgoingCall -> CallPhase.OUTGOING
                is UiState.IncomingCall -> CallPhase.INCOMING
                is UiState.Connecting -> CallPhase.SETUP
                is UiState.InCall -> CallPhase.ACTIVE
                is UiState.CallEnded -> CallPhase.ENDED
                else -> CallPhase.IDLE
            }
            renderer.render(presenter.screen(state, CallModel(attemptId = "call", phase = phase)))
            views.settingsModalBackdrop.visibility = if (name.startsWith("settings_")) View.VISIBLE else View.GONE
            views.settingsInCallSection.visibility = if (name == "settings_call") View.VISIBLE else View.GONE
            views.settingsStandbySection.visibility = if (name == "settings_call") View.GONE else View.VISIBLE
            views.drawerSheetVideoQuality.visibility = if (name.startsWith("settings_")) View.VISIBLE else View.GONE
            com.directvc.ui.screens.SettingsPhonesRenderer(views) {}.render(if (name != "settings_phones") emptyList() else listOf(
                com.directvc.pairing.PeerRecord(PHONE, "Bea", true, null),
                com.directvc.pairing.PeerRecord(OTHER_PHONE, "A name of 24 characters", true, null)), canManage = true, canPair = true)
            chrome.detach()  // stop animations and auto-hide timers so every frame is final
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        File("build/screenshots/index.html").writeText("""
            <!doctype html><meta charset="utf-8"><title>Reminder screen gallery</title>
            <h1>Reminder screen gallery</h1>
            <ul><li><a href="normal/index.html">Normal</a></li>
            <li><a href="font130/index.html">Font scale 1.3</a></li>
            <li><a href="small/index.html">360 × 640dp</a></li>
            <li><a href="pip/index.html">PiP 240 × 135dp</a></li></ul>
        """.trimIndent())
        controller.pause().stop().destroy()

        val cards = galleryScreens.joinToString("\n") { (name, _) ->
            "<figure><img src=\"$name.png\" loading=\"lazy\"><figcaption>$name</figcaption></figure>"
        }
        File(out, "index.html").writeText("""
            <!doctype html><html><head><meta charset="utf-8"><title>DirectVC screens</title>
            <style>
            body{margin:0;padding:16px;background:#1b1b1f;color:#e6e6ea;font:14px system-ui,sans-serif}
            h1{font-size:18px;margin:0 0 12px}
            main{display:grid;grid-template-columns:repeat(auto-fill,minmax(220px,1fr));gap:16px}
            figure{margin:0}img{width:100%;border-radius:12px;border:1px solid #3a3a40}
            figcaption{margin-top:6px;font-family:monospace;font-size:12px;color:#a0a0a8}
            </style></head><body><h1>DirectVC screens (${screens.size}) — rendered from code; video areas are black</h1>
            <main>
            $cards
            </main></body></html>
        """.trimIndent())
    }
}
