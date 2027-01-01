package com.directvc.media

import com.directvc.media.QualityRung.*
import com.directvc.media.VideoQualityMode.*
import com.directvc.testing.assertEquals
import kotlin.test.Test

class LadderControllerTest {
    private class Call(mode: VideoQualityMode = HD, initial: QualityRung = QualityLadder.top(mode)) {
        var now = 0L
        val ladder = LadderController(mode, { now }, initial)

        fun sample(kbps: Int?, elapsedMs: Long = 1_000L, connected: Boolean = true): LadderDecision {
            now += elapsedMs
            return ladder.sample(kbps, connected)
        }

        fun hold(seconds: Int, kbps: Int) = List(seconds) { sample(kbps).rung }
    }

    @Test fun oneGoodSampleDoesNotEraseTheRollingDropAverage() {
        for (occasional in listOf(451, 901)) {
            val call = Call()
            call.sample(350, elapsedMs = 0)
            repeat(9) { index ->
                val estimate = if (index == 8) occasional else 350
                assertEquals(P720_30, call.sample(estimate).rung)
            }
            assertEquals(LadderDecision(P360_30, QualityReason.NETWORK, 5), call.sample(350))
        }
    }

    @Test fun aShortDipWithEnoughBandwidthAcrossTheWholeWindowKeepsTheRung() {
        val call = Call()
        call.sample(1_200, elapsedMs = 0)
        call.hold(10, 1_200)
        call.sample(400)
        assertEquals(List(7) { P720_30 }, call.hold(7, 400))
        assertEquals(P720_30, call.sample(1_200).rung)
        assertEquals(List(10) { P720_30 }, call.hold(10, 1_200))
    }

    @Test fun dropAveragesWeightIrregularSamplesByElapsedTime() {
        val call = Call()
        call.sample(200, elapsedMs = 0)
        call.sample(700, elapsedMs = 1_900)
        call.sample(450, elapsedMs = 200)
        assertEquals(List(7) { P720_30 }, call.hold(7, 450))
        // Arithmetic sample mean is 450, but the 200 kbps estimate lasted longer than the 700 kbps one.
        assertEquals(P720_30, call.sample(450, elapsedMs = 899).rung)
        assertEquals(P360_30, call.sample(450, elapsedMs = 1).rung)
    }

    @Test fun dropDecisionsUseTheCurrentModesThresholdForTheSameRung() {
        fun decision(mode: VideoQualityMode, rung: QualityRung, estimate: Int): QualityRung {
            val call = Call(mode, rung)
            call.sample(estimate, elapsedMs = 0)
            assertEquals(List(9) { rung }, call.hold(9, estimate))
            return call.sample(estimate).rung
        }

        assertEquals(P540_30, decision(SD, P540_30, 350))
        assertEquals(P270_30, decision(SD, P540_30, 290))
        assertEquals(P270_30, decision(FHD, P540_30, 390))
        assertEquals(P720_30, decision(HD, P720_30, 500))
        assertEquals(P360_30, decision(HD, P720_30, 440))
    }

    @Test fun sustainedWeakBandwidthDropsOneStepAlongEachModePath() {
        val paths = mapOf(
            FHD to listOf(P1080_30, P540_30, P270_30, P144_15),
            HD to listOf(P720_30, P360_30, P144_15),
            SD to listOf(P540_30, P270_30, P144_15)
        )
        for ((mode, path) in paths) {
            val call = Call(mode)
            call.sample(125, elapsedMs = 0)
            for ((current, next) in path.zipWithNext()) {
                assertEquals(List(9) { current }, call.hold(9, 125))
                assertEquals(next, call.sample(125).rung)
            }
            assertEquals(List(10) { P144_15 }, call.hold(10, 125))
        }
    }

    @Test fun emergencySkipsEveryIntermediateStepAfterFiveRealSeconds() {
        val call = Call(FHD)
        call.sample(119, elapsedMs = 0)
        assertEquals(List(4) { P1080_30 }, call.hold(4, 119))
        assertEquals(P1080_30, call.sample(119, elapsedMs = 999).rung)
        assertEquals(P144_15, call.sample(119, elapsedMs = 1).rung)

        val boundary = Call(FHD)
        boundary.sample(120, elapsedMs = 0)
        assertEquals(List(5) { P1080_30 }, boundary.hold(5, 120))
    }

