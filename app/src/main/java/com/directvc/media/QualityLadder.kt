package com.directvc.media

import kotlin.math.roundToInt

/** Ordered from the floor to the highest output quality. */
enum class QualityRung(val height: Int, val fps: Int, val minUploadKbps: Int) {
    P144_15(144, 15, 0),
    P144_30(144, 30, 160),
    P180_30(180, 30, 240),
    P270_30(270, 30, 400),
    P360_30(360, 30, 550),
    P540_30(540, 30, 850),
    P720_30(720, 30, 1_500),
    P1080_30(1080, 30, 3_000); // Provisional until phone calibration.

    fun outputSize(captureWidth: Int, captureHeight: Int): Pair<Int, Int> {
        val shortEdge = minOf(captureWidth, captureHeight)
        val longEdge = maxOf(captureWidth, captureHeight)
        require(shortEdge >= 2)
        val outputShort = minOf(height, shortEdge) / 2 * 2
        val scaledLong = (longEdge * (outputShort.toDouble() / shortEdge) / 2).roundToInt() * 2
        val outputLong = minOf(scaledLong, longEdge / 2 * 2)
        return if (captureWidth >= captureHeight) outputLong to outputShort else outputShort to outputLong
    }
}

object QualityLadder {
    fun top(mode: VideoQualityMode): QualityRung = QualityRung.entries.last { it.height <= mode.topHeight }

    internal fun heatCeiling(mode: VideoQualityMode): QualityRung = QualityRung.entries[top(mode).ordinal - 1]

    fun rungFor(uploadKbps: Int, mode: VideoQualityMode): QualityRung = rungFor(uploadKbps, top(mode))

    internal fun rungFor(uploadKbps: Int, ceiling: QualityRung): QualityRung {
        val budget = uploadKbps.coerceAtLeast(0)
        return QualityRung.entries.last { it.minUploadKbps <= budget && it <= ceiling }
    }
}
