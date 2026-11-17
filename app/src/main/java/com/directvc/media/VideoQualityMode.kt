package com.directvc.media

/** The highest camera output resolution (at 30 fps) and bitrate each mode permits. */
enum class VideoQualityMode(
    val topHeight: Int,
    val maxBitrateBps: Int,
    val wireValue: String,
    internal val minStartingBitrateBps: Int,
    internal val defaultStartingBitrateBps: Int
) {
    SD(540, 1_500_000, "540p", VideoConfig.CONGESTION_MIN_BITRATE_BPS, 1_000_000),
    HD(720, VideoConfig.BITRATE_720P_MAX, "720p", VideoConfig.BITRATE_720P_MIN, VideoConfig.BITRATE_720P_TARGET),
    FHD(1080, VideoConfig.BITRATE_1080P_MAX, "1080p", VideoConfig.BITRATE_1080P_MIN, VideoConfig.BITRATE_1080P_TARGET);

    companion object {
        fun fromWire(value: String): VideoQualityMode =
            values().firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: HD

        fun negotiate(local: VideoQualityMode, remote: VideoQualityMode?): VideoQualityMode =
            minOf(local, remote ?: HD, compareBy { it.topHeight })
    }
}

internal data class BitrateBounds private constructor(
    val minBps: Int,
    val startBps: Int?,
    val maxBps: Int
) {
    companion object {
        fun start(mode: VideoQualityMode, hintBps: Int = mode.defaultStartingBitrateBps): BitrateBounds =
            BitrateBounds(
                VideoConfig.CONGESTION_MIN_BITRATE_BPS,
                hintBps.coerceIn(mode.minStartingBitrateBps, mode.maxBitrateBps),
                mode.maxBitrateBps
            )

        fun update(mode: VideoQualityMode, capKbps: Int? = null): BitrateBounds {
            val maxKbps = mode.maxBitrateBps / 1_000
            val maxBps = (capKbps?.coerceIn(1, maxKbps) ?: maxKbps) * 1_000
            return BitrateBounds(VideoConfig.CONGESTION_MIN_BITRATE_BPS, null, maxBps)
        }

        fun screenShare(): BitrateBounds =
            BitrateBounds(VideoConfig.CONGESTION_MIN_BITRATE_BPS, null, ScreenShareConfig.BITRATE_MAX_BPS)
    }
}
