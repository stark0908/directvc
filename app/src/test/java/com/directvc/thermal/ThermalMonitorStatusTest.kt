package com.directvc.thermal

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThermalMonitorStatusTest {
    private val listener = object : ThermalListener {
        override fun onThermalMitigationRequired(scaleDownTo720p: Boolean, targetFps: Int) {}
        override fun onThermalNormalized() {}
    }

    @Test
    fun lastStatusFollowsEvaluationsAndClearsOnStop() {
        val monitor = ThermalMonitor(RuntimeEnvironment.getApplication(), listener)
        assertNull(monitor.lastStatus)
        monitor.start()
        monitor.evaluateThermalState(PowerManager.THERMAL_STATUS_MODERATE, 0.5f)
        assertEquals(PowerManager.THERMAL_STATUS_MODERATE, monitor.lastStatus)
        monitor.onThermalStatusChanged(PowerManager.THERMAL_STATUS_LIGHT)
        assertEquals(PowerManager.THERMAL_STATUS_LIGHT, monitor.lastStatus)
        monitor.stop()
        assertNull(monitor.lastStatus)
    }
}
