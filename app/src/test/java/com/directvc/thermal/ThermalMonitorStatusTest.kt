package com.directvc.thermal

import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.Executor

@Implements(PowerManager::class)
class ShadowThermalStatusSource {
    var status = PowerManager.THERMAL_STATUS_MODERATE
    private var registration: Pair<Executor, PowerManager.OnThermalStatusChangedListener>? = null

    @Implementation fun getCurrentThermalStatus() = status

    @Implementation
    fun addThermalStatusListener(executor: Executor, listener: PowerManager.OnThermalStatusChangedListener) {
        registration = executor to listener
    }

    @Implementation
    fun removeThermalStatusListener(listener: PowerManager.OnThermalStatusChangedListener) {
        if (registration?.second === listener) registration = null
    }

    fun changeStatus(status: Int) {
        this.status = status
        registration?.let { (executor, listener) -> executor.execute { listener.onThermalStatusChanged(status) } }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowThermalStatusSource::class])
class ThermalMonitorStatusTest {
    @Test fun statusTracksThePlatformAndClearsOnStop() {
        val application = RuntimeEnvironment.getApplication()
        val platform = Shadow.extract<ShadowThermalStatusSource>(application.getSystemService(PowerManager::class.java))
        val transitions = mutableListOf<Boolean>()
        val monitor = ThermalMonitor(application, { transitions += it }, Handler(Looper.getMainLooper()))
        val looper = shadowOf(Looper.getMainLooper())
        assertNull(monitor.lastStatus)
        monitor.start()
        assertEquals(PowerManager.THERMAL_STATUS_MODERATE, monitor.lastStatus)
        assertEquals(emptyList<Boolean>(), transitions)

        platform.changeStatus(PowerManager.THERMAL_STATUS_SEVERE)
        looper.idle()
        assertEquals(PowerManager.THERMAL_STATUS_SEVERE, monitor.lastStatus)
        platform.changeStatus(PowerManager.THERMAL_STATUS_MODERATE)
        looper.idle()
        assertEquals(PowerManager.THERMAL_STATUS_MODERATE, monitor.lastStatus)
        assertEquals(listOf(true, false), transitions)

        platform.changeStatus(PowerManager.THERMAL_STATUS_SEVERE)
        monitor.stop()
        looper.idle()
        assertNull(monitor.lastStatus)
        assertEquals(listOf(true, false), transitions)
    }
}
