package com.directvc.ui

import android.Manifest
import android.content.Intent
import android.os.PowerManager
import com.directvc.app.DirectVcApplication
import com.directvc.call.*
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.pairing.PairingRecord
import com.directvc.session.TestWebRtcEngine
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
        init {
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS)
            graph.storage.writePairingRecord(PairingRecord(peer.publicKeyDer, true, true, null))
            // Substitute only native media boundaries. Controllers, cleanup, handshake and services are real.
            graph.webRtcEngineFactory = { _, _, _, _ -> TestWebRtcEngine() }
            graph.javaClass.getDeclaredMethod("beginCallOwners").apply { isAccessible = true }.invoke(graph)
            graph.callController.dispatch(CallEvent.AttachLive("old", 1))
            graph.mediaController.begin("old", true)
            graph.setupSessionRouter(peer.publicKeyDer)
            graph.webRtcEngine = TestWebRtcEngine()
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

    @Test fun foregroundServiceStopsWhenRejoinEndsBeforeMediaConnects() {
        val rig = Rig()
        val service = Robolectric.buildService(CallService::class.java).create().get()
        service.onStartCommand(rig.command(CallService.ACTION_START_CALL, "old"), 0, 1)
        val lock = CallService::class.java.getDeclaredField("wakeLock").apply { isAccessible = true }
            .get(service) as PowerManager.WakeLock
        assertTrue(lock.isHeld)
        rig.graph.callController.dispatch(CallEvent.Incoming("new", 2))
        assertEquals(rig.graph.debugStatus.value, CallPhase.SETUP, rig.graph.callController.state.phase)
        rig.deliverCommands(service)
        rig.graph.callController.dispatch(CallEvent.Cancelled("new"))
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
        rig.graph.callController.dispatch(CallEvent.Incoming("new", 2))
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
}