    @Test fun fiveSecondsAtTheTopLevelJumpFromAnyLowerRungToTheTop() {
        val levels = mapOf(FHD to 3_000, HD to 1_000, SD to 800)
        for ((mode, level) in levels) {
            val path = QualityLadder.pathFor(mode)
            for (initial in path.descending.drop(1)) {
                val call = Call(mode, initial)
                call.sample(level, elapsedMs = 0)
                assertEquals(List(4) { initial }, call.hold(4, level))
                assertEquals(path.top, call.sample(level).rung)

                val below = Call(mode, initial)
                below.sample(level - 1, elapsedMs = 0)
                assertEquals(List(5) { initial }, below.hold(5, level - 1))
            }
        }
    }

    @Test fun tenSecondsAtTheMediumLevelOnlyAllowAnExitFromTheFloor() {
        val levels = mapOf(FHD to (1_000 to P540_30), HD to (600 to P360_30), SD to (400 to P270_30))
        for ((mode, recovery) in levels) {
            val (level, bad) = recovery
            val call = Call(mode, P144_15)
            call.sample(level, elapsedMs = 0)
            assertEquals(List(9) { P144_15 }, call.hold(9, level))
            assertEquals(bad, call.sample(level).rung)
            assertEquals(List(20) { bad }, call.hold(20, level))

            val below = Call(mode, P144_15)
            below.sample(level - 1, elapsedMs = 0)
            assertEquals(List(10) { P144_15 }, below.hold(10, level - 1))
        }
        val fhd = Call(FHD, P270_30)
        fhd.sample(1_000, elapsedMs = 0)
        assertEquals(List(15) { P270_30 }, fhd.hold(15, 1_000))
    }

    @Test fun underHeatTheFloorCanExitToTheBadStepAndTheTopWaitsForCooling() {
        val call = Call(FHD, P144_15)
        call.ladder.setCeiling(FHD, thermalLimited = true, cause = QualityReason.HEAT)
        call.sample(3_000, elapsedMs = 0)
        assertEquals(List(9) { P144_15 }, call.hold(9, 3_000))
        assertEquals(P540_30, call.sample(3_000).rung)
        assertEquals(List(10) { P540_30 }, call.hold(10, 3_000))
        call.ladder.setCeiling(FHD, thermalLimited = false, cause = QualityReason.HEAT)
        call.sample(3_000)
        assertEquals(List(4) { P540_30 }, call.hold(4, 3_000))
        assertEquals(P1080_30, call.sample(3_000).rung)
    }

    @Test fun bouncingDoublesTheWaitToTwentyAndSixtyCalmSecondsResetIt() {
        val call = Call(HD, P360_30)
        call.sample(1_000, elapsedMs = 0)
        call.hold(5, 1_000)
        assertEquals(P720_30, call.ladder.decision.rung)
        call.hold(45, 1_000)
        call.sample(350)
        call.hold(10, 350)
        assertEquals(LadderDecision(P360_30, QualityReason.NETWORK, 10), call.ladder.decision)

        call.sample(1_000)
        assertEquals(List(9) { P360_30 }, call.hold(9, 1_000))
        assertEquals(P720_30, call.sample(1_000).rung)
        call.sample(119)
        call.hold(5, 119)
        assertEquals(LadderDecision(P144_15, QualityReason.NETWORK, 20), call.ladder.decision)

        call.sample(600)
        assertEquals(List(18) { P144_15 }, call.hold(18, 600))
        assertEquals(P360_30, call.sample(600).rung)
        call.sample(119)
        call.hold(5, 119)
        assertEquals(LadderDecision(P144_15, QualityReason.NETWORK, 20), call.ladder.decision)
        assertEquals(20, call.sample(119, elapsedMs = 60_000).climbWaitSeconds)
        call.hold(59, 119)
        assertEquals(20, call.ladder.decision.climbWaitSeconds)
        assertEquals(5, call.sample(119).climbWaitSeconds)
    }

    @Test fun gapsPausesAndDuplicatesCannotCompleteAnOldWindow() {
        val call = Call(HD, P360_30)
        call.sample(1_500, elapsedMs = 0)
        call.hold(4, 1_500)
        repeat(5) { assertEquals(P360_30, call.sample(1_500, elapsedMs = 0).rung) }
        assertEquals(P360_30, call.sample(1_500, elapsedMs = 2_000).rung)
        call.hold(4, 1_500)
        call.sample(1_500, connected = false)
        call.sample(1_500)
        call.hold(4, 1_500)
        call.ladder.pause()
        call.sample(1_500)
        assertEquals(List(4) { P360_30 }, call.hold(4, 1_500))
        assertEquals(P720_30, call.sample(1_500).rung)
    }
}
