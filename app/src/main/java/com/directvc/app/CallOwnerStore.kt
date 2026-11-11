package com.directvc.app

import com.directvc.call.CallController
import com.directvc.call.CallPhase
import com.directvc.call.MediaController

/** A call chain keeps its owners through recovery/rejoin and its ended presentation. */
class CallOwners(val call: CallController, val media: MediaController) {
    var detachObservers: () -> Unit = {}
    fun release() {
        call.cancelTimers()
        media.state.attemptId?.let(media::end)
        detachObservers()
        detachObservers = {}
    }
}

class CallOwnerStore(private val create: () -> CallOwners) {
    var current: CallOwners? = null
        private set

    fun begin(): CallOwners {
        check(current?.call?.state?.phase in setOf(null, CallPhase.IDLE, CallPhase.ENDED)) { "C_LIVE_OWNERS" }
        current?.release()
        return create().also { current = it }
    }

    fun release(expected: CallOwners) {
        if (current !== expected) return
        check(expected.call.state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) { "C_LIVE_OWNERS" }
        expected.release()
        current = null
    }
}
