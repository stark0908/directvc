package com.directvc.net

import android.os.Handler
import android.os.Looper
import com.directvc.crypto.SoftwareIdentitySigner
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MockWebSocket : WebSocket {
    var isClosed = false
    var closeCode: Int? = null
    var closeReason: String? = null
    var isCancelled = false
    val sentMessages = mutableListOf<String>()

    override fun cancel() {
        isCancelled = true
    }

    override fun close(code: Int, reason: String?): Boolean {
        isClosed = true
        closeCode = code
        closeReason = reason
        return true
    }

    override fun queueSize(): Long = 0L

    override fun request(): Request = Request.Builder().url("wss://localhost:8787/ws").build()

    override fun send(text: String): Boolean {
        sentMessages.add(text)
        return true
    }

    override fun send(bytes: ByteString): Boolean = true
}

class TestSignalingListener : SignalingListener {
    var connectedCount = 0
    var authOkCount = 0
    var authFailedCode: Int? = null
    var authFailedReason: String? = null
    var connectionReplacedCount = 0
    var serverUnreachableCount = 0
    var invalidAddressError: String? = null

    override fun onConnectedToServer() { connectedCount++ }
    override fun onServerUnreachable(error: String) { serverUnreachableCount++ }
    override fun onAuthOk() { authOkCount++ }
    override fun onAuthFailed(code: Int, reason: String) {
        authFailedCode = code
        authFailedReason = reason
    }
    override fun onConnectionReplaced() { connectionReplacedCount++ }
    override fun onPeerPresent() {}
    override fun onPeerLeft() {}
    override fun onPairReady() {}
    override fun onPairDone() {}
    override fun onPairFailed(reason: String) {}
    override fun onRelayMessageReceived(dataBase64: String) {}
    override fun onInvalidServerAddress(error: String) { invalidAddressError = error }
}

class SignalingClientTest {

