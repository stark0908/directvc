package com.directvc.ui

import com.directvc.net.androidSignalingClient
import android.Manifest
import com.directvc.app.DirectVcApplication
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.net.ConnectionController
import com.directvc.net.MockWebSocket
import com.directvc.net.PeerPresence
import com.directvc.net.SignalingClient
import com.directvc.pairing.PeerBook
import com.directvc.pairing.PeerKey
import com.directvc.session.TestWebRtcEngine
import org.json.JSONObject
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Another phone, seen from the one under test. */
class OtherPhone(val name: String) {
    val signer = SoftwareIdentitySigner()
    val key = PeerKey.of(signer.publicKeyDer)
}

/** The real app graph with a fake server connection. Only the media engine and transport are replaced. */
class PhoneRig(vararg paired: OtherPhone, waiting: List<OtherPhone> = emptyList()) {
    val app = RuntimeEnvironment.getApplication() as DirectVcApplication
    val graph = app.graph
    val sockets = mutableListOf<MockWebSocket>()
    lateinit var client: SignalingClient
    private var rev = 0L

    init {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS)
        graph.storage.setServerUrl("wss://example.test/ws")
        graph.identitySigner.createKeyIfNeeded()
        val approved = paired.fold(PeerBook()) { book, it -> book.paired(it.key, null).renamed(it.key, it.name)!!.approved(it.key) }
        graph.storage.writePeerBook(waiting.fold(approved) { book, it -> book.paired(it.key, "12345678").renamed(it.key, it.name)!! })
        graph.webRtcEngineFactory = { _, _, _, _ -> TestWebRtcEngine() }
        graph.signalingClient = ConnectionController({ listener ->
            androidSignalingClient("wss://example.test/ws", graph.identitySigner, listener = listener, postRunner = { it() }).also {
                client = it
                it.webSocketFactory = { _, _ -> MockWebSocket().also(sockets::add) }
            }
        }, graph)
        graph.foregroundUi.attach()
    }

    val screen: UiState get() = graph.screen.value
    fun receive(json: JSONObject) = client.wsListener.onMessage(sockets.last(), json.put("v", 1).toString())

    /** Runs a whole pairing with [phone] up to the point where the server says it is done. */
    fun pair(phone: OtherPhone, finish: Boolean = true): MockWebSocket {
        lateinit var listener: com.directvc.net.SignalingListener
        val socket = MockWebSocket()
        val factory: (String, com.directvc.net.SignalingListener) -> SignalingClient = { url, it ->
            listener = it
            androidSignalingClient(url, graph.identitySigner, "pair", it, postRunner = { it() }).also { client ->
                client.webSocketFactory = { _, _ -> socket }
            }
        }
        graph.pairingController.javaClass.getDeclaredField("clientFactory").apply { isAccessible = true }
            .set(graph.pairingController, factory)
        graph.dispatchUiAction(UiAction.StartPairing)
        listener.onAuthOk()
        listener.onPairReady()
        val other = com.directvc.pairing.PairingManager(phone.signer, com.directvc.pairing.InMemoryAppStorage())
        val commit = other.startPairing()
        val reveal = other.onPeerCommitmentReceived(graph.pairingManager.localCommitment)
        fun relay(json: JSONObject) = listener.onRelayMessageReceived(CryptoUtils.toBase64Url(json.toString().toByteArray()))
        relay(JSONObject().put("t", "commit").put("c", CryptoUtils.toBase64Url(commit)))
        relay(JSONObject().put("t", "reveal").put("key", CryptoUtils.toBase64Url(reveal.first))
            .put("nonce", CryptoUtils.toBase64Url(reveal.second)))
        if (finish) {
            graph.pairingController.dispatch(com.directvc.pairing.PairingEvent.Match(graph.pairingController.state.attemptId!!))
            listener.onPairDone()
        }
        return socket
    }

    fun unpairs(): List<PeerKey> = sockets.last().sentMessages.map { JSONObject(it) }
        .filter { it.getString("t") == "unpair" }.map { PeerKey.of(CryptoUtils.fromBase64Url(it.getString("key"))) }

    fun login() {
        graph.startCallFlow()
        receive(JSONObject().put("t", "auth_ok"))
    }

    fun list(vararg states: Pair<OtherPhone, PeerPresence>) {
        val peers = org.json.JSONArray()
        for ((phone, state) in states) peers.put(JSONObject().put("key", phone.key.encoded).put("state", state.name.lowercase()))
        receive(JSONObject().put("t", "peers").put("rev", ++rev).put("peers", peers))
    }

    fun close(code: Int) = client.wsListener.onClosed(sockets.last(), code, "")

    /** Messages this phone sent to others through the server, oldest first. */
    fun relays(): List<Pair<PeerKey, JSONObject>> = sockets.last().sentMessages.map { JSONObject(it) }
        .filter { it.getString("t") == "relay" }
        .map { PeerKey.of(CryptoUtils.fromBase64Url(it.getString("to"))) to
            JSONObject(String(CryptoUtils.fromBase64Url(it.getString("data")), Charsets.UTF_8)) }

    fun statuses(): List<Boolean> = sockets.last().sentMessages.map { JSONObject(it) }
        .filter { it.getString("t") == "status" }.map { it.getBoolean("busy") }
}
