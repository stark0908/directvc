package com.directvc.call

/** Notification commands are scoped too: an old stop cannot remove a replacement call. */
class ForegroundCallScope {
    var attemptId: String? = null
        private set

    fun start(id: String?, current: CallModel): Boolean {
        if (id == null || current.attemptId != id || current.phase !in
            setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)) return false
        attemptId = id
        return true
    }
    fun stop(id: String?): Boolean {
        if (id == null || id != attemptId) return false
        attemptId = null
        return true
    }

    fun transfer(previousId: String?, id: String?): Boolean {
        if (previousId == null || previousId != attemptId || id.isNullOrBlank()) return false
        attemptId = id
        return true
    }
}
