package com.directvc.media

import com.directvc.media.QualityRung.*
import com.directvc.media.VideoQualityMode.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CallVideoQualityTest {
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
