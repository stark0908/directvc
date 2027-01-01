package com.directvc.thermal

import android.content.Context
import android.os.Handler
import android.os.PowerManager
import com.directvc.app.CallHeat
import com.directvc.app.ThermalListener
import com.directvc.log.DeviceLog
import java.util.concurrent.Executor

internal class ThermalLimit {
    private var limited = false

    fun update(status: Int): Boolean? {
        val next = status >= PowerManager.THERMAL_STATUS_SEVERE
        if (next == limited) return null
        limited = next
        return next
    }
}

/** Publishes thermal transitions on the call handler for the current registration. */
class ThermalMonitor(context: Context, private val listener: ThermalListener, private val handler: Handler) : CallHeat {
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var platformListener: PowerManager.OnThermalStatusChangedListener? = null

    /** Latest thermal status seen, for the diagnostics screen; null while stopped. */
    @Volatile override var lastStatus: Int? = null
        private set

    override fun start() {
        val manager = powerManager ?: return
        if (platformListener != null) return
        val limit = ThermalLimit()
        lateinit var observer: PowerManager.OnThermalStatusChangedListener
        observer = PowerManager.OnThermalStatusChangedListener { status ->
            if (platformListener === observer) {
                lastStatus = status
                limit.update(status)?.let(listener::onThermalLimitChanged)
            }
        }
        platformListener = observer
        try {
            manager.addThermalStatusListener(Executor { handler.post(it) }, observer)
        } catch (e: Exception) {
            platformListener = null
            DeviceLog.logError("ThermalMonitor", e.javaClass.simpleName)
            return
        }
        try {
            observer.onThermalStatusChanged(manager.currentThermalStatus)
        } catch (e: Exception) {
            DeviceLog.logError("ThermalMonitor", e.javaClass.simpleName)
        }
    }

    override fun stop() {
        lastStatus = null
        val observer = platformListener ?: return
        platformListener = null
        try {
            powerManager?.removeThermalStatusListener(observer)
        } catch (e: Exception) {
            DeviceLog.logError("ThermalMonitor", e.javaClass.simpleName)
        }
    }
}
