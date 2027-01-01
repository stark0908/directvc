package com.directvc.ui

import com.directvc.session.RouterState
import com.directvc.call.DataPipe
import android.Manifest
import android.app.PictureInPictureParams
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import com.directvc.MainActivity
import com.directvc.R
import com.directvc.app.DirectVcApplication
import com.directvc.app.UiLocalState
import com.directvc.call.*
import com.directvc.crypto.AndroidKeystoreIdentitySigner
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.media.QualityRung
import com.directvc.media.VideoQualityMode
import com.directvc.session.TestDataPipe
import com.directvc.session.TestWebRtcEngine
import com.directvc.ui.screens.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.time.Duration
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport
import org.webrtc.VideoSink

private val OTHER = com.directvc.pairing.PeerKey.of(SoftwareIdentitySigner().publicKeyDer)

/** Only the hardware keystore is substituted; lifecycle callbacks and media/status code are real. */
@Implements(AndroidKeystoreIdentitySigner::class, isInAndroidSdk = false)
class ShadowIdentitySigner {
    private val signer = SoftwareIdentitySigner()
    @Implementation fun createKeyIfNeeded() = signer.createKeyIfNeeded()
    @Implementation fun getPublicKeyDer() = signer.publicKeyDer
    @Implementation fun sign(bytes: ByteArray) = signer.sign(bytes)
    @Implementation fun hasKey() = signer.hasKey()
    @Implementation fun deleteKey() = signer.deleteKey()
}

/** Bootstrap the Android activity without native EGL initialization or starting a network workflow. */
@Implements(MainActivity::class, isInAndroidSdk = false)
class ShadowMediaActivity : org.robolectric.shadows.ShadowActivity() {
    @RealObject private lateinit var activity: MainActivity
    var pipAllowed = true
    var movedToBack = false

    @Implementation fun onCreate(bundle: Bundle?) {
        MethodHandles.privateLookupIn(MainActivity::class.java, MethodHandles.lookup())
            .findSpecial(AppCompatActivity::class.java, "onCreate",
                MethodType.methodType(Void.TYPE, Bundle::class.java), MainActivity::class.java)
            .invokeWithArguments(activity, bundle)
    }

    @Implementation override fun enterPictureInPictureMode(params: PictureInPictureParams): Boolean =
        pipAllowed && super.enterPictureInPictureMode(params)

    @Implementation override fun moveTaskToBack(nonRoot: Boolean): Boolean {
        movedToBack = true
        return super.moveTaskToBack(nonRoot)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class,
    shadows = [ShadowIdentitySigner::class, ShadowMediaActivity::class])
class MainActivityMediaTest {
    @Test fun backDuringACallMovesTheTaskOnlyWhenPipIsRefused() {
        for (sharing in listOf(false, true)) {
            val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
            val shadow = Shadow.extract<ShadowMediaActivity>(activity)
            MainActivity::class.java.getDeclaredField("currentUiState").apply { isAccessible = true }
                .set(activity, UiState.InCall(isScreenSharing = sharing))
            MainActivity::class.java.getDeclaredMethod("setupBackPressAndPip").apply { isAccessible = true }.invoke(activity)
            (activity.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_START)

            shadow.pipAllowed = false
            MainActivity::class.java.getDeclaredMethod("onUserLeaveHint").apply { isAccessible = true }.invoke(activity)
            assertFalse(shadow.movedToBack)
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(shadow.movedToBack)
            assertFalse(activity.isInPictureInPictureMode)

            shadow.movedToBack = false
            shadow.pipAllowed = true
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(activity.isInPictureInPictureMode)
            assertFalse(shadow.movedToBack)
        }
    }

