package com.directvc.media

import org.webrtc.RtpParameters

/**
 * Section 4.3: Resolution, Bitrate, and Framing Specifications:
 * - Baseline Camera: 720p (1280x720) at 30 FPS, 0.6 to 2.5 Mbps, target 1.5 Mbps (0.054 bpp).
 * - High-Definition Camera: 1080p (1920x1080) at 30 FPS, 1.5 to 6.0 Mbps, target 3.5 Mbps (0.056 bpp).
 * - Degradation preference: MAINTAIN_RESOLUTION (preserve the selected camera rung).
 * - Keyframe interval: 8 seconds (recovers from cellular burst packet loss without bufferbloat).
 * - QP thresholds tuned for cellular HEVC rate-control.
 */
object VideoConfig {
    // 720p Baseline Resolution
    const val CAMERA_WIDTH_720P = 1280
    const val CAMERA_HEIGHT_720P = 720

    // 1080p HD Resolution
    const val CAMERA_WIDTH_1080P = 1920
    const val CAMERA_HEIGHT_1080P = 1080

    // Default capture format starts at 720p baseline
    const val CAMERA_WIDTH = CAMERA_WIDTH_720P
    const val CAMERA_HEIGHT = CAMERA_HEIGHT_720P
    const val CAMERA_FPS_TARGET = 30
    const val CAMERA_FPS_MIN = 24

    // 720p Profile (0.054 bpp @ 1.5 Mbps)
    const val BITRATE_720P_MIN = 600_000       // 0.6 Mbps
    const val BITRATE_720P_TARGET = 1_500_000  // 1.5 Mbps
    const val BITRATE_720P_MAX = 2_500_000     // 2.5 Mbps

    // 1080p Profile (0.056 bpp @ 3.5 Mbps)
    const val BITRATE_1080P_MIN = 1_500_000    // 1.5 Mbps
    const val BITRATE_1080P_TARGET = 3_500_000 // 3.5 Mbps
    const val BITRATE_1080P_MAX = 6_000_000    // 6.0 Mbps

    // Profile minima select the starting quality, not a floor during congestion.
    // Let WebRTC reduce video below 600 kbps and preserve audio on weak paths.
    const val CONGESTION_MIN_BITRATE_BPS = 0

    // Default starting bounds
    const val BITRATE_MIN_BPS = BITRATE_720P_MIN
    const val BITRATE_TARGET_WIFI_5G_BPS = BITRATE_720P_TARGET
    const val BITRATE_TARGET_LTE_BPS = 1_000_000
    const val BITRATE_MAX_BPS = BITRATE_1080P_MAX

    const val QP_SCALE_LOW = 24
    const val QP_SCALE_HIGH = 36
    const val INTRA_REFRESH_PERIOD_FRAMES = 0
    const val KEYFRAME_INTERVAL_SEC = 8

    val CAMERA_DEGRADATION_PREFERENCE = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
}
