package com.directvc.media

/** The highest camera output resolution (at 30 fps) and bitrate each mode permits. */
enum class VideoQualityMode(
    val topHeight: Int,
    val maxBitrateBps: Int,
    internal val minStartingBitrateBps: Int,
    internal val defaultStartingBitrateBps: Int
) {
    SD(540, 1_500_000, VideoConfig.CONGESTION_MIN_BITRATE_BPS, 1_000_000),
    HD(720, VideoConfig.BITRATE_720P_MAX, VideoConfig.BITRATE_720P_MIN, VideoConfig.BITRATE_720P_TARGET),
    FHD(1080, VideoConfig.BITRATE_1080P_MAX, VideoConfig.BITRATE_1080P_MIN, VideoConfig.BITRATE_1080P_TARGET)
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

        fun update(mode: VideoQualityMode): BitrateBounds =
            BitrateBounds(VideoConfig.CONGESTION_MIN_BITRATE_BPS, null, mode.maxBitrateBps)

        fun screenShare(): BitrateBounds =
            BitrateBounds(VideoConfig.CONGESTION_MIN_BITRATE_BPS, null, ScreenShareConfig.BITRATE_MAX_BPS)
    }
}
