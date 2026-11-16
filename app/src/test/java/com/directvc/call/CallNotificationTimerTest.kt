package com.directvc.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallNotificationTimerTest {
    @Test fun noTimerBeforeTheCallConnects() {
        assertNull(CallService.timerStartWallMs(CallModel(CallPhase.SETUP, "a"), 0L, 10_000L))
        assertNull(CallService.timerStartWallMs(CallModel(CallPhase.OUTGOING, "a"), 0L, 10_000L))
    }

    @Test fun timerStartsWhereTheInAppTimerStarted() {
        val call = CallModel(CallPhase.ACTIVE, "a", startedAtMs = 5L)
        assertEquals(7_000L, CallService.timerStartWallMs(call, durationMs = 3_000L, nowWallMs = 10_000L))
    }

    @Test fun reconnectKeepsTheOriginalStart() {
        val reduced = listOf(
            CallEvent.PhaseChanged("a", CallPhase.RECOVERING, 9_000L),
            CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 12_000L)
        ).fold(CallModel(CallPhase.ACTIVE, "a", startedAtMs = 5L)) { state, event -> reduceCall(state, event).state }
        assertEquals(CallPhase.ACTIVE, reduced.phase)
        assertEquals(5L, reduced.startedAtMs)
    }
}
