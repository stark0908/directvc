package com.directvc.call

import com.directvc.session.SessionScheduler
import org.junit.Assert.assertEquals
import org.junit.Test

class CallStateMachineTest {
    @Test fun wrappedLegacyMachineDoesNotCompeteWithOwnerDeadlines() {
        var scheduled = 0
        val scheduler = object : SessionScheduler {
            override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) { scheduled++ }
            override fun cancel(token: Any) {}
            override fun currentTimeMillis() = 0L
        }
        val legacy = CallStateMachine(scheduler = scheduler, ownsTimeouts = false)
        legacy.transitionTo(CallState.HANDSHAKE)
        legacy.transitionTo(CallState.CONNECTING)
        legacy.transitionTo(CallState.CONNECTED)
        legacy.transitionTo(CallState.RECONNECTING)
        assertEquals(0, scheduled)
    }
}