    @Test fun liveStatsNeedTenSecondsOfFreshEstimatesAndIgnoreLateOrDuplicateCallbacks() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        val graph = app.graph
        graph.storage.setVideoQualityMode(VideoQualityMode.HD)
        graph.beginCallOwners()
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        graph.setupSessionRouter(OTHER)
        val attempt = graph.callCallbacks.begin("call")
        val token = graph.callCallbacks.newEngine(attempt)
        graph.engineCallbackToken = token
        val worker = shadowOf(graph.statsHandler.looper)
        worker.pause()
        val pending = ArrayDeque<(RTCStatsReport) -> Unit>()
        val rungs = mutableListOf<QualityRung>()
        val engine = object : IWebRtcEngine by TestWebRtcEngine() {
            override val isCipherVerified = true
            override fun pollStatsReport(callback: (RTCStatsReport) -> Unit) { pending.addLast(callback) }
            override fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int?) {
                rungs += rung
            }
        }
        graph.webRtcEngine = engine
        graph.mediaController.attachEngine("call", engine)
        graph.mediaController.focus("call", true)
        graph.callStateMachine.listener = null
        graph.callStateMachine.transitionTo(CallState.CONNECTED)
        graph.startStatsLogging()
        val looper = shadowOf(Looper.getMainLooper())
        fun report(frames: Long, qpSum: Long = frames * 30) = RTCStatsReport(0, mapOf(
            "transport" to RTCStats(0, "transport", "transport", mapOf("selectedCandidatePairId" to "pair")),
            "pair" to RTCStats(0, "candidate-pair", "pair", mapOf("availableOutgoingBitrate" to 400_000)),
            "video" to RTCStats(0, "outbound-rtp", "video", mapOf("kind" to "video", "framesEncoded" to frames, "qpSum" to qpSum)),
            "peerAudio" to RTCStats(0, "inbound-rtp", "peerAudio", mapOf("kind" to "audio", "packetsReceived" to frames)),
            "peerVideo" to RTCStats(0, "inbound-rtp", "peerVideo",
                mapOf("kind" to "video", "packetsReceived" to frames, "framesDecoded" to frames))
        ))

        fun nextCallback(): (RTCStatsReport) -> Unit {
            looper.idleFor(Duration.ofSeconds(1))
            return pending.removeFirst()
        }

        fun flushStats() {
            worker.idle()
            looper.idle()
        }

