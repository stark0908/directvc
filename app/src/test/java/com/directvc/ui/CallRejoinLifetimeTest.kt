package com.directvc.ui

import android.Manifest
import android.app.Notification
import android.content.Intent
import android.os.PowerManager
import com.directvc.app.DirectVcApplication
import com.directvc.call.*
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.crypto.CryptoUtils
import com.directvc.net.ConnectionController
import com.directvc.net.MockWebSocket
import com.directvc.net.SignalingClient
import com.directvc.pairing.PairingRecord
import com.directvc.pairing.PeerKey
import com.directvc.session.TestWebRtcEngine
import okhttp3.Protocol
import okhttp3.Response
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class,
    shadows = [ShadowIdentitySigner::class])
class CallRejoinLifetimeTest {
    private class Rig {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        val graph = app.graph
        val peer = SoftwareIdentitySigner()
        val peerKey = PeerKey.of(peer.publicKeyDer)
        init {
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS)
            graph.storage.writePairingRecord(PairingRecord(peer.publicKeyDer, true, true, null))
            // Substitute only native media boundaries. Controllers, cleanup, handshake and services are real.
            graph.webRtcEngineFactory = { _, _, _, _ -> TestWebRtcEngine() }
            graph.javaClass.getDeclaredMethod("beginCallOwners").apply { isAccessible = true }.invoke(graph)
            graph.callController.dispatch(CallEvent.AttachLive("old", peerKey, 1))
            graph.mediaController.begin("old", true)
            graph.setupSessionRouter(peerKey)
            graph.webRtcEngine = object : IWebRtcEngine by TestWebRtcEngine() {
                override val isCipherVerified = true
            }
            graph.mediaController.attachEngine("old", graph.webRtcEngine)
            graph.setForeground(true)
        }
        fun command(action: String, id: String) = Intent(app, CallService::class.java).apply {
            this.action = action
            putExtra(CallService.EXTRA_CALL_ID, id)
        }
        fun deliverCommands(service: CallService) {
            while (true) {
                val intent = shadowOf(app).nextStartedService ?: return
                assertEquals(CallService::class.java.name, intent.component?.className)
                service.onStartCommand(intent, 0, 2)
            }
        }
    }

    @Test fun backgroundScreenShareRejoinSendsAcceptanceAndHelloOnRetainedSocket() {
        val rig = Rig()
        val sockets = mutableListOf<MockWebSocket>()
        lateinit var transport: SignalingClient
        rig.graph.signalingClient = ConnectionController({ listener ->
            SignalingClient("wss://example.test/ws", rig.graph.identitySigner, listener = listener,
                postRunner = { it.run() }).also { client ->
                transport = client
                client.webSocketFactory = { _, _ -> MockWebSocket().also(sockets::add) }
            }
        }, rig.graph)
        rig.graph.signalingClient!!.connect()
        val socket = sockets.single()
        transport.wsListener.onOpen(socket, Response.Builder().request(socket.request())
            .protocol(Protocol.HTTP_1_1).code(101).message("Switching Protocols").build())
        transport.wsListener.onMessage(socket, "{\"t\":\"auth_ok\"}")
        assertTrue(rig.graph.signalingClient!!.isAuthenticated)
        val share = rig.graph.mediaController.requestShare("old")!!
        assertTrue(rig.graph.mediaController.consent(share, true))
        rig.graph.mediaController.serviceResult(share, true) {}
        assertTrue(rig.graph.mediaController.state.sharing)
        val detach = rig.graph.foregroundUi.attach()
        detach(false)
        assertFalse(rig.graph.foreground)
        assertFalse(socket.isClosed)
        socket.sentMessages.clear()
        rig.graph.handleInvitation(InvitationProtocol.message(InvitationKind.REQUEST, PeerKey.of(rig.graph.identitySigner.publicKeyDer),
            "new", System.currentTimeMillis(), rig.peer), rig.peerKey)
        assertEquals(CallPhase.SETUP, rig.graph.callController.state.phase)
        val sentTypes = socket.sentMessages.map { JSONObject(it) }.filter { it.optString("t") == "relay" }
            .map { JSONObject(String(CryptoUtils.fromBase64Url(it.getString("data")), Charsets.UTF_8)) }
            .map { it.getString("t") }
        assertTrue("The waiting peer must receive acceptance: $sentTypes", "call_accepted" in sentTypes)
        assertTrue("The replacement handshake must send its hello: $sentTypes", "hello" in sentTypes)
        assertFalse(socket.isClosed)
        assertEquals(1, sockets.size)
    }

    @Test fun foregroundServiceStopsWhenRejoinEndsBeforeMediaConnects() {
        val rig = Rig()
        val service = Robolectric.buildService(CallService::class.java).create().get()
        service.onStartCommand(rig.command(CallService.ACTION_START_CALL, "old"), 0, 1)
        val lock = CallService::class.java.getDeclaredField("wakeLock").apply { isAccessible = true }
            .get(service) as PowerManager.WakeLock
        assertTrue(lock.isHeld)
        rig.graph.callController.dispatch(CallEvent.Incoming("new", rig.peerKey, 2))
        assertEquals(rig.graph.debugStatus.value, CallPhase.SETUP, rig.graph.callController.state.phase)
        rig.deliverCommands(service)
        rig.graph.callController.dispatch(CallEvent.Cancelled("new", rig.peerKey))
        assertEquals(CallPhase.ENDED, rig.graph.callController.state.phase)
        rig.deliverCommands(service)
        assertTrue("Failed rejoin must release the retained service", shadowOf(service).isStoppedBySelf)
        assertFalse(lock.isHeld)
        assertNull(rig.graph.webRtcEngine)
    }

    @Test fun rejoinTransfersServiceBeforeMediaAndRejectsOldCommands() {
        val rig = Rig()
        val service = Robolectric.buildService(CallService::class.java).create().get()
        service.onStartCommand(rig.command(CallService.ACTION_START_CALL, "old"), 0, 1)
        rig.graph.callController.dispatch(CallEvent.Incoming("new", rig.peerKey, 2))
        rig.deliverCommands(service)
        val scope = CallService::class.java.getDeclaredField("callScope").apply { isAccessible = true }
            .get(service) as ForegroundCallScope
        assertEquals("new", scope.attemptId)
        service.onStartCommand(rig.command(CallService.ACTION_START_CALL, "old"), 0, 3)
        service.onStartCommand(rig.command(CallService.ACTION_STOP_CALL, "old"), 0, 4)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals("new", scope.attemptId)
        rig.graph.callController.dispatch(CallEvent.Deadline("new", CallDeadline.HANDSHAKE))
        rig.deliverCommands(service)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun connectedCallNotificationShowsTimerFromCallStart() {
        val rig = Rig()
        val service = Robolectric.buildService(CallService::class.java).create().get()
        service.onStartCommand(rig.command(CallService.ACTION_START_CALL, "old"), 0, 1)
        val notification = shadowOf(service).lastForegroundNotification
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        val expected = System.currentTimeMillis() - rig.graph.callController.durationMs()
        assertTrue("Timer must start when the call connected", kotlin.math.abs(notification.`when` - expected) < 2_000L)
    }

    @Test fun rejoinKeepsTheNotificationTimerInStepWithTheInAppTimer() {
        val rig = Rig()
        val service = Robolectric.buildService(CallService::class.java).create().get()
        service.onStartCommand(rig.command(CallService.ACTION_START_CALL, "old"), 0, 1)
        val shown = shadowOf(service).lastForegroundNotification.`when`
        rig.graph.callController.dispatch(CallEvent.Incoming("new", rig.peerKey, 2))
        rig.deliverCommands(service)
        // A rejoin keeps the original start (CallController), so the in-app timer keeps counting.
        assertEquals(1L, rig.graph.callController.state.startedAtMs)
        val inApp = System.currentTimeMillis() - rig.graph.callController.durationMs()
        assertTrue("Notification and in-app timers must match", kotlin.math.abs(shown - inApp) < 2_000L)
    }
}
