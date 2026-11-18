package com.directvc.thermal

import android.os.PowerManager.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThermalMonitorTest {
    @Test fun moderateAndLightDoNotTriggerMitigation() {
        val limit = ThermalLimit()
        repeat(5) {
            assertNull(limit.update(THERMAL_STATUS_LIGHT))
            assertNull(limit.update(THERMAL_STATUS_MODERATE))
        }
    }

    @Test fun severeTriggersOnceAndModerateReleasesIt() {
        val limit = ThermalLimit()
        assertEquals(true, limit.update(THERMAL_STATUS_SEVERE))
        assertNull(limit.update(THERMAL_STATUS_CRITICAL))
        assertNull(limit.update(THERMAL_STATUS_SEVERE))
        assertEquals(false, limit.update(THERMAL_STATUS_MODERATE))
        assertNull(limit.update(THERMAL_STATUS_LIGHT))
        assertEquals(true, limit.update(THERMAL_STATUS_SEVERE))
        assertEquals(false, limit.update(THERMAL_STATUS_NONE))
    }
}
