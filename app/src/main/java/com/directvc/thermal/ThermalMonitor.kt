package com.directvc.thermal

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.PowerManager

interface ThermalListener {
    fun onThermalMitigationRequired(scaleDownTo720p: Boolean, targetFps: Int)
    fun onThermalNormalized()
}

/**
 * Section 6.2: Dynamic Thermal Headroom Monitoring:
 * - Registers OnThermalStatusChangedListener
 * - Queries PowerManager.getThermalHeadroom()
 * - Keeps 1080p until close to throttling, then proactively scales down to 720p and caps FPS
 */
class ThermalMonitor(
    context: Context,
    private val listener: ThermalListener,
    private val handler: Handler? = null
) : PowerManager.OnThermalStatusChangedListener {

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var isMitigating = false
    private var isRegistered = false

    companion object {
        const val HEADROOM_THROTTLING_THRESHOLD = 0.85f // Approaching throttling
        const val HEADROOM_NORMALIZED_THRESHOLD = 0.70f // Safely cooled down
        const val POLL_INTERVAL_MS = 5000L
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            checkThermalStatus()
            handler?.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private var isRunning = false

    /** Latest thermal status seen, for the diagnostics screen; null while stopped. */
    @Volatile var lastStatus: Int? = null
        private set

    fun start() {
        if (isRunning) return
        isRunning = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            try {
                powerManager.addThermalStatusListener(this)
                isRegistered = true
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("ThermalMonitor", t.javaClass.simpleName)
            }
        }
        handler?.post(pollRunnable)
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        if (isRegistered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            try {
                powerManager.removeThermalStatusListener(this)
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("ThermalMonitor", t.javaClass.simpleName)
            }
            isRegistered = false
        }
        handler?.removeCallbacks(pollRunnable)
        isMitigating = false
        lastStatus = null
    }

    override fun onThermalStatusChanged(status: Int) {
        evaluateThermalState(status, queryHeadroom())
    }

    fun checkThermalStatus() {
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            try { powerManager.currentThermalStatus } catch (_: Throwable) { 0 }
        } else {
            0
        }
        evaluateThermalState(status, queryHeadroom())
    }

    private fun queryHeadroom(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && powerManager != null) {
            try {
                return powerManager.getThermalHeadroom(30)
            } catch (_: Throwable) {}
        }
        return 0.0f
    }

    fun evaluateThermalState(status: Int, headroom: Float) {
        lastStatus = status
        val isSevere = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            status >= PowerManager.THERMAL_STATUS_MODERATE
        } else {
            false
        }
        val isApproaching = headroom >= HEADROOM_THROTTLING_THRESHOLD

        if ((isSevere || isApproaching) && !isMitigating) {
            isMitigating = true
            listener.onThermalMitigationRequired(scaleDownTo720p = true, targetFps = 24)
        } else if (!isSevere && headroom in 0.01f..HEADROOM_NORMALIZED_THRESHOLD && isMitigating) {
            isMitigating = false
            listener.onThermalNormalized()
        }
    }
}
