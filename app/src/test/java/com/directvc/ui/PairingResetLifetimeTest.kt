package com.directvc.ui

import com.directvc.net.androidSignalingClient
import android.Manifest
import com.directvc.app.DirectVcApplication
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.net.ConnectionController
import com.directvc.net.MockWebSocket
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.pairing.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class, shadows = [ShadowIdentitySigner::class])
class PairingResetLifetimeTest {
    @Test fun credentialScreenBackgroundAfterFreshApprovalDoesNotInvalidateReset() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS)
        val graph = app.graph
        val address = "wss://example.test/ws"
        graph.storage.setServerUrl(address)
        val detach = graph.foregroundUi.attach()
        lateinit var pairingListener: SignalingListener
        val pairingSocket = MockWebSocket()
        // Keep the production graph/controller/manager wiring; replace only transport creation.
        val pairingFactory: (String, SignalingListener) -> SignalingClient = { url, listener ->
            pairingListener = listener
            androidSignalingClient(url, graph.identitySigner, "pair", listener, postRunner = { it() }).also {
                it.webSocketFactory = { _, _ -> pairingSocket }
            }
        }
        graph.pairingController.javaClass.getDeclaredField("clientFactory").apply { isAccessible = true }
            .set(graph.pairingController, pairingFactory)
        assertTrue(graph.pairingController.start("pair", address))
        pairingListener.onAuthOk()
        pairingListener.onPairReady()
        val peer = PairingManager(SoftwareIdentitySigner(), InMemoryAppStorage())
        val peerCommit = peer.startPairing()
        val peerReveal = peer.onPeerCommitmentReceived(graph.pairingManager.localCommitment)
        fun relay(json: JSONObject) = pairingListener.onRelayMessageReceived(
            CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8)))
        relay(JSONObject().put("t", "commit").put("c", CryptoUtils.toBase64Url(peerCommit)))
        relay(JSONObject().put("t", "reveal").put("key", CryptoUtils.toBase64Url(peerReveal.first))
            .put("nonce", CryptoUtils.toBase64Url(peerReveal.second)))
        graph.pairingController.dispatch(PairingEvent.Match("pair"))
        lateinit var callTransport: SignalingClient
        val callSocket = MockWebSocket()
        graph.signalingClient = ConnectionController({ listener ->
            androidSignalingClient(address, graph.identitySigner, listener = listener, postRunner = { it() }).also {
                callTransport = it
                it.webSocketFactory = { _, _ -> callSocket }
            }
        }, graph)
        pairingListener.onPairDone()
        assertTrue(pairingSocket.isClosed)
        assertEquals(PairingState.PAIRED, graph.pairingManager.state)
        callTransport.wsListener.onMessage(callSocket, "{\"t\":\"auth_ok\"}")
        assertFalse("Login alone does not approve", graph.storage.isServerApproved())
        assertTrue(graph.screen.value is UiState.Pairing.AwaitingApproval)
        val listed = CryptoUtils.toBase64Url(graph.storage.getPinnedPeerKey()!!)
        callTransport.wsListener.onMessage(callSocket, "{\"t\":\"peers\",\"rev\":1,\"peers\":[{\"key\":\"$listed\",\"state\":\"offline\"}]}")
        assertTrue(graph.storage.isServerApproved())
        assertTrue(graph.screen.value is UiState.Standby)
        assertTrue(graph.pairingConnectionController.beginReset())
        // Full-screen credential UI stops MainActivity; no process death or record change.
        detach(false)
        assertFalse(graph.foreground)
        assertTrue("The credential screen must not invalidate its own reset",
            graph.pairingConnectionController.completeReset(confirmed = true))
        assertEquals(PairingRecordStatus.UNPAIRED, graph.pairingManager.recordStatus())
        assertFalse(graph.identitySigner.hasKey())
    }
}
