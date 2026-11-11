package com.directvc.call

import android.os.Handler
import android.os.Looper

enum class CallState {
    IDLE,
    WAITING_FOR_SERVER,
    WAITING_FOR_PEER,
    HANDSHAKE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    RECOVERY_FAILED,
    CALL_ENDED,
    TIMED_OUT,
    NO_DIRECT_PATH
}

interface CallStateListener {
    fun onStateChanged(oldState: CallState, newState: CallState, reason: String? = null)
}

class CallStateMachine(
    var listener: CallStateListener? = null,
    private val handler: Handler? = null,
    private val scheduler: com.directvc.session.SessionScheduler? = null,
    private val ownsTimeouts: Boolean = true
) {

    companion object {
        const val TIMEOUT_WAITING_SERVER_MS = 10 * 60 * 1000L   // 10 minutes
        const val TIMEOUT_WAITING_PEER_MS   = 10 * 60 * 1000L   // 10 minutes
        const val TIMEOUT_HANDSHAKE_MS      = 15 * 1000L        // 15 seconds
        const val TIMEOUT_CONNECTING_MS     = 20 * 1000L        // 20 seconds
        const val TIMEOUT_RECONNECTING_MS   = 60 * 1000L        // 60 seconds
    }

    var currentState: CallState = CallState.IDLE
        private set

    private var currentTimeoutRunnable: Runnable? = null

    @Synchronized
    fun transitionTo(newState: CallState, reason: String? = null) {
        if (currentState == newState) return

        cancelTimeout()
        val oldState = currentState
        currentState = newState

        com.directvc.log.DeviceLog.logStateChange(oldState.name, newState.name, reason)

        scheduleTimeoutForState(newState)
        listener?.onStateChanged(oldState, newState, reason)
    }

    private fun scheduleTimeoutForState(state: CallState) {
        // Migrated production calls use CallController's attempt-scoped deadlines.
        if (!ownsTimeouts) return
        val (timeoutMs, timeoutTargetState) = when (state) {
            // Section 6.1 & Phase 15.4: Eliminate 10-minute timeout to allow infinite calm waiting
            CallState.WAITING_FOR_SERVER -> Pair(0L, null)
            CallState.WAITING_FOR_PEER   -> Pair(0L, null)
            CallState.HANDSHAKE          -> Pair(TIMEOUT_HANDSHAKE_MS, CallState.WAITING_FOR_PEER)
            CallState.CONNECTING         -> Pair(TIMEOUT_CONNECTING_MS, CallState.NO_DIRECT_PATH)
            CallState.RECONNECTING       -> Pair(TIMEOUT_RECONNECTING_MS, CallState.RECOVERY_FAILED)
            else -> Pair(0L, null)
        }

        if (timeoutMs > 0 && timeoutTargetState != null) {
            if (scheduler != null) {
                scheduler.postDelayed(timeoutMs, this) {
                    synchronized(this) {
                        if (currentState == state) {
                            transitionTo(timeoutTargetState, "Timeout after ${timeoutMs / 1000}s in $state")
                            if (timeoutTargetState == CallState.RECOVERY_FAILED) {
                                // Section 2.1: Recovery Failed automatically returns to Waiting for Peer
                                transitionTo(CallState.WAITING_FOR_PEER, "Auto-recovery return to waiting for peer")
                            }
                        }
                    }
                }
            } else if (handler != null) {
                val runnable = Runnable {
                    synchronized(this) {
                        if (currentState == state) {
                            transitionTo(timeoutTargetState, "Timeout after ${timeoutMs / 1000}s in $state")
                            if (timeoutTargetState == CallState.RECOVERY_FAILED) {
                                // Section 2.1: Recovery Failed automatically returns to Waiting for Peer
                                transitionTo(CallState.WAITING_FOR_PEER, "Auto-recovery return to waiting for peer")
                            }
                        }
                    }
                }
                currentTimeoutRunnable = runnable
                handler.postDelayed(runnable, timeoutMs)
            }
        }
    }

    @Synchronized
    fun cancelTimeout() {
        scheduler?.cancel(this)
        currentTimeoutRunnable?.let { handler?.removeCallbacks(it) }
        currentTimeoutRunnable = null
    }

    @Synchronized
    fun triggerTimeout() {
        val state = currentState
        val (_, timeoutTargetState) = when (state) {
            CallState.WAITING_FOR_SERVER -> Pair(TIMEOUT_WAITING_SERVER_MS, CallState.TIMED_OUT)
            CallState.WAITING_FOR_PEER   -> Pair(TIMEOUT_WAITING_PEER_MS, CallState.TIMED_OUT)
            CallState.HANDSHAKE          -> Pair(TIMEOUT_HANDSHAKE_MS, CallState.WAITING_FOR_PEER)
            CallState.CONNECTING         -> Pair(TIMEOUT_CONNECTING_MS, CallState.NO_DIRECT_PATH)
            CallState.RECONNECTING       -> Pair(TIMEOUT_RECONNECTING_MS, CallState.RECOVERY_FAILED)
            else -> Pair(0L, null)
        }
        if (timeoutTargetState != null) {
            cancelTimeout()
            transitionTo(timeoutTargetState, "Manual timeout trigger in $state")
            if (timeoutTargetState == CallState.RECOVERY_FAILED) {
                transitionTo(CallState.WAITING_FOR_PEER, "Auto-recovery return to waiting for peer")
            }
        }
    }

    fun reset() {
        cancelTimeout()
        currentState = CallState.IDLE
    }
}
