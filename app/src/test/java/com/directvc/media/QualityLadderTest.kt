package com.directvc.media

import com.directvc.media.QualityRung.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityLadderTest {
    @Test fun thresholdsAreInclusiveAndZeroUsesTheFloor() {
        val edges = listOf(
            Triple(160, P144_15, P144_30),
            Triple(240, P144_30, P180_30),
            Triple(400, P180_30, P270_30),
            Triple(550, P270_30, P360_30),
            Triple(850, P360_30, P540_30),
            Triple(1_500, P540_30, P720_30),
            Triple(3_000, P720_30, P1080_30)
        )
        assertEquals(P144_15, QualityLadder.rungFor(0, VideoQualityMode.FHD))
        for ((threshold, below, at) in edges) {
            assertEquals(below, QualityLadder.rungFor(threshold - 1, VideoQualityMode.FHD))
            assertEquals(at, QualityLadder.rungFor(threshold, VideoQualityMode.FHD))
        }
    }

    @Test fun bandwidthCannotRaiseTheRungAboveTheMode() {
        assertEquals(P540_30, QualityLadder.rungFor(10_000, VideoQualityMode.SD))
        assertEquals(P720_30, QualityLadder.rungFor(10_000, VideoQualityMode.HD))
        assertEquals(P1080_30, QualityLadder.rungFor(10_000, VideoQualityMode.FHD))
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