        try {
            val first = nextCallback()
            first(report(30))
            first(report(30, 3_000))
            flushStats()
            assertEquals(listOf(QualityRung.P720_30), rungs)
            val missed = nextCallback()
            val next = nextCallback()
            missed(report(60, 2_600))
            flushStats()
            assertEquals(1, rungs.size)
            next(report(90))
            flushStats()
            assertEquals(-1.0, CallDiagnosticsCollector.latestSnapshot.avgQp, 0.0)
            nextCallback()(report(120))
            flushStats()
            assertEquals(30.0, CallDiagnosticsCollector.latestSnapshot.avgQp, 0.0)
            assertEquals(QualityRung.P720_30, rungs.last())
            repeat(8) { index ->
                val frames = 150L + index * 30L
                nextCallback()(report(frames, 3_600L + (frames - 120L) * 40L))
                flushStats()
                assertEquals(QualityRung.P720_30, rungs.last())
            }
            assertEquals(40.0, CallDiagnosticsCollector.latestSnapshot.avgQp, 0.0)
            nextCallback()(report(390, 14_400))
            flushStats()
            assertEquals(QualityRung.P360_30, rungs.last())

            val afterReplacement = nextCallback()
            graph.engineCallbackToken = graph.callCallbacks.newEngine(attempt)
            val count = rungs.size
            val published = CallDiagnosticsCollector.latestSnapshot
            afterReplacement(report(180))
            flushStats()
            assertEquals(count, rungs.size)
            assertSame(published, CallDiagnosticsCollector.latestSnapshot)
        } finally {
            graph.stopStatsLogging()
        }
    }

    @Test fun aCallLeavesRecoveryOnceSoundArrivesAgain() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val graph = app.graph
        graph.beginCallOwners()
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        graph.setupSessionRouter(OTHER)
        graph.engineCallbackToken = graph.callCallbacks.newEngine(graph.callCallbacks.begin("call"))
        var packets = 100L
        graph.webRtcEngine = object : IWebRtcEngine by TestWebRtcEngine() {
            override val isCipherVerified = true
            override fun pollStatsReport(callback: (RTCStatsReport) -> Unit) = callback(RTCStatsReport(0, mapOf(
                "sound" to RTCStats(0, "inbound-rtp", "sound", mapOf("kind" to "audio", "packetsReceived" to packets))
            )))
        }
        val router = graph.sessionRouter!!
        router.javaClass.getDeclaredField("state").apply { isAccessible = true }.set(router, RouterState.ACTIVE)
        val looper = shadowOf(Looper.getMainLooper())
        val worker = shadowOf(graph.statsHandler.looper)
        fun second(received: Long) {
            packets += received
            looper.idleFor(Duration.ofSeconds(1))
            worker.idle()
            looper.idle()
        }
        try {
            graph.callStateMachine.transitionTo(CallState.CONNECTED)
            graph.callStateMachine.transitionTo(CallState.RECONNECTING)
            looper.idle()
            repeat(3) { second(0) }
            second(50)
            second(0)
            second(50)
            assertEquals(CallState.RECONNECTING, graph.callStateMachine.currentState)
            second(50)
            assertEquals(CallState.CONNECTED, graph.callStateMachine.currentState)
        } finally {
            graph.stopStatsLogging()
        }
    }

    @Test fun settingsOffersAllThreeModesAndAReceivedPreferenceReachesTheEngine() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val graph = app.graph
        graph.beginCallOwners()
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        graph.setupSessionRouter(OTHER)
        val outputs = mutableListOf<Pair<VideoQualityMode, QualityRung>>()
        graph.webRtcEngine = object : IWebRtcEngine by TestWebRtcEngine() {
            override fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int?) {
                outputs += mode to rung
            }
        }
        val channel = TestDataPipe(isOpen = true)
        graph.dataChannelController.channel = channel
        shadowOf(Looper.getMainLooper()).idle()
        channel.sentJsons.clear()
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_DirectVC)
        activity.setContentView(R.layout.activity_main)
        val views = ScreenViews(activity.findViewById(R.id.root_container))
        val local = MainActivity::class.java.getDeclaredField("local").apply { isAccessible = true }.get(activity) as UiLocalState
        val chrome = CallChromeRenderer(views, local, Handler(Looper.getMainLooper())) {}
        MainActivity::class.java.getDeclaredField("views").apply { isAccessible = true }.set(activity, views)
        MainActivity::class.java.getDeclaredField("chrome").apply { isAccessible = true }.set(activity, chrome)
        MainActivity::class.java.getDeclaredMethod("bindViews").apply { isAccessible = true }.invoke(activity)

        views.rowSheetVideoQuality.performClick()
        assertEquals(View.VISIBLE, views.drawerSheetVideoQuality.visibility)
        val options = listOf(views.btnBoxQualitySd, views.btnBoxQualityHd, views.btnBoxQualityFhd)
        for ((mode, button) in VideoQualityMode.entries.zip(options)) {
            assertTrue(button.performClick())
            assertEquals(mode, graph.storage.getVideoQualityMode())
            assertEquals(mode.name, views.tvSheetQualityCurrent.text.toString())
            assertEquals(listOf(button), options.filter { it.isSelected })
        }
        assertEquals(listOf("540p", "720p", "1080p"), channel.sentJsons.filter { it.optString("t") == "quality_pref" }
            .map { it.getString("pref") })
        assertEquals(VideoQualityMode.HD, outputs.last().first)
        channel.deliver(JSONObject().put("t", "quality_pref").put("pref", "540p").put("call_id", "call"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VideoQualityMode.SD to QualityRung.P540_30, outputs.last())
        assertEquals(VideoQualityMode.FHD, graph.storage.getVideoQualityMode())
        channel.deliver(JSONObject().put("t", "quality_pref").put("pref", "1080p").put("call_id", "call"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VideoQualityMode.FHD to QualityRung.P1080_30, outputs.last())
        chrome.detach()
    }

    @Test fun cameraToggleAndCameraLossRestorePeerToVisibleSurface() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val graph = app.graph
        graph.beginCallOwners()
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        graph.mediaController.begin("call", true)
        var localSink: VideoSink? = null
        var peerSink: VideoSink? = null
        graph.webRtcEngine = object : IWebRtcEngine by TestWebRtcEngine() {
            override val isCipherVerified = true
            override fun attachLocalSink(sink: VideoSink) { localSink = sink }
            override fun attachRemoteSink(sink: VideoSink) { peerSink = sink }
            override fun detachSinks() { localSink = null; peerSink = null }
        }
        graph.mediaController.attachEngine("call", graph.webRtcEngine)
        graph.mediaController.focus("call", true)
        graph.setUiState(UiState.InCall())
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_DirectVC)
        activity.setContentView(R.layout.activity_main)
        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun invoke(name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
        val views = ScreenViews(activity.findViewById(R.id.root_container))
        val local = field("local").get(activity) as UiLocalState
        val chrome = CallChromeRenderer(views, local, Handler(Looper.getMainLooper())) {}
        field("views").set(activity, views)
        field("chrome").set(activity, chrome)
        field("screenRenderer").set(activity, ScreenRenderer(views, local, chrome) {})
        field("stopObservingGraph").set(activity, {})
        invoke("bindViews")
        val render = MainActivity::class.java.getDeclaredMethod("setUiState", UiState::class.java).apply { isAccessible = true }
        val detach = graph.screen.observe { render.invoke(activity, it) }
        fun assertPeerRestoredAfter(turnCameraOff: () -> Unit) {
            views.localPreview.performClick()
            assertTrue(local.isLocalVideoExpanded)
            assertSame(views.remoteVideoView, localSink)
            assertSame(views.localVideoView, peerSink)
            turnCameraOff()
            assertTrue(graph.mediaController.state.cameraOff)
            assertFalse("Camera off must restore remote focus", local.isLocalVideoExpanded)
            assertSame(views.remoteVideoView, peerSink)
            assertSame(views.localVideoView, localSink)
            assertEquals(View.VISIBLE, views.remoteVideoView.visibility)
            assertEquals(View.GONE, views.localPreview.visibility)
        }
        assertPeerRestoredAfter { views.btnCameraToggle.performClick() }
        views.btnCameraToggle.performClick()
        assertFalse(graph.mediaController.state.cameraOff)
        assertPeerRestoredAfter(graph::onCameraLost)
        detach()
        chrome.detach()
    }

    @Test fun screenLockThenResumePublishesUnpausedVideoToPeer() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val graph = app.graph
        // Seed an established call without creating native WebRTC resources.
        graph.beginCallOwners()
        graph.mediaController.begin("call", true)
        graph.mediaController.attachEngine("call", object : IWebRtcEngine by TestWebRtcEngine() {
            override val isCipherVerified = true
        })
        graph.mediaController.focus("call", true)
        // Lifecycle code obtains the call ID from the real controller.
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        MainActivity::class.java.getDeclaredField("currentUiState").apply { isAccessible = true }
            .set(activity, UiState.InCall())
        val messages = mutableListOf<JSONObject>()
        graph.dataChannelController.channel = object : DataPipe {
            override val isOpen = true
            override fun send(data: ByteArray): Boolean = messages.add(JSONObject(String(data, Charsets.UTF_8)))
            override fun listen(onState: () -> Unit, onMessage: (ByteArray) -> Unit) {}
            override fun stopListening() {}
            override fun close() {}
        }
        messages.clear()
        fun lifecycle(name: String) {
            MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
        }
        lifecycle("onPause")
        assertFalse(graph.mediaController.state.cameraEnabled)
        assertTrue(messages.last { it.getString("t") == "video_paused" }.getBoolean("on"))
        lifecycle("onResume")
        assertTrue(graph.mediaController.state.cameraEnabled)
        assertFalse("Unlock must clear the peer's paused overlay",
            messages.last { it.getString("t") == "video_paused" }.getBoolean("on"))
    }

    @Test fun homeWhileProjectionStartsDoesNotSendCameraPausedAndActiveSharingCanEnterPip() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        val graph = app.graph
        graph.beginCallOwners()
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        val media = graph.mediaController
        media.begin("call", true)
        media.attachEngine("call", object : IWebRtcEngine by TestWebRtcEngine() {
            override val isCipherVerified = true
        })
        media.focus("call", true)
        val request = requireNotNull(media.requestShare("call"))
        assertTrue(media.consent(request, true))
        val channel = TestDataPipe(isOpen = true)
        graph.dataChannelController.channel = channel

        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        val currentState = MainActivity::class.java.getDeclaredField("currentUiState").apply { isAccessible = true }
        fun lifecycle(name: String) {
            MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
        }
        currentState.set(activity, media.state.applyTo(UiState.InCall()))
        // Android can pause the Activity before dispatching the PiP mode change.
        lifecycle("onPause")
        assertFalse(channel.sentJsons.any { it.getString("t") == "video_paused" && it.getBoolean("on") })
        assertTrue((currentState.get(activity) as UiState.InCall).isScreenSharing)
        graph.toggleCamera()
        assertTrue(media.state.cameraOff)
        media.serviceResult(request, true) {}
        assertTrue(channel.sentJsons.last { it.getString("t") == "camera" }.getBoolean("on"))
        currentState.set(activity, media.state.applyTo(UiState.InCall()))
        lifecycle("onUserLeaveHint")
        assertTrue(activity.isInPictureInPictureMode)
        assertTrue(media.state.sharing)
        media.projectionStopped(request)
        assertFalse(channel.sentJsons.last { it.getString("t") == "camera" }.getBoolean("on"))
    }

    @Test fun proximitySensorHeldOnlyWhileEveryVideoIsOff() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        shadowOf(app.getSystemService(android.os.PowerManager::class.java))
            .setIsWakeLockLevelSupported(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, true)
        val graph = app.graph
        graph.beginCallOwners()
        graph.callController.dispatch(CallEvent.AttachLive("call", OTHER, 1))
        graph.mediaController.begin("call", true)
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_DirectVC)
        activity.setContentView(R.layout.activity_main)
        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        val views = ScreenViews(activity.findViewById(R.id.root_container))
        val local = field("local").get(activity) as UiLocalState
        val chrome = CallChromeRenderer(views, local, Handler(Looper.getMainLooper())) {}
        field("views").set(activity, views)
        field("chrome").set(activity, chrome)
        field("screenRenderer").set(activity, ScreenRenderer(views, local, chrome) {})
        val render = MainActivity::class.java.getDeclaredMethod("setUiState", UiState::class.java).apply { isAccessible = true }
        val sync = MainActivity::class.java.getDeclaredMethod("syncProximitySensor").apply { isAccessible = true }
        val lock = com.directvc.call.AudioRouter::class.java.getDeclaredField("proximityWakeLock").apply { isAccessible = true }
        fun held() = (lock.get(graph.audioRouter) as android.os.PowerManager.WakeLock?)?.isHeld == true
        fun media(change: () -> Unit) { change(); sync.invoke(activity) }

        render.invoke(activity, UiState.InCall())
        assertFalse("Both cameras on", held())
        media { graph.mediaController.camera("call", true) }
        assertFalse("Peer camera still on", held())
        media { graph.mediaController.peer("call", PeerMediaFacts(cameraOn = false)) }
        assertTrue("Every video off", held())
        media { graph.mediaController.camera("call", false) }
        assertFalse("Local camera back on", held())
        media { graph.mediaController.camera("call", true) }
        assertTrue(held())
        media { graph.mediaController.peer("call", PeerMediaFacts(cameraOn = true)) }
        assertFalse("Peer camera back on", held())
        media { graph.mediaController.peer("call", PeerMediaFacts(cameraOn = false)) }
        assertTrue(held())
        render.invoke(activity, UiState.CallEnded(attemptId = "call"))
        assertFalse("Released when the call screen closes", held())
        assertFalse("Screen share is video", UiState.InCall(isCameraOff = true, isRemoteCameraOff = true,
            isScreenSharing = true).usesProximitySensor)
        chrome.detach()
    }
}
