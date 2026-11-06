package com.directvc.media

import org.webrtc.RtpParameters

/**
 * Section 3.4 & 4.3: Screen Sharing Configuration:
 * - Target FPS: 60 FPS (motion) / 15 FPS (static)
 * - Bitrate: Target 4.0 Mbps (range 0.5 to 6.0 Mbps)
 * - Priority: MAINTAIN_RESOLUTION (preserves resolution over frame rate to keep text razor-sharp)
 * - Dimensions: OnePlus 12R (1920x874), Samsung S24 (1920x886) clamped to even dimensions.
 * - Recalculated on rotation.
 */
object ScreenShareConfig {
    const val BITRATE_MIN_BPS = 500_000       // 0.5 Mbps
    const val BITRATE_TARGET_BPS = 4_000_000  // 4.0 Mbps
    const val BITRATE_MAX_BPS = 6_000_000     // 6.0 Mbps

    const val FPS_MOTION = 60
    const val FPS_STATIC = 15

    val DEGRADATION_PREFERENCE = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION

    fun calculateDimensions(screenWidth: Int, screenHeight: Int, isLandscape: Boolean): Pair<Int, Int> {
        val longer = maxOf(screenWidth, screenHeight).coerceAtLeast(1)
        val shorter = minOf(screenWidth, screenHeight).coerceAtLeast(1)
        val aspectRatio = longer.toDouble() / shorter.toDouble()

        val targetLonger = 1920
        var targetShorter = when {
            // Section 4.3: OnePlus 12R (19.8:9) -> 1920 x 874
            aspectRatio in 2.18..2.21 -> 874
            // Section 4.3: Samsung S24 (19.5:9) -> 1920 x 886
            aspectRatio in 2.15..2.18 -> 886
            else -> {
                var s = Math.round(targetLonger / aspectRatio).toInt()
                if (s % 2 != 0) s -= 1
                s
            }
        }
        if (targetShorter % 2 != 0) {
            targetShorter -= 1
        }

        return if (isLandscape) {
            Pair(targetLonger, targetShorter)
        } else {
            Pair(targetShorter, targetLonger)
        }
    }
}
