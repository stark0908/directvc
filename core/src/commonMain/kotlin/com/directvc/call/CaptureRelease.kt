package com.directvc.call

import com.directvc.common.typeName

/** Disposal still runs after a stop failure. A disposed capturer must never be stopped again. */
class CaptureRelease(private val stop: () -> Unit, private val dispose: () -> Unit) {
    private var stopped = false
    private var disposed = false

    fun run() {
        if (disposed) return
        if (!stopped) {
            try {
                stop()
                stopped = true
            } catch (e: Exception) {
                com.directvc.log.DeviceLog.logError("CaptureStop", e.typeName)
            }
        }
        dispose()
        disposed = true
    }
}