    private fun dummyResponse(): Response {
        return Response.Builder()
            .request(Request.Builder().url("wss://localhost:8787/ws").build())
            .protocol(Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
    }

    @Test
    fun testDisconnectDiscardsAlreadyQueuedCallbacks() {
        val callbacks = mutableListOf<Runnable>()
        val listener = TestSignalingListener()
        val client = SignalingClient("wss://localhost:8787/ws", SoftwareIdentitySigner(),
            listener = listener, postRunner = { callbacks.add(it) })
        val socket = MockWebSocket()
        client.webSocketFactory = { _, _ -> socket }
        client.connect()
        client.wsListener.onOpen(socket, dummyResponse())
        client.wsListener.onMessage(socket, "{\"v\":1,\"t\":\"auth_ok\"}")
        assertTrue(client.isAuthenticated)
        client.disconnect()
        callbacks.forEach { it.run() }
        assertEquals(0, listener.connectedCount)
        assertEquals(0, listener.authOkCount)
        assertFalse(client.isAuthenticated)
    }

    @Test
    fun testConnectDoesNothingIfSocketIsAlreadyConnectingOrOpen() {
        val identity = SoftwareIdentitySigner()
        val listener = TestSignalingListener()
        val client = SignalingClient("wss://localhost:8787/ws", identity, "call", listener, postRunner = { it.run() })

        var socketsCreated = 0
        var currentMockSocket: MockWebSocket? = null

        client.webSocketFactory = { _, _ ->
            socketsCreated++
            val mock = MockWebSocket()
            currentMockSocket = mock
            mock
        }

        assertEquals(SignalingClient.SocketState.DISCONNECTED, client.socketState)

        // 1. Initial connect -> state transitions to CONNECTING
        client.connect()
        assertEquals(1, socketsCreated)
        assertEquals(SignalingClient.SocketState.CONNECTING, client.socketState)

        // 2. Subsequent connect() while CONNECTING must do NOTHING
        client.connect()
        client.connect()
        assertEquals("connect() must do nothing while socket is already CONNECTING", 1, socketsCreated)
        assertEquals(SignalingClient.SocketState.CONNECTING, client.socketState)

        // 3. Socket opens -> state transitions to OPEN
        client.wsListener.onOpen(currentMockSocket!!, dummyResponse())
        assertEquals(SignalingClient.SocketState.OPEN, client.socketState)

        // 4. Subsequent connect() while OPEN must do NOTHING
        client.connect()
        client.connect()
        assertEquals("connect() must do nothing while socket is already OPEN", 1, socketsCreated)
        assertEquals(SignalingClient.SocketState.OPEN, client.socketState)

        // 5. After disconnect, connect() can establish a new socket
        client.disconnect()
        assertEquals(SignalingClient.SocketState.DISCONNECTED, client.socketState)

        client.connect()
        assertEquals(2, socketsCreated)
        assertEquals(SignalingClient.SocketState.CONNECTING, client.socketState)
    }

    @Test
    fun test4409CloseDoesNotShowAuthErrorWhenThisPhoneReplacedItsOwnConnection() {
        val identity = SoftwareIdentitySigner()
        val listener = TestSignalingListener()
        val client = SignalingClient("wss://localhost:8787/ws", identity, "call", listener, postRunner = { it.run() })

        val createdSockets = mutableListOf<MockWebSocket>()
        client.webSocketFactory = { _, _ ->
            val mock = MockWebSocket()
            createdSockets.add(mock)
            mock
        }

        // Establish socket 1
        client.connect()
        val socket1 = createdSockets[0]
        client.wsListener.onOpen(socket1, dummyResponse())

        // Phone triggers reconnect / replacement (e.g. after dead socket reset)
        client.clearDeadSocket()
        client.connect()
        val socket2 = createdSockets[1]
        client.wsListener.onOpen(socket2, dummyResponse())

        // Daemon closes old socket 1 with code 4409 ("replaced by newer connection")
        client.wsListener.onClosed(socket1, 4409, "replaced by newer connection")

        // Must NOT show auth error or connection replaced to listener!
        assertEquals("4409 on an old socket replaced by self must not trigger onAuthFailed", null, listener.authFailedCode)
        assertEquals("4409 on an old socket replaced by self must not trigger onConnectionReplaced", 0, listener.connectionReplacedCount)
    }

    @Test
    fun test4409CloseNeverShowsPairAgain() {
        val identity = SoftwareIdentitySigner()
        val listener = TestSignalingListener()
        val client = SignalingClient("wss://localhost:8787/ws", identity, "call", listener, postRunner = { it.run() })

        var currentMockSocket: MockWebSocket? = null
        client.webSocketFactory = { _, _ ->
            val mock = MockWebSocket()
            currentMockSocket = mock
            mock
        }

        client.connect()
        val socket = currentMockSocket!!
        client.wsListener.onOpen(socket, dummyResponse())

        // Server terminates current socket with 4409 (e.g. from another active device)
        client.wsListener.onClosed(socket, 4409, "replaced by newer connection")

        // 4409 must trigger onConnectionReplaced and NEVER onAuthFailed ("Pair Again")
        assertEquals(1, listener.connectionReplacedCount)
        assertEquals("4409 must never trigger onAuthFailed", null, listener.authFailedCode)
    }

    @Test
    fun testServerAddressValidationRejectsInvalidUrlsWithoutCrashOrRetry() {
        val identity = SoftwareIdentitySigner()
        val invalidUrls = listOf(
            "",
            "   ",
            "plain-text-address",
            "http://signal.example.com/ws",
            "ws://signal.example.com/ws",
            "wss://",
            "wss://   ",
            "wss:///ws"
        )

        for (invalid in invalidUrls) {
            val listener = TestSignalingListener()
            val client = SignalingClient(invalid, identity, "call", listener, postRunner = { it.run() })
            client.webSocketFactory = { _, _ ->
                org.junit.Assert.fail("WebSocket must not be created for invalid address: '$invalid'")
                MockWebSocket()
            }

            // Must not throw exception
            try {
                client.connect()
            } catch (t: Throwable) {
                org.junit.Assert.fail("client.connect() threw an uncaught exception for '$invalid': ${t.message}")
            }

            assertEquals("Must stay DISCONNECTED", SignalingClient.SocketState.DISCONNECTED, client.socketState)
            assertEquals("Must NOT call handleConnectionFailed/onServerUnreachable", 0, listener.serverUnreachableCount)
            org.junit.Assert.assertNotNull("Must report invalid server address callback for '$invalid'", listener.invalidAddressError)
        }

        // Test valid wss address succeeds
        val validListener = TestSignalingListener()
        val validClient = SignalingClient("wss://signal.example.com/ws", identity, "call", validListener, postRunner = { it.run() })
        validClient.webSocketFactory = { _, _ -> MockWebSocket() }
        validClient.connect()
        assertEquals(SignalingClient.SocketState.CONNECTING, validClient.socketState)
        org.junit.Assert.assertNull(validListener.invalidAddressError)
    }
}
