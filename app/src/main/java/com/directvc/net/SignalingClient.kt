package com.directvc.net

import android.os.Handler
import android.os.Looper
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import com.directvc.pairing.PeerKey
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** What the server says about one paired phone. */
enum class PeerPresence { OFFLINE, READY, BUSY }

interface SignalingListener {
    fun onConnectedToServer()
    fun onServerUnreachable(error: String)
    fun onAuthOk()
    fun onAuthFailed(code: Int, reason: String)
    fun onConnectionReplaced() {}
    /** Always the full list of phones the server pairs with this one. */
    fun onPeers(rev: Long, peers: Map<PeerKey, PeerPresence>) {}
    fun onPairReady()
    fun onPairDone()
    fun onPairFailed(reason: String)
    /** [from] is only the server's routing hint; it proves nothing about the sender. */
    fun onRelayMessageReceived(dataBase64: String, from: PeerKey? = null)
    fun onInvalidServerAddress(error: String) {}
}

class SignalingClient(
    val serverUrl: String,
    val identitySigner: IdentitySigner,
    val mode: String = "call", // "call" or "pair"
    val listener: SignalingListener,
    val handler: Handler = Handler(Looper.getMainLooper()),
    var postRunner: ((Runnable) -> Unit) = { handler.post(it) }
) {

    @Volatile private var connectionGeneration = 0L

    private fun postToListener(block: () -> Unit) {
        val generation = connectionGeneration
        postRunner(Runnable { if (generation == connectionGeneration) block() })
    }

    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    enum class SocketState {
        DISCONNECTED,
        CONNECTING,
        OPEN
    }

    var socketState: SocketState = SocketState.DISCONNECTED
        private set

    var webSocketFactory: ((Request, WebSocketListener) -> WebSocket)? = null

    private var webSocket: WebSocket? = null
    private var isClosed = false
    private var retryCount = 0
    private var retryRunnable: Runnable? = null

    @Volatile var isAuthenticated: Boolean = false
        private set

    /** Whether this phone is on a call; included in login so a reconnect never shows "ready". */
    @Volatile var busy = false

    // Section 7.3: retry automatically after 1, 2, 4, 8, then every 10 seconds
    private val retryIntervalsMs = longArrayOf(1000L, 2000L, 4000L, 8000L, 10000L)

    internal val wsListener = object : WebSocketListener() {
        override fun onOpen(ws: WebSocket, response: Response) {
            if (ws != webSocket) return
            com.directvc.log.DeviceLog.logSignaling("OPEN")
            socketState = SocketState.OPEN
            retryCount = 0
            postToListener { listener.onConnectedToServer() }
        }

        override fun onMessage(ws: WebSocket, text: String) {
            if (ws != webSocket) return
            handleServerMessage(ws, text)
        }

        override fun onClosing(ws: WebSocket, code: Int, reason: String) {
            ws.close(code, reason)
        }

        override fun onClosed(ws: WebSocket, code: Int, reason: String) {
            val wasCurrentSocket = (ws == webSocket)
            if (wasCurrentSocket) {
                socketState = SocketState.DISCONNECTED
                webSocket = null
            }
            handleConnectionClosed(code, reason, wasCurrentSocket)
        }

        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
            val wasCurrentSocket = (ws == webSocket)
            com.directvc.log.DeviceLog.logError("SignalingClient", t.javaClass.simpleName)
            if (wasCurrentSocket) {
                socketState = SocketState.DISCONNECTED
                webSocket = null
                handleConnectionFailed(t.message ?: "Unknown socket error")
            }
        }
    }

    fun connect() {
        if (socketState == SocketState.CONNECTING || socketState == SocketState.OPEN) {
            return
        }
        connectionGeneration++
        isClosed = false
        cancelRetry()
        if (!ServerAddress.isValid(serverUrl)) {
            socketState = SocketState.DISCONNECTED
            postToListener { listener.onInvalidServerAddress("It should start with wss:// and can be changed in Settings.") }
            return
        }
        socketState = SocketState.CONNECTING
        try {
            val request = Request.Builder().url(serverUrl).build()
            webSocket = webSocketFactory?.invoke(request, wsListener) ?: httpClient.newWebSocket(request, wsListener)
        } catch (t: Throwable) {
            socketState = SocketState.DISCONNECTED
            postToListener { listener.onInvalidServerAddress("This address couldn’t be opened. Check it in Settings.") }
        }
    }

    fun disconnect() {
        connectionGeneration++
        isClosed = true
        isAuthenticated = false
        socketState = SocketState.DISCONNECTED
        cancelRetry()
        webSocket?.close(1000, "Normal disconnect")
        webSocket = null
    }

    fun clearDeadSocket() {
        connectionGeneration++
        isAuthenticated = false
        socketState = SocketState.DISCONNECTED
        cancelRetry()
        webSocket?.cancel()
        webSocket = null
    }

    /** [to] names the receiving phone; the pairing room has only one other phone. */
    fun sendRelay(dataBase64: String, to: PeerKey? = null) {
        val json = JSONObject().apply {
            put("v", 1)
            put("t", "relay")
            to?.let { put("to", it.encoded) }
            put("data", dataBase64)
        }
        webSocket?.send(json.toString())
    }

    fun sendStatus() {
        webSocket?.send(JSONObject().put("v", 1).put("t", "status").put("busy", busy).toString())
    }

    /** Ends this phone's pair with [key] on the server, approved or not. Safe to repeat. */
    fun sendUnpair(key: PeerKey) {
        webSocket?.send(JSONObject().put("v", 1).put("t", "unpair").put("key", key.encoded).toString())
    }

    fun sendPairConfirm(keys: List<String>, nonces: List<String>, sig: String) {
        val json = JSONObject().apply {
            put("v", 1)
            put("t", "pair_confirm")
            put("keys", org.json.JSONArray(keys))
            put("nonces", org.json.JSONArray(nonces))
            put("sig", sig)
        }
        webSocket?.send(json.toString())
    }

    private fun handleServerMessage(ws: WebSocket, text: String) {
        try {
            val json = JSONObject(text)
            when (json.optString("t")) {
                "challenge" -> {
                    val nonceB64 = json.getString("nonce")
                    val nonce = CryptoUtils.fromBase64Url(nonceB64)
                    val authData = CryptoUtils.computeDaemonAuthBytes(nonce)
                    val sig = identitySigner.sign(authData)

                    val authJson = JSONObject().apply {
                        put("v", 1)
                        put("t", "auth")
                        put("mode", mode)
                        put("proto", PROTOCOL)
                        if (mode == "call") put("busy", busy)
                        put("key", CryptoUtils.toBase64Url(identitySigner.publicKeyDer))
                        put("sig", CryptoUtils.toBase64Url(sig))
                    }
                    ws.send(authJson.toString())
                }
                "auth_ok" -> {
                    isAuthenticated = true
                    com.directvc.log.DeviceLog.logSignaling("AUTH_OK")
                    postToListener { listener.onAuthOk() }
                }
                "peers" -> {
                    val rev = json.getLong("rev")
                    val list = json.getJSONArray("peers")
                    val peers = (0 until list.length()).map { list.getJSONObject(it) }.associate {
                        PeerKey.of(CryptoUtils.fromBase64Url(it.getString("key"))) to when (it.optString("state")) {
                            "ready" -> PeerPresence.READY
                            "busy" -> PeerPresence.BUSY
                            else -> PeerPresence.OFFLINE
                        }
                    }
                    com.directvc.log.DeviceLog.logSignaling("PEERS")
                    postToListener { listener.onPeers(rev, peers) }
                }
                "pair_ready" -> postToListener { listener.onPairReady() }
                "pair_done" -> postToListener { listener.onPairDone() }
                "pair_failed" -> {
                    val reason = json.optString("reason", "unknown")
                    postToListener { listener.onPairFailed(reason) }
                }
                "relay" -> {
                    val data = json.getString("data")
                    val from = json.optString("from").takeIf { it.isNotEmpty() }?.let { PeerKey.of(CryptoUtils.fromBase64Url(it)) }
                    postToListener { listener.onRelayMessageReceived(data, from) }
                }
            }
        } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("SignalingClient", e.javaClass.simpleName)
            // Drop invalid messages
        }
    }

    private fun handleConnectionClosed(code: Int, reason: String, wasCurrentSocket: Boolean) {
        com.directvc.log.DeviceLog.logSignaling("CLOSED_CODE_$code")
        if (wasCurrentSocket) {
            isAuthenticated = false
        }
        if (!wasCurrentSocket) return
        if (code == 4401 || code == 4403) {
            postToListener { listener.onAuthFailed(code, reason) }
            return
        }
        if (code == 4409) {
            // A 4409 close must not show the auth error when this phone replaced its
            // own connection, and must never show "Pair Again".
            if (!wasCurrentSocket) {
                return
            }
            postToListener { listener.onConnectionReplaced() }
            return
        }
        if (!isClosed && wasCurrentSocket) {
            scheduleRetry("Socket closed ($code: $reason)")
        }
    }

    private fun handleConnectionFailed(error: String) {
        isAuthenticated = false
        if (!isClosed) {
            scheduleRetry(error)
        }
    }

    private fun scheduleRetry(error: String) {
        postToListener { listener.onServerUnreachable(error) }

        val delayMs = if (retryCount < retryIntervalsMs.size) {
            retryIntervalsMs[retryCount]
        } else {
            10000L
        }
        retryCount++

        cancelRetry()
        val runnable = Runnable {
            if (!isClosed) {
                connect()
            }
        }
        retryRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun cancelRetry() {
        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null
    }

    private companion object {
        /** Tells the server that this app understands several paired phones. */
        const val PROTOCOL = 2
    }
}
