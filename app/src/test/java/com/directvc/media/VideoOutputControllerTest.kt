package com.directvc.media

import com.directvc.media.QualityRung.*
import com.directvc.media.VideoQualityMode.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoOutputControllerTest {
    private class Sink : VideoOutputSink {
        val formats = mutableListOf<Triple<Int, Int, Int>>()
        val cameraFloors = mutableListOf<Boolean>()
        val restarts = mutableListOf<Boolean>()
        val bitrateUpdates = mutableListOf<BitrateBounds>()
        val senders = mutableListOf<Triple<BitrateBounds, Int, Boolean>>()
        var acceptBitrate = true
        var acceptSender = true

        override fun adaptOutput(width: Int, height: Int, fps: Int, cameraFloor: Boolean) {
            formats += Triple(width, height, fps)
            cameraFloors += cameraFloor
        }
        override fun updateBitrate(bounds: BitrateBounds): Boolean {
            bitrateUpdates += bounds
            return acceptBitrate
        }
        override fun updateSender(bounds: BitrateBounds, fps: Int, sharing: Boolean): Boolean {
            senders += Triple(bounds, fps, sharing)
            return acceptSender
        }
        override fun changeCameraFormat(preferFhd: Boolean): Pair<Int, Int> {
            restarts += preferFhd
            return if (preferFhd) 1920 to 1080 else 1280 to 720
        }
    }

    @Test fun rejectedStartupBitrateRetriesOnlyTheLimits() {
        val sink = Sink().apply { acceptBitrate = false }
        val output = VideoOutputController(sink)
        output.start(1_000_000)

        sink.acceptBitrate = true
        repeat(2) { output.setCameraOutput(HD, P720_30) }
        assertEquals(listOf(1_000_000, null), sink.bitrateUpdates.map { it.startBps })
        assertEquals(1, sink.senders.size)
        assertEquals(1, sink.formats.size)
    }

    @Test fun rejectedSenderParametersRetryWithoutRepeatingSuccessfulBitrateOrSizeChanges() {
        val sink = Sink()
        val output = VideoOutputController(sink)
        output.start(1_000_000)

        sink.acceptSender = false
        output.setCameraOutput(SD, P540_30)
        sink.acceptSender = true
        repeat(2) { output.setCameraOutput(SD, P540_30) }
        assertEquals(listOf(2_500_000, 1_500_000), sink.bitrateUpdates.map { it.maxBps })
        assertEquals(listOf(2_500_000, 1_500_000, 1_500_000), sink.senders.map { it.first.maxBps })
        assertEquals(listOf(Triple(1280, 720, 30), Triple(960, 540, 30)), sink.formats)
    }

    @Test fun onlyThe144pCameraRungsRequestAnExactFloor() {
        val sink = Sink()
        val output = VideoOutputController(sink)
        output.start(1_000_000)
        output.setCameraOutput(HD, P144_30)
        output.showScreen(256, 144, 30)
        output.showCamera()
        output.setCameraOutput(HD, P144_15)
        output.setCameraOutput(HD, P180_30)
        assertEquals(listOf(false, true, false, true, true, false), sink.cameraFloors)
    }

    @Test fun modeHeatAndLadderSelectTheLowestCeiling() {
        val output = VideoOutputController(Sink())
        val thermalCaps = mapOf(SD to P360_30, HD to P540_30, FHD to P720_30)
        val modeCaps = mapOf(SD to P540_30, HD to P720_30, FHD to P1080_30)
        for (mode in VideoQualityMode.entries) {
            for (hot in listOf(false, true)) {
                for (rung in QualityRung.entries) {
                    output.setCameraOutput(mode, rung, limited = hot)
                    assertEquals(minOf(rung, (if (hot) thermalCaps else modeCaps).getValue(mode)), output.cameraRung)
                }
            }
        }
    }

    @Test fun unchangedFormatsAreDeduplicatedButFpsChangesStillReachTheSource() {
        val sink = Sink()
        val output = VideoOutputController(sink)
        output.start(1_000_000)
        output.setCameraOutput(HD, P144_30)
        output.setCameraOutput(HD, P144_30)
        output.setCameraOutput(HD, P144_15)
        assertEquals(listOf(Triple(1280, 720, 30), Triple(256, 144, 30), Triple(256, 144, 15)), sink.formats)
        assertEquals(listOf(30, 15), sink.senders.map { it.second })
        assertNull(sink.senders.last().first.startBps)
    }

    @Test fun onlyCrossingTheFhdModeBoundaryChangesTheCaptureFormat() {
        val sink = Sink()
        val output = VideoOutputController(sink)
        output.start(1_000_000)
        output.setCameraOutput(SD, P540_30)
        output.setCameraOutput(HD, P720_30)
        output.setCameraOutput(FHD, P720_30)
        output.setCameraOutput(FHD, P720_30, limited = true)
        output.setCameraOutput(FHD, P270_30, limited = true)
        output.setCameraOutput(FHD, P270_30, limited = false)
        output.setCameraOutput(SD, P540_30)
        assertEquals(listOf(true, false), sink.restarts)
    }

    @Test fun shareAndHeatChangesRestoreTheLatestCameraFormat() {
        val sink = Sink()
        val output = VideoOutputController(sink)
        output.start(1_000_000)
        output.showScreen(1920, 886, 30)
        output.setCameraOutput(SD, P540_30, limited = true)
        assertEquals(Triple(1920, 886, 30), sink.formats.last())
        output.showCamera()
        output.setCameraOutput(SD, P540_30, limited = false)
        output.setCameraOutput(SD, P540_30, limited = true)
        assertEquals(listOf(Triple(640, 360, 30), Triple(960, 540, 30), Triple(640, 360, 30)), sink.formats.takeLast(3))
        assertEquals(listOf(false, true, false), sink.senders.map { it.third })
        assertNull(sink.senders.last().first.startBps)
    }
}
