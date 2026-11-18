package com.directvc.media

import com.directvc.media.QualityRung.*
import kotlin.math.roundToInt

/** Ordered from the floor to the highest output quality. */
enum class QualityRung(val height: Int, val fps: Int, internal val dropKbps: Int) {
    // Provisional upload floors until phone calibration.
    P144_15(144, 15, 0),
    P270_30(270, 30, 150),
    P360_30(360, 30, 250),
    P540_30(540, 30, 400),
    P720_30(720, 30, 700),
    P1080_30(1080, 30, 1_500);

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
    internal class Path(
        val descending: List<QualityRung>,
        val topClimbKbps: Int,
        val floorExitKbps: Int
    ) {
        val top: QualityRung get() = descending.first()
        val bad: QualityRung get() = descending[1]

        fun ceiling(thermalLimited: Boolean): QualityRung = if (thermalLimited) bad else top
        fun fit(rung: QualityRung, ceiling: QualityRung): QualityRung =
            descending.first { it <= rung && it <= ceiling }
        fun dropFrom(rung: QualityRung): QualityRung = descending[descending.indexOf(rung) + 1]
    }

    // Paths and provisional climb levels in kbps. A rung can have different roles across modes.
    private val paths = mapOf(
        VideoQualityMode.FHD to Path(listOf(P1080_30, P540_30, P270_30, P144_15), 3_000, 1_000),
        VideoQualityMode.HD to Path(listOf(P720_30, P360_30, P144_15), 1_500, 600),
        VideoQualityMode.SD to Path(listOf(P540_30, P270_30, P144_15), 900, 400)
    )

    internal const val EMERGENCY_KBPS = 120

    internal fun pathFor(mode: VideoQualityMode): Path = paths.getValue(mode)
    fun top(mode: VideoQualityMode): QualityRung = pathFor(mode).top
    internal fun heatCeiling(mode: VideoQualityMode): QualityRung = pathFor(mode).bad
}
