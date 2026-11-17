package com.directvc.media

import com.directvc.media.QualityRung.*
import com.directvc.media.VideoQualityMode.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallVideoQualityTest {
    @Test fun onlyTheFirstEngineGetsAStartingBitrateHint() {
        val quality = CallVideoQuality(HD) { 0L }
        assertEquals(2_500_000, quality.takeStartHint { 2_500_000 })
        assertNull(quality.takeStartHint { error("A replacement engine must not request another hint") })
    }

    @Test fun debugControlsUseTheLadderAndRespectModeAndHeatCeilings() {
        val quality = CallVideoQuality(HD) { 0L }
        val controls = CameraQualityTestControls.parse("cap_kbps=500\nrung=1080p30\nthermal=on")
        quality.setTestControls(controls)
        assertEquals(P540_30, quality.outputRung)
        repeat(3) { quality.sample(6_000, 40.0, true, (it + 1) * 1_000L) }
        assertEquals(P270_30, quality.decision.rung)
        assertEquals(P540_30, quality.outputRung)
        quality.setTestControls(CameraQualityTestControls())
        assertEquals(P270_30, quality.outputRung)
        assertEquals(CameraQualityTestControls(), CameraQualityTestControls.parse("cap_kbps=-4\nrung=720p24\nthermal=other"))
    }

    @Test fun heatClampsImmediatelyThenCoolingWaitsForTheClimb() {
        var now = 0L
        val quality = CallVideoQuality(HD) { now }
        assertEquals(P720_30, quality.decision.rung)
        quality.setThermalLimited(true)
        assertEquals(P540_30, quality.decision.rung)
        quality.setThermalLimited(false)
        assertEquals(P540_30, quality.decision.rung)
        repeat(5) {
            now += 1_000
            assertEquals(P540_30, quality.sample(2_500, null, true).rung)
        }
        now += 1_000
        assertEquals(P720_30, quality.sample(2_500, null, true).rung)
        quality.setThermalLimited(true)
        assertEquals(P540_30, quality.decision.rung)
        quality.setRemoteMode(SD)
        assertEquals(SD, quality.effectiveMode)
        assertEquals(P360_30, quality.decision.rung)
    }
}
