package com.directvc.media

import com.directvc.testing.assertEquals
import com.directvc.testing.assertNull
import kotlin.test.Test

class BitrateBoundsTest {
    @Test fun sdClampsStartupHintToItsCap() {
        val mode = VideoQualityMode.SD
        assertEquals(540, mode.topHeight)
        assertEquals(1_000_000, BitrateBounds.start(mode).startBps)
        val bounds = BitrateBounds.start(mode, hintBps = 2_500_000)
        assertEquals(1_500_000, bounds.startBps)
        assertEquals(1_500_000, bounds.maxBps)
    }

    @Test fun hdPreservesStartupHintWithinItsBounds() {
        val mode = VideoQualityMode.HD
        assertEquals(720, mode.topHeight)
        val bounds = BitrateBounds.start(mode, hintBps = 1_000_000)
        assertEquals(1_000_000, bounds.startBps)
        assertEquals(2_500_000, bounds.maxBps)
    }

    @Test fun fhdStartupFloorDoesNotRaiseTheCongestionMinimum() {
        val mode = VideoQualityMode.FHD
        assertEquals(1080, mode.topHeight)
        val bounds = BitrateBounds.start(mode, hintBps = 1_000_000)
        assertEquals(1_500_000, bounds.startBps)
        assertEquals(6_000_000, bounds.maxBps)
        assertEquals(0, bounds.minBps)
    }

    @Test fun modeUpdatesAndScreenShareDoNotSendAStartingBitrate() {
        for (mode in VideoQualityMode.values()) {
            val bounds = BitrateBounds.update(mode)
            assertNull(bounds.startBps)
            assertEquals(0, bounds.minBps)
            assertEquals(mode.maxBitrateBps, bounds.maxBps)
        }
        val shareBounds = BitrateBounds.screenShare()
        assertNull(shareBounds.startBps)
        assertEquals(0, shareBounds.minBps)
        assertEquals(6_000_000, shareBounds.maxBps)
    }
}
