package com.directvc.media

import kotlin.math.roundToInt

/** Ordered from the floor to the highest output quality. */
enum class QualityRung(val height: Int, val fps: Int, internal val floorKbps: Int, internal val climbKbps: Int) {
    // Upload floors and climb thresholds are provisional until phone calibration.
    P144_15(144, 15, 0, 0),
    P270_30(270, 30, 200, 300),
    P540_30(540, 30, 450, 600),
    P720_30(720, 30, 450, 1_000),
    P1080_30(1080, 30, 1_800, 2_500);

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

    internal val emergencyKbps get() = QualityRung.P270_30.floorKbps

    internal fun dropTarget(rung: QualityRung, averageKbps: Int): QualityRung = when (rung) {
        QualityRung.P1080_30 -> QualityRung.P540_30
        QualityRung.P720_30, QualityRung.P540_30 ->
            if (averageKbps >= emergencyKbps) QualityRung.P270_30 else QualityRung.P144_15
        QualityRung.P270_30, QualityRung.P144_15 -> QualityRung.P144_15
    }

    fun rungFor(uploadKbps: Int, mode: VideoQualityMode): QualityRung = rungFor(uploadKbps, top(mode))

    internal fun rungFor(uploadKbps: Int, ceiling: QualityRung): QualityRung {
        val budget = uploadKbps.coerceAtLeast(0)
        return QualityRung.entries.last { it.climbKbps <= budget && it <= ceiling }
    }
}
