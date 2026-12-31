package com.directvc.call

import com.directvc.pairing.PeerKey
import com.directvc.session.SessionScheduler
import org.junit.Assert.*
import org.junit.Test

private val B = PeerKey.of(byteArrayOf(2))
private val C = PeerKey.of(byteArrayOf(3))

class CallControllerTest {
    @Test fun permissionRevocationKeepsEndedReasonAfterCleanupAndRejectsLateMedia() {
        val rig = Rig()
        rig.active()
        rig.controller.dispatch(CallEvent.Failed("a", CallOutcome.PERMISSION_REMOVED))
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 2000))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        assertEquals("Permission removed", rig.controller.state.outcome?.title)
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.CLEANUP_END })
    }
    private class Scheduler : SessionScheduler {
        data class Task(val token: Any, val delayMs: Long, val action: () -> Unit, var cancelled: Boolean = false)
        val tasks = mutableListOf<Task>()
        var nowMs = 1000L
        override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) {
            tasks.add(Task(token, delayMs, action))
        }
        override fun cancel(token: Any) { tasks.filter { it.token === token }.forEach { it.cancelled = true } }
        override fun currentTimeMillis() = nowMs
    }
    private class Rig(val releaseImmediately: Boolean = true) {
        val scheduler = Scheduler()
        val effects = mutableListOf<CallEffect>()
        val controller: CallController = CallController(scheduler) {
            effects.add(it)
            if (releaseImmediately && it.kind == CallEffectKind.CLEANUP_END) release(it.id)
        }
        private fun release(id: String) = controller.dispatch(CallEvent.Released(id))
        fun start(id: String = "a", peer: PeerKey = B) = controller.dispatch(CallEvent.Start(id, peer, true))
        fun incoming(id: String = "a", timestamp: Long = 1000, peer: PeerKey = B) =
            controller.dispatch(CallEvent.Incoming(id, peer, timestamp))
        /** Puts a call with B, attempt "m", into [phase]. */
        fun reach(phase: CallPhase) {
            when (phase) {
                CallPhase.IDLE -> Unit
                CallPhase.OUTGOING -> start("m")
                CallPhase.INCOMING -> incoming("m")
                CallPhase.SETUP -> setup("m")
                CallPhase.ACTIVE, CallPhase.RECOVERING, CallPhase.TERMINATING, CallPhase.ENDED -> active("m")
            }
            if (phase == CallPhase.RECOVERING) controller.dispatch(CallEvent.PhaseChanged("m", phase, 2000))
            if (phase == CallPhase.TERMINATING || phase == CallPhase.ENDED) controller.dispatch(CallEvent.End("m"))
            if (phase == CallPhase.ENDED) controller.dispatch(CallEvent.Released("m"))
            assertEquals(phase, controller.state.phase)
            effects.clear()
        }
        fun setup(id: String = "a") { start(id); controller.dispatch(CallEvent.Accepted(id, B)) }
        fun active(id: String = "a") {
            setup(id)
            controller.dispatch(CallEvent.Connecting(id))
            controller.dispatch(CallEvent.PhaseChanged(id, CallPhase.ACTIVE, 1000))
        }
    }

    @Test fun prerequisitesAndCurrentAttemptGateStartingAnotherCall() {
        val rig = Rig()
        rig.controller.dispatch(CallEvent.Start("blocked", B, false))
        assertEquals(CallPhase.IDLE, rig.controller.state.phase)
        assertTrue(rig.effects.isEmpty())
        rig.start()
        rig.start("other")
        assertEquals("a", rig.controller.state.attemptId)
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.SEND_REQUEST })
    }

    @Test fun cancellationBeforeAcceptancePreventsLateSetup() {
        val rig = Rig()
        rig.start()
        rig.controller.dispatch(CallEvent.Cancel("a"))
        rig.controller.dispatch(CallEvent.Accepted("a", B))
        assertEquals(CallPhase.IDLE, rig.controller.state.phase)
        assertEquals(CallOutcome.CANCELLED, rig.controller.state.outcome)
        assertFalse(rig.effects.any { it.kind == CallEffectKind.BEGIN_HANDSHAKE })
        assertTrue(rig.scheduler.tasks.single().cancelled)
    }

    @Test fun acceptanceBeforeCancellationEndsSetupAndCannotResurrectIt() {
        val rig = Rig()
        rig.setup()
        rig.controller.dispatch(CallEvent.Cancel("a"))
        rig.controller.dispatch(CallEvent.Accepted("a", B))
        rig.controller.dispatch(CallEvent.Timeout("a"))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.BEGIN_HANDSHAKE })
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.CLEANUP_END })
    }

    @Test fun timedOutInvitationCannotBeAcceptedAndNewInvitationHasIndependentTimer() {
        val rig = Rig()
        rig.start("old")
        val oldTimer = rig.scheduler.tasks.single()
        oldTimer.action()
        assertEquals(CallOutcome.NO_ANSWER, rig.controller.state.outcome)
        rig.controller.dispatch(CallEvent.Accepted("old", B))
        rig.start("new")
        oldTimer.action() // Simulate a cancelled runnable that was already dequeued.
        assertEquals("new", rig.controller.state.attemptId)
        assertEquals(CallPhase.OUTGOING, rig.controller.state.phase)
        rig.scheduler.tasks.last().action()
        assertEquals(CallOutcome.NO_ANSWER, rig.controller.state.outcome)
    }

    @Test fun newerIncomingReplacesRingingAndOldActionsAndTimerCannotAffectIt() {
        val rig = Rig()
        rig.incoming("old", 1000)
        val oldTimer = rig.scheduler.tasks.single()
        rig.incoming("new", 2000)
        assertTrue(oldTimer.cancelled)
        val state = rig.controller.state
        oldTimer.action()
        rig.controller.dispatch(CallEvent.Accept("old"))
        rig.controller.dispatch(CallEvent.Decline("old"))
        rig.controller.dispatch(CallEvent.Cancelled("old", B))
        rig.incoming("delayed", 1500)
        assertEquals(state, rig.controller.state)
        rig.controller.dispatch(CallEvent.Accept("new"))
        assertEquals(CallPhase.SETUP, rig.controller.state.phase)
        assertTrue(rig.scheduler.tasks[1].cancelled)
        assertEquals(15_000L, rig.scheduler.tasks.last().delayMs)
    }

    @Test fun simultaneousCallsConvergeOnSmallerIdDespiteCrossedDeclineAndCancel() {
        val a = Rig()
        val b = Rig()
        a.start("a")
        b.start("b")
        a.incoming("b")
        b.incoming("a")
        a.controller.dispatch(CallEvent.Cancelled("b", B))
        b.controller.dispatch(CallEvent.Declined("b", B))
        a.controller.dispatch(CallEvent.Accepted("a", B))
        assertEquals("a", a.controller.state.attemptId)
        assertEquals("a", b.controller.state.attemptId)
        assertEquals(CallPhase.SETUP, a.controller.state.phase)
        assertEquals(CallPhase.SETUP, b.controller.state.phase)
        assertEquals(1, a.effects.count { it.kind == CallEffectKind.BEGIN_HANDSHAKE })
        assertEquals(1, b.effects.count { it.kind == CallEffectKind.BEGIN_HANDSHAKE })
    }

    @Test fun rejoinCleansOldAttemptBeforeAcceptingNewAndKeepsCallStartTime() {
        for (recovering in listOf(false, true)) {
            val rig = Rig()
            rig.active("old")
            if (recovering) rig.controller.dispatch(CallEvent.PhaseChanged("old", CallPhase.RECOVERING, 2000))
            rig.effects.clear()
            rig.incoming("new", 3000)
            assertEquals("new", rig.controller.state.attemptId)
            assertEquals(1000L, rig.controller.state.startedAtMs)
            assertEquals(listOf(CallEffectKind.CLEANUP_REJOIN, CallEffectKind.PERSIST_ID,
                CallEffectKind.SEND_ACCEPT, CallEffectKind.BEGIN_HANDSHAKE), rig.effects.map { it.kind })
            assertEquals("old", rig.effects.first().id)
            rig.controller.dispatch(CallEvent.Cancelled("old", B))
            rig.controller.dispatch(CallEvent.PhaseChanged("old", CallPhase.ACTIVE, 4000))
            assertEquals(CallPhase.SETUP, rig.controller.state.phase)
        }
    }

    @Test fun hangupWorksDuringSetupActiveAndRecoveryAndCleanupIsNotRepeated() {
        for (phase in listOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)) {
            val rig = Rig()
            rig.setup()
            if (phase != CallPhase.SETUP) {
                rig.controller.dispatch(CallEvent.Connecting("a"))
                rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 1000))
            }
            if (phase == CallPhase.RECOVERING) rig.controller.dispatch(CallEvent.PhaseChanged("a", phase, 2000))
            rig.controller.dispatch(CallEvent.Cancel("a"))
            rig.controller.dispatch(CallEvent.Cancel("a"))
            rig.controller.dispatch(CallEvent.Cancelled("a", B))
            assertEquals(CallPhase.ENDED, rig.controller.state.phase)
            assertEquals(1, rig.effects.count { it.kind == CallEffectKind.SEND_CANCEL })
            assertEquals(1, rig.effects.count { it.kind == CallEffectKind.CLEANUP_END })
        }
    }

    @Test fun peerLossOnlyEndsPendingInvitations() {
        val incoming = Rig()
        incoming.incoming()
        incoming.controller.dispatch(CallEvent.PeerUnavailable("a"))
        assertEquals(CallOutcome.OFFLINE, incoming.controller.state.outcome)
        val active = Rig()
        active.active()
        val model = active.controller.state
        active.controller.dispatch(CallEvent.PeerUnavailable("a"))
        assertEquals(model, active.controller.state)
    }

    @Test fun crossedAcceptAndCancelEventuallyEndBothPhones() {
        val caller = Rig()
        val callee = Rig()
        caller.start()
        callee.incoming()
        callee.controller.dispatch(CallEvent.Accept("a"))
        caller.controller.dispatch(CallEvent.Cancel("a"))
        caller.controller.dispatch(CallEvent.Accepted("a", B))
        callee.controller.dispatch(CallEvent.Cancelled("a", B))
        assertEquals(CallPhase.IDLE, caller.controller.state.phase)
        assertEquals(CallPhase.ENDED, callee.controller.state.phase)
    }

    @Test fun sendFailureIsAnEventAndDetachingObserverStopsUiNotifications() {
        val scheduler = Scheduler()
        val controller = CallController(scheduler) { if (it.kind == CallEffectKind.SEND_REQUEST) error("No transport") }
        var updates = 0
        val stop = controller.observe { updates++ }
        controller.dispatch(CallEvent.Start("a", B, true))
        assertEquals(CallOutcome.FAILED, controller.state.outcome)
        assertTrue(scheduler.tasks.single().cancelled)
        stop()
        val previous = updates
        controller.dispatch(CallEvent.Incoming("b", B, 1000))
        assertEquals(previous, updates)
    }

    @Test fun setupDeadlinesChangeOnlyOnVerifiedProgressAndDequeuedTimersAreIgnored() {
        val rig = Rig()
        rig.setup()
        val handshake = rig.scheduler.tasks.last()
        assertEquals(15_000L, handshake.delayMs)
        rig.controller.dispatch(CallEvent.Connecting("a"))
        val connecting = rig.scheduler.tasks.last()
        assertTrue(handshake.cancelled)
        assertEquals(20_000L, connecting.delayMs)
        handshake.action()
        rig.controller.dispatch(CallEvent.Connecting("a"))
        assertSame(connecting, rig.scheduler.tasks.last())
        connecting.action()
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        assertEquals(CallOutcome.NO_DIRECT_PATH, rig.controller.state.outcome)
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 2000))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
    }

    @Test fun handshakeDeadlineEndsSetupAndOldDeadlineCannotEndReplacementInSamePhase() {
        val rig = Rig()
        rig.setup("old")
        val deadline = rig.scheduler.tasks.last()
        deadline.action()
        assertEquals(CallOutcome.HANDSHAKE_FAILED, rig.controller.state.outcome)
        rig.setup("new")
        deadline.action()
        rig.controller.dispatch(CallEvent.Deadline("old", CallDeadline.HANDSHAKE))
        assertEquals("new", rig.controller.state.attemptId)
        assertEquals(CallPhase.SETUP, rig.controller.state.phase)
    }

    @Test fun recoveryHasOneSixtySecondDeadlineAndEndCancelsIt() {
        val rig = Rig()
        rig.active()
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.RECOVERING, 2000))
        val deadline = rig.scheduler.tasks.last()
        assertEquals(60_000L, deadline.delayMs)
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.RECOVERING, 3000))
        rig.controller.dispatch(CallEvent.Connecting("a")) // Late handshake/signaling progress is not media recovery.
        assertSame(deadline, rig.scheduler.tasks.last())
        rig.controller.dispatch(CallEvent.End("a"))
        assertTrue(deadline.cancelled)
        val ended = rig.controller.state
        deadline.action()
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 4000))
        assertEquals(ended, rig.controller.state)
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.CLEANUP_END })
    }

    @Test fun recoveryTimeoutRetainsSpecificFailureUntilDismissed() {
        val rig = Rig()
        rig.active()
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.RECOVERING, 2000))
        rig.scheduler.tasks.last().action()
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        assertEquals(CallOutcome.RECOVERY_FAILED, rig.controller.state.outcome)
        rig.controller.dispatch(CallEvent.PeerUnavailable("a"))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        rig.controller.dispatch(CallEvent.Dismiss("old"))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        rig.controller.dispatch(CallEvent.Dismiss("a"))
        assertEquals(CallPhase.IDLE, rig.controller.state.phase)
    }

    @Test fun durationCountsRecoveryAndRejoinThenFreezesOnTermination() {
        val rig = Rig()
        rig.active()
        rig.scheduler.nowMs = 11_000
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.RECOVERING, 11_000))
        rig.scheduler.nowMs = 31_000
        assertEquals(30_000L, rig.controller.durationMs())
        rig.incoming("b", 32_000)
        rig.scheduler.nowMs = 41_000
        rig.controller.dispatch(CallEvent.Connecting("b"))
        rig.controller.dispatch(CallEvent.PhaseChanged("b", CallPhase.ACTIVE, 41_000))
        assertEquals(40_000L, rig.controller.durationMs())
        rig.controller.dispatch(CallEvent.End("b"))
        rig.scheduler.nowMs = 90_000
        assertEquals(40_000L, rig.controller.durationMs())
        rig.start("c")
        assertEquals(0L, rig.controller.durationMs())
    }

    @Test fun cleanupMustAcknowledgeBeforeEndedOrNewCallAndDuplicateReleaseIsHarmless() {
        val rig = Rig(releaseImmediately = false)
        rig.active()
        rig.controller.dispatch(CallEvent.End("a"))
        assertEquals(CallPhase.TERMINATING, rig.controller.state.phase)
        rig.start("b")
        rig.incoming("b")
        rig.controller.dispatch(CallEvent.Dismiss("a"))
        rig.controller.dispatch(CallEvent.Released("old"))
        assertEquals("a", rig.controller.state.attemptId)
        assertEquals(CallPhase.TERMINATING, rig.controller.state.phase)
        rig.controller.dispatch(CallEvent.Released("a"))
        rig.controller.dispatch(CallEvent.Released("a"))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.CLEANUP_END })
    }

    @Test fun cleanupFailureBlocksNewSetupAndCanRetryWithoutResendingHangup() {
        val scheduler = Scheduler()
        var fail = true
        val effects = mutableListOf<CallEffect>()
        lateinit var controller: CallController
        controller = CallController(scheduler) {
            effects.add(it)
            if (it.kind == CallEffectKind.CLEANUP_END) {
                if (fail) error("release failed")
                controller.dispatch(CallEvent.Released(it.id))
            }
        }
        controller.dispatch(CallEvent.Start("a", B, true))
        controller.dispatch(CallEvent.Accepted("a", B))
        controller.dispatch(CallEvent.End("a"))
        assertEquals(CallPhase.TERMINATING, controller.state.phase)
        assertTrue(controller.state.cleanupFailed)
        controller.dispatch(CallEvent.Start("b", B, true))
        assertEquals("a", controller.state.attemptId)
        fail = false
        controller.dispatch(CallEvent.RetryCleanup("a"))
        assertEquals(CallPhase.ENDED, controller.state.phase)
        assertEquals(1, effects.count { it.kind == CallEffectKind.SEND_CANCEL })
        assertEquals(2, effects.count { it.kind == CallEffectKind.CLEANUP_END })
    }

    @Test fun rejoinCleanupFailurePreventsAcceptanceAndHandshakeForReplacement() {
        val effects = mutableListOf<CallEffect>()
        val controller = CallController(Scheduler()) {
            effects.add(it)
            if (it.kind == CallEffectKind.CLEANUP_REJOIN) error("old resource still held")
        }
        controller.dispatch(CallEvent.Start("a", B, true))
        controller.dispatch(CallEvent.Accepted("a", B))
        controller.dispatch(CallEvent.Connecting("a"))
        controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 1000))
        effects.clear()
        controller.dispatch(CallEvent.Incoming("b", B, 2000))
        assertFalse(effects.any { it.kind == CallEffectKind.SEND_ACCEPT || it.kind == CallEffectKind.BEGIN_HANDSHAKE })
        assertEquals(CallPhase.TERMINATING, controller.state.phase)
        assertEquals(CallOutcome.FAILED, controller.state.outcome)
    }

    @Test fun securityFailureCleansUpAndRetainsReasonWithoutReactivatingMedia() {
        val rig = Rig()
        rig.setup()
        rig.controller.dispatch(CallEvent.Failed("a", CallOutcome.SECURITY_REJECTED, "Unsupported secure transport"))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
        assertEquals(CallOutcome.SECURITY_REJECTED, rig.controller.state.outcome)
        assertEquals("Unsupported secure transport", rig.controller.state.failureReason)
        assertEquals(1, rig.effects.count { it.kind == CallEffectKind.CLEANUP_END })
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 2000))
        assertEquals(CallPhase.ENDED, rig.controller.state.phase)
    }

    @Test fun wrappedLegacyMachineDoesNotCompeteWithOwnerDeadlines() {
        val scheduler = Scheduler()
        val legacy = CallStateMachine(scheduler = scheduler, ownsTimeouts = false)
        legacy.transitionTo(CallState.HANDSHAKE)
        legacy.transitionTo(CallState.CONNECTING)
        legacy.transitionTo(CallState.CONNECTED)
        legacy.transitionTo(CallState.RECONNECTING)
        assertTrue(scheduler.tasks.isEmpty())
    }

    @Test fun mediaConnectionCannotActivateBeforeVerifiedHandshakeProgress() {
        val rig = Rig()
        rig.setup()
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 2000))
        assertEquals(CallPhase.SETUP, rig.controller.state.phase)
        assertNull(rig.controller.state.startedAtMs)
        rig.controller.dispatch(CallEvent.Connecting("a"))
        rig.controller.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 3000))
        assertEquals(CallPhase.ACTIVE, rig.controller.state.phase)
        assertEquals(3000L, rig.controller.state.startedAtMs)
    }

    @Test fun failedHangupNotificationDoesNotPreventLocalCleanup() {
        val effects = mutableListOf<CallEffectKind>()
        lateinit var controller: CallController
        controller = CallController(Scheduler()) {
            effects.add(it.kind)
            if (it.kind == CallEffectKind.SEND_CANCEL) error("transport unavailable")
            if (it.kind == CallEffectKind.CLEANUP_END) controller.dispatch(CallEvent.Released(it.id))
        }
        controller.dispatch(CallEvent.Start("a", B, true))
        controller.dispatch(CallEvent.Accepted("a", B))
        controller.dispatch(CallEvent.End("a"))
        assertEquals(CallPhase.ENDED, controller.state.phase)
        assertEquals(1, effects.count { it == CallEffectKind.CLEANUP_END })
    }

    // Plan table 6.2, one test per column.

    @Test fun callsFromTheSamePhoneFollowTheTable() {
        for ((phase, id, expected) in listOf(
            Triple(CallPhase.IDLE, "n", CallPhase.INCOMING to CallEffectKind.RING),
            Triple(CallPhase.ENDED, "n", CallPhase.INCOMING to CallEffectKind.RING),
            Triple(CallPhase.INCOMING, "n", CallPhase.INCOMING to null),
            Triple(CallPhase.OUTGOING, "a", CallPhase.SETUP to CallEffectKind.SEND_ACCEPT),
            Triple(CallPhase.OUTGOING, "z", CallPhase.OUTGOING to CallEffectKind.SEND_DECLINE),
            Triple(CallPhase.SETUP, "n", CallPhase.SETUP to CallEffectKind.SEND_DECLINE),
            Triple(CallPhase.ACTIVE, "n", CallPhase.SETUP to CallEffectKind.SEND_ACCEPT),
            Triple(CallPhase.RECOVERING, "n", CallPhase.SETUP to CallEffectKind.SEND_ACCEPT),
            Triple(CallPhase.TERMINATING, "n", CallPhase.TERMINATING to CallEffectKind.SEND_DECLINE)
        )) {
            val rig = Rig(releaseImmediately = false)
            rig.reach(phase)
            rig.incoming(id, 5000)
            assertEquals("$phase", expected.first, rig.controller.state.phase)
            val declined = expected.second == CallEffectKind.SEND_DECLINE
            assertEquals("$phase", if (declined) "m" else id, rig.controller.state.attemptId)
            expected.second?.let { kind -> assertTrue("$phase", CallEffect(kind, id, B) in rig.effects) }
            assertFalse("$phase", rig.effects.any { it.kind == CallEffectKind.SEND_BUSY })
        }
    }

    @Test fun callsFromAnotherPhoneRingOnlyWhenThisPhoneIsFree() {
        for (phase in CallPhase.entries) for (id in listOf("a", "m", "z")) {
            val rig = Rig(releaseImmediately = false)
            rig.reach(phase)
            val before = rig.controller.state
            val timers = rig.scheduler.tasks.map { it.cancelled }
            rig.incoming(id, 5000, C)
            if (phase == CallPhase.IDLE || phase == CallPhase.ENDED) {
                assertEquals(CallPhase.INCOMING, rig.controller.state.phase)
                assertEquals(C, rig.controller.state.peer)
            } else {
                assertEquals("$phase must not change", before, rig.controller.state)
                assertEquals("$phase", listOf(CallEffect(CallEffectKind.SEND_BUSY, id, C)), rig.effects)
                assertEquals("$phase keeps its timers", timers, rig.scheduler.tasks.map { it.cancelled })
            }
        }
    }

    @Test fun anotherPhoneCannotAnswerDeclineCancelOrEndACallEvenWithItsId() {
        for (phase in CallPhase.entries) {
            val rig = Rig(releaseImmediately = false)
            rig.reach(phase)
            val before = rig.controller.state
            for (event in listOf(CallEvent.Accepted("m", C), CallEvent.Declined("m", C),
                CallEvent.Cancelled("m", C), CallEvent.Busy("m", C))) rig.controller.dispatch(event)
            assertEquals(before, rig.controller.state)
            assertTrue(rig.effects.isEmpty())
        }
    }

    @Test fun busyEndsOnlyTheOutgoingCallItAnswers() {
        for (phase in CallPhase.entries) {
            val rig = Rig(releaseImmediately = false)
            rig.reach(phase)
            val before = rig.controller.state
            rig.controller.dispatch(CallEvent.Busy("old", B))
            assertEquals(before, rig.controller.state)
            rig.controller.dispatch(CallEvent.Busy("m", B))
            if (phase == CallPhase.OUTGOING) {
                assertEquals(CallModel(peer = B, outcome = CallOutcome.BUSY), rig.controller.state)
                assertTrue(rig.effects.all { it.peer == B })
                assertFalse(rig.effects.any { it.kind == CallEffectKind.SEND_CANCEL })
            } else assertEquals(before, rig.controller.state)
        }
    }

    @Test fun threePhonesCallingInACircleAllGetBusyAndNobodyConnects() {
        val a = PeerKey.of(byteArrayOf(1))
        val rigs = listOf(a, B, C).associateWith { Rig() }
        val calls = listOf(a to B, B to C, C to a)
        for ((from, to) in calls) rigs.getValue(from).start("from-${from.encoded}", to)
        for ((from, to) in calls) rigs.getValue(to).incoming("from-${from.encoded}", 1000, from)
        for ((from, to) in calls) assertTrue(CallEffect(CallEffectKind.SEND_BUSY, "from-${from.encoded}", from) in rigs.getValue(to).effects)
        for ((from, to) in calls) rigs.getValue(from).controller.dispatch(CallEvent.Busy("from-${from.encoded}", to))
        for (rig in rigs.values) {
            assertEquals(CallOutcome.BUSY, rig.controller.state.outcome)
            assertFalse(rig.effects.any { it.kind == CallEffectKind.BEGIN_HANDSHAKE })
        }
    }

    @Test fun failingToAnswerAnotherPhoneNeverEndsTheCall() {
        val controller = CallController(Scheduler()) { if (it.kind == CallEffectKind.SEND_BUSY) error("cannot sign") }
        controller.dispatch(CallEvent.Start("m", B, true))
        controller.dispatch(CallEvent.Accepted("m", B))
        var renders = 0
        controller.observe { renders++ }
        val before = controller.state
        controller.dispatch(CallEvent.Incoming("n", C, 2000))
        assertEquals(before, controller.state)
        assertEquals("Nothing changed, so nothing is drawn again", 1, renders)
    }
}
