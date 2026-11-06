package com.directvc.media

import org.webrtc.RtpParameters

/**
 * Section 4.3: Resolution, Bitrate, and Framing Specifications:
 * - Camera: 1080p (1920x1080) at 24-30 FPS, 0.3 to 6.0 Mbps, target 2.5 Mbps.
 * - Degradation preference: MAINTAIN_FRAMERATE (preserve frame rate for camera,
 *   stepping down to 720p and 540p only under real congestion).
 * - QP thresholds tuned to be less eager than default: low=28, high=42.
 * - Intra-refresh enabled; full keyframes sent only at start or on explicit request.
 */
object VideoConfig {
    const val CAMERA_WIDTH = 1920
    const val CAMERA_HEIGHT = 1080
    const val CAMERA_FPS_TARGET = 30
    const val CAMERA_FPS_MIN = 24

    const val BITRATE_MIN_BPS = 300_000       // 0.3 Mbps
    const val BITRATE_TARGET_WIFI_5G_BPS = 2_500_000 // 2.5 Mbps
    const val BITRATE_TARGET_LTE_BPS = 1_000_000    // 1.0 Mbps
    const val BITRATE_MAX_BPS = 6_000_000       // 6.0 Mbps

    const val QP_SCALE_LOW = 28
    const val QP_SCALE_HIGH = 42
    const val INTRA_REFRESH_PERIOD_FRAMES = 30
    const val KEYFRAME_INTERVAL_SEC = 3600

    val CAMERA_DEGRADATION_PREFERENCE = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
}
