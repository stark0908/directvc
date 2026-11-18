package com.directvc.media

import com.directvc.media.QualityRung.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LadderControllerTest {
    private class Call(initial: QualityRung = P720_30, ceiling: QualityRung = P720_30) {
        var now = 0L
        val ladder = LadderController(ceiling, { now }, initial)

        fun sample(kbps: Int?, connected: Boolean = true): LadderDecision {
            now += 1_000L
            return ladder.sample(kbps, connected)
        }

        fun repeatSamples(seconds: Int, kbps: Int) = List(seconds) { sample(kbps).rung }
    }

    @Test fun nonEmergencyDipsUpToNineSecondsKeepTheCurrentResolution() {
        for (top in listOf(P720_30, P540_30)) {
            val call = Call(top, top)
            assertEquals(List(9) { top }, call.repeatSamples(9, 449))
            assertEquals(top, call.sample(450).rung)
            assertEquals(List(9) { top }, call.repeatSamples(9, 300))
            assertEquals(LadderDecision(P270_30, QualityReason.NETWORK, 3), call.sample(200))
            assertEquals(List(12) { P270_30 }, call.repeatSamples(12, 200))
        }
    }

    @Test fun fiveEmergencySamplesDropToTheFloorAndFourDoNot() {
        for (initial in listOf(P720_30, P540_30, P270_30)) {
            val call = Call(initial)
            assertEquals(List(4) { initial }, call.repeatSamples(4, 199))
            assertEquals(LadderDecision(P144_15, QualityReason.NETWORK, 3), call.sample(199))
            assertEquals(List(10) { P144_15 }, call.repeatSamples(10, 0))
        }
    }

    @Test fun ordinaryDropUsesTheLowWindowAverageToChooseBetween270pAnd144p() {
        val call = Call()
        repeat(2) {
            assertEquals(List(4) { P720_30 }, call.repeatSamples(4, 100))
            assertEquals(if (it == 0) P720_30 else P144_15, call.sample(300).rung)
        }
    }

    @Test fun fhdAlwaysDropsTo540pFirstAndStartsAFreshWindowThere() {
        for ((bandwidth, wait) in listOf(800 to 10, 100 to 5)) {
            val call = Call(P1080_30, P1080_30)
            assertEquals(List(wait - 1) { P1080_30 }, call.repeatSamples(wait - 1, bandwidth))
            assertEquals(P540_30, call.sample(bandwidth).rung)
            assertEquals(List(4) { P540_30 }, call.repeatSamples(4, 100))
            assertEquals(P144_15, call.sample(100).rung)
        }
    }

    @Test fun recoveryJumpsToTheHighestRungSupportedForThreeFreshSamples() {
        val full = Call(P144_15, P1080_30)
        assertEquals(List(2) { P144_15 }, full.repeatSamples(2, 2_500))
        assertEquals(P1080_30, full.sample(2_500).rung)

        val partial = Call(P144_15, P1080_30)
        partial.sample(2_500)
        partial.sample(600)
        assertEquals(P540_30, partial.sample(2_500).rung)
        assertEquals(List(2) { P540_30 }, partial.repeatSamples(2, 999))
        assertEquals(P540_30, partial.sample(999).rung)
        assertEquals(List(2) { P540_30 }, partial.repeatSamples(2, 1_000))
        assertEquals(P720_30, partial.sample(1_000).rung)
    }

    @Test fun bouncingWithinAMinuteDoublesDelayUpToTwelveAndCalmResetsIt() {
        val call = Call(P270_30)
        call.repeatSamples(3, 1_000)
        assertEquals(P720_30, call.ladder.decision.rung)
        call.repeatSamples(45, 1_000)
        call.repeatSamples(10, 300)
        assertEquals(6, call.ladder.decision.climbWaitSeconds)
        assertEquals(List(5) { P270_30 }, call.repeatSamples(5, 1_000))
        assertEquals(P720_30, call.sample(1_000).rung)
        call.repeatSamples(10, 300)
        assertEquals(12, call.ladder.decision.climbWaitSeconds)
        assertEquals(List(11) { P270_30 }, call.repeatSamples(11, 1_000))
        assertEquals(P720_30, call.sample(1_000).rung)
        call.repeatSamples(10, 300)
        assertEquals(12, call.ladder.decision.climbWaitSeconds)
        call.repeatSamples(59, 300)
        assertEquals(12, call.ladder.decision.climbWaitSeconds)
        assertEquals(3, call.sample(300).climbWaitSeconds)
    }

    @Test fun reconnectGapsAndDuplicateTimestampsRequireFreshSamples() {
        val call = Call(P270_30)
        call.sample(1_000)
        repeat(5) { assertEquals(P270_30, call.ladder.sample(1_000, connected = true).rung) }
        call.sample(1_000)
        call.now += 1_000L // The next sample arrives exactly two seconds after the last.
        assertEquals(P270_30, call.sample(1_000).rung)
        call.sample(1_000, connected = false)
        assertEquals(List(2) { P270_30 }, call.repeatSamples(2, 1_000))
        assertEquals(P720_30, call.sample(1_000).rung)
        call.repeatSamples(9, 300)
        call.sample(null)
        assertEquals(List(9) { P720_30 }, call.repeatSamples(9, 300))
        assertEquals(P270_30, call.sample(300).rung)
    }

    @Test fun ceilingClampsImmediatelyAndReleaseRequiresFreshSamples() {
        val call = Call()
        assertEquals(LadderDecision(P540_30, QualityReason.HEAT, 3), call.ladder.setCeiling(P540_30, QualityReason.HEAT))
        call.ladder.setCeiling(P720_30, QualityReason.HEAT)
        assertEquals(List(2) { P540_30 }, call.repeatSamples(2, 2_500))
        assertEquals(P720_30, call.sample(2_500).rung)
        assertEquals(P270_30, call.ladder.setCeiling(P270_30, QualityReason.MODE).rung)
        assertEquals(P270_30, call.sample(2_500).rung)
    }

    @Test fun noisyInputKeepsTheFloorAndAtLeastThreeSecondsBetweenClimbs() {
        val call = Call()
        val random = Random(42)
        var lastClimb = -3
        var previous = P720_30
        repeat(1_000) { tick ->
            val rung = call.sample(random.nextInt(0, 3_000)).rung
            assertTrue(rung in P144_15..P720_30)
            if (rung > previous) {
                assertTrue(tick - lastClimb >= 3)
                lastClimb = tick
            }
            previous = rung
        }
        call.repeatSamples(5, 0)
        assertEquals(P144_15, call.ladder.decision.rung)
    }
}
