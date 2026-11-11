package com.directvc.call

import com.directvc.session.RouterState
import com.directvc.session.SessionRouter
import org.json.JSONObject
import java.util.ArrayDeque

/**
 * Coordinates recovery, handshake timeout, and engine lifecycle across WebRTC,
 * DataChannel, and Signaling transport (Sections 2.1, 2.2, 7.3).
 */
class RecoveryCoordinator(
    val callStateMachine: CallStateMachine,
    val sessionRouter: SessionRouter,
    val dataChannelController: DataChannelController,
    private val sendDaemonRelay: (JSONObject) -> Unit,
    private val isDaemonAuthenticated: () -> Boolean,
    private val connectDaemon: () -> Unit,
    private val disconnectDaemon: () -> Unit,
    private val createEngine: (isOfferer: Boolean) -> IWebRtcEngine,
    private val closeEngine: () -> Unit
) {
    val pendingRecoveryPayloads = ArrayDeque<JSONObject>()
    private var stopped = false

    fun stop(keepConnection: Boolean = false) {
        stopped = true
        sessionRouter.reset()
        pendingRecoveryPayloads.clear()
        if (!keepConnection) disconnectDaemon()
        closeEngine()
    }

    /** TCP signaling remains available when the media/data-channel path is congested. */
    fun sendTerminalPayload(json: JSONObject) {
        if (stopped) return
        dataChannelController.sendEncryptedPayload(json)
        if (isDaemonAuthenticated()) sendDaemonRelay(json)
    }

    /** Transport retries must not replace the deadlines of an active call attempt. */
    fun onServerUnreachable(error: String): Boolean {
        if (stopped) return false
        if (callStateMachine.currentState in setOf(
                CallState.HANDSHAKE, CallState.CONNECTING,
                CallState.CONNECTED, CallState.RECONNECTING
            )) return false
        callStateMachine.transitionTo(CallState.WAITING_FOR_SERVER, error)
        return true
    }

    fun onPeerPresent() {
        if (stopped) return
        if (callStateMachine.currentState == CallState.RECONNECTING) {
            flushPendingRecoveryPayloadsIfReady()
            return
        }
        closeEngine()
        createEngine(sessionRouter.isOfferer)
        callStateMachine.transitionTo(CallState.HANDSHAKE)
        sessionRouter.startHandshake()
    }

    /**
     * Requirement 1: While in Reconnecting, send enc messages over BOTH the data channel
     * and the daemon as identical bytes. If daemon is not authenticated, queue its copy in order.
     */
    fun sendRelayOrRecoveryPayload(json: JSONObject) {
        if (stopped) return
        val isEnc = json.optString("t") == "enc"
        val isReconnecting = callStateMachine.currentState == CallState.RECONNECTING
        val isConnected = callStateMachine.currentState == CallState.CONNECTED

        if (isEnc && isReconnecting) {
            if (dataChannelController.isDataChannelOpen()) {
                dataChannelController.sendEncryptedPayload(json)
            }
            if (isDaemonAuthenticated()) {
                sendDaemonRelay(json)
            } else {
                pendingRecoveryPayloads.addLast(json)
                connectDaemon()
            }
            return
        }

        if (isEnc && isConnected && dataChannelController.isDataChannelOpen()) {
            if (dataChannelController.sendEncryptedPayload(json)) {
                return
            }
        }

        if (isDaemonAuthenticated()) {
            sendDaemonRelay(json)
        } else {
            if (isEnc) {
                pendingRecoveryPayloads.addLast(json)
            }
            connectDaemon()
        }
    }

    fun flushPendingRecoveryPayloadsIfReady() {
        if (stopped) return
        if (isDaemonAuthenticated()) {
            while (!pendingRecoveryPayloads.isEmpty()) {
                val payload = pendingRecoveryPayloads.removeFirst()
                sendDaemonRelay(payload)
            }
        }
    }

    /**
     * Requirement 2: Handshake timeout resets router, closes engine, clears dead socket,
     * reconnects, and transitions to WAITING_FOR_PEER (never RECONNECTING).
     */
    fun handleHandshakeTimeout() {
        if (stopped) return
        com.directvc.log.DeviceLog.logRecovery("HANDSHAKE_TIMEOUT")
        sessionRouter.reset()
        closeEngine()
        if (callStateMachine.currentState == CallState.HANDSHAKE ||
            callStateMachine.currentState == CallState.CONNECTING) {
            callStateMachine.transitionTo(CallState.WAITING_FOR_PEER, "Handshake timed out after 15s")
        }
        disconnectDaemon()
        connectDaemon()
    }

    /**
     * Requirement 3: Recovery timeout (60s) cancels retry timers, closes engine, resets router,
     * clears queued messages, and transitions to WAITING_FOR_PEER so next peer_present starts fresh handshake.
     */
    fun handleRecoveryFailure() {
        if (stopped) return
        com.directvc.log.DeviceLog.logRecovery("RECOVERY_FAILURE")
        sessionRouter.cancelIceRestartRetry()
        sessionRouter.reset()
        closeEngine()
        pendingRecoveryPayloads.clear()
        if (callStateMachine.currentState != CallState.WAITING_FOR_PEER) {
            callStateMachine.transitionTo(CallState.WAITING_FOR_PEER, "Recovery timed out after 60s limit")
        }
        connectDaemon()
    }

    fun triggerReconnect() {
        if (stopped) return
        if (callStateMachine.currentState == CallState.CALL_ENDED) return
        if (callStateMachine.currentState == CallState.RECONNECTING) {
            return
        }
        com.directvc.log.DeviceLog.logRecovery("TRIGGER_RECONNECT")
        callStateMachine.transitionTo(CallState.RECONNECTING)
        dataChannelController.sendReconnect()
        connectDaemon()
        sessionRouter.startIceRestart()
    }

    fun handleIncomingReconnect() {
        if (stopped) return
        if (callStateMachine.currentState == CallState.CALL_ENDED) return
        if (callStateMachine.currentState == CallState.RECONNECTING) {
            return
        }
        com.directvc.log.DeviceLog.logRecovery("INCOMING_RECONNECT")
        callStateMachine.transitionTo(CallState.RECONNECTING)
        connectDaemon()
        sessionRouter.startIceRestart()
    }
}
