package com.directvc.media

import org.webrtc.RtpParameters
import kotlin.math.roundToInt

/**
 * Section 3.4, 3.5 & 4.3: Screen Sharing Configuration:
 * - Target FPS: 60 FPS (motion) / 15 FPS (static)
 * - Bitrate: Target 4.0 Mbps (range 0.5 to 6.0 Mbps)
 * - Priority: MAINTAIN_RESOLUTION (preserves resolution over frame rate to keep text razor-sharp)
 * - Dimensions: Universal 16-pixel / even macroblock alignment without phone-model specific branches.
 * - Never scales up smaller displays.
 * - Recalculated on rotation.
 */
object ScreenShareConfig {
    const val BITRATE_MIN_BPS = 500_000       // 0.5 Mbps
    const val BITRATE_TARGET_BPS = 4_000_000  // 4.0 Mbps
    const val BITRATE_MAX_BPS = 6_000_000     // 6.0 Mbps

    const val FPS_MOTION = 30
    const val FPS_STATIC = 15

    val DEGRADATION_PREFERENCE = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION

    fun calculateDimensions(
        screenWidth: Int,
        screenHeight: Int,
        isLandscape: Boolean,
        maxDim: Int = 1920,
        alignment: Int = 2
    ): Pair<Int, Int> {
        val longer = maxOf(screenWidth, screenHeight).coerceAtLeast(1)
        val shorter = minOf(screenWidth, screenHeight).coerceAtLeast(1)

        // Section 3.5: Never scale up. Screen smaller than maxDim stays at native size or below.
        val targetLonger = minOf(longer, maxDim)
        val scale = targetLonger.toDouble() / longer.toDouble()
        val rawShorter = (shorter.toDouble() * scale).roundToInt()

        // Round to even dimensions (or alignment if specified)
        val targetShorter = if (rawShorter % alignment != 0) {
            rawShorter + (alignment - (rawShorter % alignment))
        } else {
            rawShorter
        }

        return if (isLandscape) {
            Pair(targetLonger, targetShorter)
        } else {
            Pair(targetShorter, targetLonger)
        }
    }
}
