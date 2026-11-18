package com.directvc.media

import com.directvc.media.QualityRung.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LadderControllerTest {
    private class Call(initial: QualityRung = P720_30) {
        var now = 0L
        val ladder = LadderController(P720_30, { now }, initial)

        fun sample(kbps: Int?, qp: Double? = null, connected: Boolean = true): LadderDecision {
            now += 1_000L
            return ladder.sample(kbps, qp, connected)
        }

        fun repeatSamples(seconds: Int, kbps: Int, qp: Double? = null) {
            repeat(seconds) { sample(kbps, qp) }
        }
    }

    @Test fun dipUsesThreeConsecutiveSamplesAndJumpsToTheirAverage() {
        for ((bandwidth, target) in listOf(500 to P270_30, 549 to P270_30, 550 to P360_30)) {
            val call = Call()
            repeat(2) { assertEquals(P720_30, call.sample(bandwidth).rung) }
            assertEquals(P720_30, call.sample(1_500).rung)
            assertEquals(P720_30, call.sample(bandwidth - 5).rung)
            assertEquals(P720_30, call.sample(bandwidth + 5).rung)
            assertEquals(target, call.sample(bandwidth).rung)
        }
    }

    @Test fun recoveryStaysOneRungBelowSupportForTheFirstWindow() {
        val full = Call(P360_30)
        full.repeatSamples(2, 2_500)
        assertEquals(P360_30, full.ladder.decision.rung)
        assertEquals(P540_30, full.sample(2_500).rung)
        full.repeatSamples(2, 2_500)
        assertEquals(P720_30, full.sample(2_500).rung)

        val partial = Call(P360_30)
        partial.repeatSamples(3, 1_000)
        assertEquals(P360_30, partial.ladder.decision.rung)
        partial.repeatSamples(3, 1_000)
        assertEquals(P540_30, partial.ladder.decision.rung)
        partial.repeatSamples(12, 1_000)
        assertEquals(P540_30, partial.ladder.decision.rung)
    }

    @Test fun bouncingDoublesDelayAndSixtyCalmSecondsResetIt() {
        val call = Call(P360_30)
        call.repeatSamples(3, 2_500)
        assertEquals(P540_30, call.ladder.decision.rung)
        call.repeatSamples(3, 550)
        assertEquals(6, call.ladder.decision.climbWaitSeconds)
        call.repeatSamples(5, 2_500)
        assertEquals(P360_30, call.ladder.decision.rung)
        assertEquals(P540_30, call.sample(2_500).rung)
        call.repeatSamples(3, 550)
        assertEquals(12, call.ladder.decision.climbWaitSeconds)
        call.repeatSamples(59, 550)
        assertEquals(12, call.ladder.decision.climbWaitSeconds)
        assertEquals(3, call.sample(550).climbWaitSeconds)
    }

    @Test fun anInterruptedRecoveryRestartsTheCautiousClimb() {
        val call = Call(P360_30)
        call.repeatSamples(3, 1_000)
        assertEquals(P360_30, call.ladder.decision.rung)
        assertEquals(P360_30, call.sample(550).rung)

        call.repeatSamples(5, 1_000)
        assertEquals(P360_30, call.ladder.decision.rung)
        assertEquals(P540_30, call.sample(1_000).rung)
    }

    @Test fun missingQpBreaksAStreakAndHighQpBlocksReturningForThirtyValidSeconds() {
        val call = Call()
        call.repeatSamples(4, 2_500, 36.0)
        assertEquals(P720_30, call.sample(2_500, -1.0).rung)
        call.repeatSamples(4, 2_500, 36.0)
        assertEquals(P720_30, call.ladder.decision.rung)
        assertEquals(LadderDecision(P540_30, QualityReason.QP, 3), call.sample(2_500, 36.0))
        call.repeatSamples(29, 2_500)
        assertEquals(P540_30, call.ladder.decision.rung)
        call.now += 40_000L
        call.sample(null, connected = false)
        assertEquals(P540_30, call.ladder.decision.rung)
        call.repeatSamples(5, 2_500)
        assertEquals(P540_30, call.ladder.decision.rung)
        assertEquals(P720_30, call.sample(2_500).rung)
    }

    @Test fun gapsReconnectAndDuplicateTimestampsCannotCompleteAClimb() {
        val call = Call(P360_30)
        call.sample(2_500)
        repeat(5) { assertEquals(P360_30, call.ladder.sample(2_500, null, connected = true).rung) }
        call.sample(2_500)
        call.now += 10_000L
        assertEquals(P360_30, call.sample(2_500).rung)
        call.sample(2_500, connected = false)
        call.repeatSamples(2, 2_500)
        assertEquals(P360_30, call.ladder.decision.rung)
        assertEquals(P540_30, call.sample(2_500).rung)
    }

    @Test fun ceilingClampsImmediatelyAndReleaseRequiresFreshSamples() {
        val call = Call()
        assertEquals(LadderDecision(P360_30, QualityReason.HEAT, 3), call.ladder.setCeiling(P360_30, QualityReason.HEAT))
        call.ladder.setCeiling(P720_30, QualityReason.HEAT)
        call.repeatSamples(2, 2_500)
        assertEquals(P360_30, call.ladder.decision.rung)
        assertEquals(P270_30, call.ladder.setCeiling(P270_30, QualityReason.MODE).rung)
        assertEquals(P270_30, call.sample(2_500).rung)
    }

    @Test fun noisyInputKeepsTheFloorAndAtLeastThreeSecondsBetweenClimbs() {
        val call = Call()
        val random = Random(42)
        var lastClimb = -3
        var previous = P720_30
        repeat(1_000) { tick ->
            val rung = call.sample(random.nextInt(0, 3_000), random.nextDouble(25.0, 40.0)).rung
            assertTrue(rung in P144_15..P720_30)
            if (rung > previous) {
                assertTrue(tick - lastClimb >= 3)
                lastClimb = tick
            }
            previous = rung
        }
        call.repeatSamples(3, 0, 40.0)
        assertEquals(P144_15, call.ladder.decision.rung)
    }
}
