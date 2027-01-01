package com.directvc.net

/** One connection to the server, made by the platform's own WebSocket library. */
interface Socket {
    fun send(text: String): Boolean
    fun close(code: Int, reason: String)
    /** Drops the connection at once, without saying goodbye. */
    fun cancel()
}

/** Events of one [Socket], on any thread. [ws] lets the receiver ignore connections it has replaced. */
interface SocketListener {
    fun onOpen(ws: Socket)
    fun onMessage(ws: Socket, text: String)
    fun onClosed(ws: Socket, code: Int, reason: String)
    fun onFailure(ws: Socket, error: Throwable)
}

typealias SocketFactory = (url: String, listener: SocketListener) -> Socket
