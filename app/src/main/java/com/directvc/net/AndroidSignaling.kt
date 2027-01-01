package com.directvc.net

import android.os.Handler
import android.os.Looper
import com.directvc.crypto.IdentitySigner
import com.directvc.session.DefaultSessionScheduler
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** A [SignalingClient] on OkHttp and the main thread. */
fun androidSignalingClient(
    serverUrl: String,
    identitySigner: IdentitySigner,
    mode: String = "call",
    listener: SignalingListener,
    handler: Handler = Handler(Looper.getMainLooper()),
    postRunner: (() -> Unit) -> Unit = { handler.post(it) }
): SignalingClient {
    val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    return SignalingClient(serverUrl, identitySigner, mode, listener, { url, events -> OkHttpSocket(client, url, events) },
        DefaultSessionScheduler(handler), postRunner)
}

private class OkHttpSocket(client: OkHttpClient, url: String, private val events: SocketListener) : Socket {
    private val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
        override fun onOpen(ws: WebSocket, response: Response) = events.onOpen(this@OkHttpSocket)
        override fun onMessage(ws: WebSocket, text: String) = events.onMessage(this@OkHttpSocket, text)
        override fun onClosing(ws: WebSocket, code: Int, reason: String) { ws.close(code, reason) }
        override fun onClosed(ws: WebSocket, code: Int, reason: String) = events.onClosed(this@OkHttpSocket, code, reason)
        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) = events.onFailure(this@OkHttpSocket, t)
    })

    override fun send(text: String): Boolean = socket.send(text)
    override fun close(code: Int, reason: String) { socket.close(code, reason) }
    override fun cancel() = socket.cancel()
}
