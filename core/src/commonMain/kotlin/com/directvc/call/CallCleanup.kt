package com.directvc.call

import com.directvc.common.typeName

/** Captured resources only. A retry runs failed releases, never successful ones again. */
class CallCleanup(val attemptId: String, releases: List<() -> Unit>) {
    private val pending = releases.toMutableList()

    fun run() {
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            try {
                iterator.next().invoke()
                iterator.remove()
            } catch (e: Exception) {
                com.directvc.log.DeviceLog.logError("CallCleanup", e.typeName)
            }
        }
        check(pending.isEmpty()) { "C_CLEANUP" }
    }
}
