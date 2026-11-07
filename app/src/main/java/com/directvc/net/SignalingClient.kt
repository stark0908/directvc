package com.directvc.net

import android.os.Handler
import android.os.Looper
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

interface SignalingListener {
    fun onConnectedToServer()
    fun onServerUnreachable(error: String)
    fun onAuthOk()
    fun onAuthFailed(code: Int, reason: String)
    fun onPeerPresent()
    fun onPeerLeft()
    fun onPairReady()
    fun onPairDone()
    fun onPairFailed(reason: String)
    fun onRelayMessageReceived(dataBase64: String)
}

class SignalingClient(
    val serverUrl: String,
    val identitySigner: IdentitySigner,
    val mode: String = "call", // "call" or "pair"
    val listener: SignalingListener,
    val handler: Handler = Handler(Looper.getMainLooper())
) {

    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var isClosed = false
    private var retryCount = 0
    private var retryRunnable: Runnable? = null

    var isAuthenticated: Boolean = false
        private set

    // Section 7.3: retry automatically after 1, 2, 4, 8, then every 10 seconds
    private val retryIntervalsMs = longArrayOf(1000L, 2000L, 4000L, 8000L, 10000L)

    private val wsListener = object : WebSocketListener() {
        override fun onOpen(ws: WebSocket, response: Response) {
            retryCount = 0
            handler.post { listener.onConnectedToServer() }
        }

        override fun onMessage(ws: WebSocket, text: String) {
            handleServerMessage(ws, text)
        }

        override fun onClosing(ws: WebSocket, code: Int, reason: String) {
            ws.close(code, reason)
        }

        override fun onClosed(ws: WebSocket, code: Int, reason: String) {
            handleConnectionClosed(code, reason)
        }

        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
            handleConnectionFailed(t.message ?: "Unknown socket error")
        }
    }

    fun connect() {
        isClosed = false
        val request = Request.Builder().url(serverUrl).build()
        webSocket = httpClient.newWebSocket(request, wsListener)
    }

    fun disconnect() {
        isClosed = true
        isAuthenticated = false
        cancelRetry()
        webSocket?.close(1000, "Normal disconnect")
        webSocket = null
    }

    fun clearDeadSocket() {
        isAuthenticated = false
        webSocket?.cancel()
        webSocket = null
    }

    fun sendRelay(dataBase64: String) {
        val json = JSONObject().apply {
            put("v", 1)
            put("t", "relay")
            put("data", dataBase64)
        }
        webSocket?.send(json.toString())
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
                        put("key", CryptoUtils.toBase64Url(identitySigner.publicKeyDer))
                        put("sig", CryptoUtils.toBase64Url(sig))
                    }
                    ws.send(authJson.toString())
                }
                "auth_ok" -> {
                    isAuthenticated = true
                    handler.post { listener.onAuthOk() }
                }
                "peer_present" -> handler.post { listener.onPeerPresent() }
                "peer_left" -> handler.post { listener.onPeerLeft() }
                "pair_ready" -> handler.post { listener.onPairReady() }
                "pair_done" -> handler.post { listener.onPairDone() }
                "pair_failed" -> {
                    val reason = json.optString("reason", "unknown")
                    handler.post { listener.onPairFailed(reason) }
                }
                "relay" -> {
                    val data = json.getString("data")
                    handler.post { listener.onRelayMessageReceived(data) }
                }
            }
        } catch (_: Exception) {
            // Drop invalid messages
        }
    }

    private fun handleConnectionClosed(code: Int, reason: String) {
        isAuthenticated = false
        if (code == 4401 || code == 4403 || code == 4409) {
            handler.post { listener.onAuthFailed(code, reason) }
            return
        }
        if (!isClosed) {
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
        handler.post { listener.onServerUnreachable(error) }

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
}
