package com.directvc.media

import com.directvc.media.QualityRung.*
import com.directvc.media.VideoQualityMode.*
import com.directvc.testing.assertEquals
import com.directvc.testing.assertTrue
import kotlin.test.Test

class QualityLadderTest {
    @Test fun eachModeUsesItsExpectedRungsAndOutputSizes() {
        val sizes = mapOf(
            FHD to mapOf(P1080_30 to 1920, P540_30 to 960, P270_30 to 480, P144_15 to 256),
            HD to mapOf(P720_30 to 1280, P360_30 to 640, P144_15 to 256),
            SD to mapOf(P540_30 to 960, P270_30 to 480, P144_15 to 256)
        )
        for ((mode, expectedWidths) in sizes) {
            val capture = if (mode == FHD) 1920 to 1080 else 1280 to 720
            val path = QualityLadder.pathFor(mode)
            assertEquals(expectedWidths.keys.toList(), path.descending)
            for ((rung, width) in expectedWidths) {
                assertEquals(width to rung.height, rung.outputSize(capture.first, capture.second))
                assertEquals(rung.height to width, rung.outputSize(capture.second, capture.first))
            }
        }
    }

    @Test fun eachModeUsesTheAgreedDropAndClimbLevels() {
        assertEquals(120, QualityLadder.EMERGENCY_KBPS)
        val levels = mapOf(
            SD to Triple(listOf(300, 150, null), 800, 400),
            HD to Triple(listOf(450, 250, null), 1_000, 600),
            FHD to Triple(listOf(1_500, 400, 150, null), 3_000, 1_000)
        )
        for ((mode, expected) in levels) {
            val (drops, topClimb, floorExit) = expected
            val path = QualityLadder.pathFor(mode)
            assertEquals(drops, path.descending.map(path::dropKbps))
            assertEquals(topClimb, path.topClimbKbps)
            assertEquals(floorExit, path.floorExitKbps)
        }
    }

    @Test fun sizesKeepOrientationAndFitBothCaptureFormats() {
        for ((width, height) in listOf(1280 to 720, 1920 to 1080)) {
            for (rung in QualityRung.entries) {
                val (outputWidth, outputHeight) = rung.outputSize(width, height)
                assertEquals((outputHeight to outputWidth), rung.outputSize(height, width))
                assertEquals(minOf(height, rung.height), outputHeight)
                assertEquals(0, outputWidth % 2)
                assertEquals(0, outputHeight % 2)
                assertTrue(outputWidth in outputHeight..width)
            }
        }
        assertEquals(960 to 540, P540_30.outputSize(1280, 720))
        assertEquals(256 to 144, P144_15.outputSize(1920, 1080))
        assertEquals(1278 to 718, P1080_30.outputSize(1279, 719))
    }
}
