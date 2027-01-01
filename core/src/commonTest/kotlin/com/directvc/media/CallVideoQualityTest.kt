package com.directvc.media

import com.directvc.media.QualityRung.*
import com.directvc.media.VideoQualityMode.*
import com.directvc.testing.assertEquals
import com.directvc.testing.assertNull
import kotlin.test.Test

class CallVideoQualityTest {
    @Test fun onlyTheFirstEngineGetsAStartingBitrateHint() {
        val quality = CallVideoQuality(HD) { 0L }
        assertEquals(2_500_000, quality.takeStartHint { 2_500_000 })
        assertNull(quality.takeStartHint { error("A replacement engine must not request another hint") })
    }

    @Test fun debugCapsApplyToTheLadderAndForcedRungsRespectThePathAndHeatCeiling() {
        val quality = CallVideoQuality(HD) { 0L }
        val controls = CameraQualityTestControls.parse("cap_kbps=200\nrung=1080p30\nthermal=on")
        quality.setTestControls(controls)
        assertEquals(P360_30, quality.outputRung)
        repeat(11) { quality.sample(6_000, true, it * 1_000L) }
        assertEquals(P144_15, quality.decision.rung)
        assertEquals(P360_30, quality.outputRung)
        quality.setTestControls(CameraQualityTestControls())
        assertEquals(P144_15, quality.outputRung)
        val forced360p = CameraQualityTestControls.parse("rung=360p30")
        assertEquals(P360_30, forced360p.forcedRung)
        quality.setTestControls(forced360p)
        assertEquals(P360_30, quality.outputRung)
        quality.setLocalMode(FHD)
        quality.setRemoteMode(FHD)
        assertEquals(P270_30, quality.outputRung)
        assertEquals(CameraQualityTestControls(), CameraQualityTestControls.parse("cap_kbps=-4\nrung=720p24\nthermal=other"))
        assertEquals(P144_15, CameraQualityTestControls.parse("rung=144p15").forcedRung)
    }

    @Test fun theFirstFhdConfirmationRaisesTheRungImmediately() {
        val quality = CallVideoQuality(FHD) { 0L }
        assertEquals(HD, quality.effectiveMode)
        assertEquals(P720_30, quality.outputRung)
        quality.sample(2_000, true)
        quality.setRemoteMode(FHD)
        assertEquals(FHD, quality.effectiveMode)
        assertEquals(LadderDecision(P1080_30, QualityReason.MODE, 5), quality.decision)
        assertEquals(P1080_30, quality.sample(2_000, true, 1_000).rung)
    }

    @Test fun aModeReductionFitsTheCurrentRungToTheNewPath() {
        val quality = CallVideoQuality(FHD) { 0L }
        quality.setRemoteMode(FHD)
        repeat(11) { quality.sample(800, true, it * 1_000L) }
        assertEquals(P540_30, quality.outputRung)
        quality.setRemoteMode(HD)
        assertEquals(P360_30, quality.outputRung)
        quality.setRemoteMode(SD)
        assertEquals(P270_30, quality.outputRung)
    }

    @Test fun heatClampsToEachModesBadStepAndRecoveryNeedsFreshStats() {
        for ((mode, cap) in listOf(SD to P270_30, HD to P360_30, FHD to P540_30)) {
            val quality = CallVideoQuality(mode) { 0L }
            quality.setRemoteMode(mode)
            assertEquals(QualityLadder.top(mode), quality.outputRung)
            quality.setThermalLimited(true)
            assertEquals(cap, quality.outputRung)
            assertEquals(QualityReason.HEAT, quality.decision.reason)
            assertEquals(30, quality.outputRung.fps)
            quality.sample(3_000, true, 0L)
            quality.setThermalLimited(false)
            assertEquals(cap, quality.outputRung)
            repeat(5) { assertEquals(cap, quality.sample(3_000, true, 1_000L + it * 1_000L).rung) }
            assertEquals(QualityLadder.top(mode), quality.sample(3_000, true, 6_000L).rung)
        }
    }
}
