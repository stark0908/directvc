package com.directvc.media

import com.directvc.media.QualityRung.*
import kotlin.math.roundToInt

/** Ordered from the floor to the highest output quality. */
enum class QualityRung(val height: Int, val fps: Int) {
    P144_15(144, 15),
    P270_30(270, 30),
    P360_30(360, 30),
    P540_30(540, 30),
    P720_30(720, 30),
    P1080_30(1080, 30);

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
        private val dropLevels: Map<QualityRung, Int?>,
        val topClimbKbps: Int,
        val floorExitKbps: Int
    ) {
        val descending: List<QualityRung> = dropLevels.keys.toList()
        val top: QualityRung get() = descending.first()
        val bad: QualityRung get() = descending[1]

        fun ceiling(thermalLimited: Boolean): QualityRung = if (thermalLimited) bad else top
        fun fit(rung: QualityRung, ceiling: QualityRung): QualityRung =
            descending.first { it <= rung && it <= ceiling }
        fun dropFrom(rung: QualityRung): QualityRung = descending[descending.indexOf(rung) + 1]
        fun dropKbps(rung: QualityRung): Int? = dropLevels.getValue(rung)
    }

    // Ordered from top to floor for each mode. All levels are provisional and in kbps.
    private val paths = mapOf(
        VideoQualityMode.FHD to Path(
            mapOf(P1080_30 to 1_500, P540_30 to 400, P270_30 to 150, P144_15 to null),
            topClimbKbps = 3_000, floorExitKbps = 1_000
        ),
        VideoQualityMode.HD to Path(
            mapOf(P720_30 to 450, P360_30 to 250, P144_15 to null),
            topClimbKbps = 1_000, floorExitKbps = 600
        ),
        VideoQualityMode.SD to Path(
            mapOf(P540_30 to 300, P270_30 to 150, P144_15 to null),
            topClimbKbps = 800, floorExitKbps = 400
        )
    )

    internal const val EMERGENCY_KBPS = 120

    internal fun pathFor(mode: VideoQualityMode): Path = paths.getValue(mode)
    fun top(mode: VideoQualityMode): QualityRung = pathFor(mode).top
    internal fun heatCeiling(mode: VideoQualityMode): QualityRung = pathFor(mode).bad
}
