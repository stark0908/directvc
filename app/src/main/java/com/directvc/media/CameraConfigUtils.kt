package com.directvc.media

import android.util.Range

data class FpsRange(val lower: Int, val upper: Int)

object CameraConfigUtils {

    /**
     * Section 4.3: Low Light auto-exposure range selection:
     * Selects an AE target FPS range about 24-30 FPS instead of fixed 30,
     * allowing the camera sensor to increase exposure time in dim environments.
     */
    fun selectBestFpsRange(availableRanges: List<FpsRange>?): FpsRange? {
        if (availableRanges.isNullOrEmpty()) return null

        // Priority 1: Range exactly [24, 30] or [24000, 30000]
        val exact24To30 = availableRanges.firstOrNull {
            (it.lower == 24 && it.upper == 30) || (it.lower == 24000 && it.upper == 30000)
        }
        if (exact24To30 != null) return exact24To30

        // Priority 2: Any variable range with upper bound 30 (or 30000) and lower bound between 15 and 25
        val variableRange = availableRanges.firstOrNull {
            val upper = if (it.upper > 1000) it.upper / 1000 else it.upper
            val lower = if (it.lower > 1000) it.lower / 1000 else it.lower
            upper == 30 && lower in 15..25
        }
        if (variableRange != null) return variableRange

        // Fallback: Pick range with upper bound 30
        return availableRanges.firstOrNull {
            val upper = if (it.upper > 1000) it.upper / 1000 else it.upper
            upper == 30
        } ?: availableRanges[0]
    }

    /**
     * Camera2 helper utility for selecting the best target auto-exposure FPS range from
     * CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES when configuring
     * custom Camera2 CaptureRequests (CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE).
     *
     * WebRTC's Camera2Enumerator uses selectBestFpsRange above via its CaptureFormat list.
     */
    fun selectBestAeFpsRange(availableRanges: Array<Range<Int>>?): Range<Int>? {
        if (availableRanges.isNullOrEmpty()) return null
        val converted = availableRanges.mapNotNull {
            try {
                FpsRange(it.lower, it.upper)
            } catch (_: Throwable) {
                null
            }
        }
        val best = selectBestFpsRange(converted) ?: return null
        return availableRanges.firstOrNull {
            try {
                it.lower == best.lower && it.upper == best.upper
            } catch (_: Throwable) {
                false
            }
        } ?: availableRanges[0]
    }
}
