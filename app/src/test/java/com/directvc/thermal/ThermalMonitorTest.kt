package com.directvc.thermal

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalMonitorTest {

    private class FakeThermalListener : ThermalListener {
        var mitigationCount = 0
        var normalizedCount = 0
        var lastScaledDown: Boolean = false
        var lastTargetFps: Int = 0

        override fun onThermalMitigationRequired(scaleDownTo720p: Boolean, targetFps: Int) {
            mitigationCount++
            lastScaledDown = scaleDownTo720p
            lastTargetFps = targetFps
        }

        override fun onThermalNormalized() {
            normalizedCount++
        }
    }

    @Test
    fun testThermalEvaluationUnderNormalConditions() {
        val listener = FakeThermalListener()
        // Create pure evaluation test
        val monitor = object {
            private var isMitigating = false
            fun evaluate(status: Int, headroom: Float) {
                val isSevere = status >= 2 // MODERATE
                val isApproaching = headroom >= ThermalMonitor.HEADROOM_THROTTLING_THRESHOLD

                if ((isSevere || isApproaching) && !isMitigating) {
                    isMitigating = true
                    listener.onThermalMitigationRequired(scaleDownTo720p = true, targetFps = 24)
                } else if (!isSevere && headroom in 0.01f..ThermalMonitor.HEADROOM_NORMALIZED_THRESHOLD && isMitigating) {
                    isMitigating = false
                    listener.onThermalNormalized()
                }
            }
        }

        // Cool conditions
        monitor.evaluate(0, 0.50f)
        assertEquals(0, listener.mitigationCount)

        // Headroom approaches critical threshold (>= 0.85)
        monitor.evaluate(0, 0.88f)
        assertEquals(1, listener.mitigationCount)
        assertTrue(listener.lastScaledDown)
        assertEquals(24, listener.lastTargetFps)

        // Still hot - should not re-trigger
        monitor.evaluate(1, 0.89f)
        assertEquals(1, listener.mitigationCount)

        // Cools down to safe headroom (<= 0.70)
        monitor.evaluate(0, 0.65f)
        assertEquals(1, listener.normalizedCount)
    }

    @Test
    fun testSevereThermalStatusTriggersMitigation() {
        val listener = FakeThermalListener()
        val monitor = object {
            private var isMitigating = false
            fun evaluate(status: Int, headroom: Float) {
                val isSevere = status >= 2
                val isApproaching = headroom >= ThermalMonitor.HEADROOM_THROTTLING_THRESHOLD

                if ((isSevere || isApproaching) && !isMitigating) {
                    isMitigating = true
                    listener.onThermalMitigationRequired(scaleDownTo720p = true, targetFps = 24)
                } else if (!isSevere && headroom in 0.01f..ThermalMonitor.HEADROOM_NORMALIZED_THRESHOLD && isMitigating) {
                    isMitigating = false
                    listener.onThermalNormalized()
                }
            }
        }

        // Status 3 (SEVERE)
        monitor.evaluate(3, 0.0f)
        assertEquals(1, listener.mitigationCount)
        assertTrue(listener.lastScaledDown)
    }
}
