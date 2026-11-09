package com.directvc.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RtpParameters

class ScreenShareConfigTest {

    @Test
    fun testScreenShareTargets() {
        assertEquals(500_000, ScreenShareConfig.BITRATE_MIN_BPS)
        assertEquals(4_000_000, ScreenShareConfig.BITRATE_TARGET_BPS)
        assertEquals(6_000_000, ScreenShareConfig.BITRATE_MAX_BPS)
        assertEquals(30, ScreenShareConfig.FPS_MOTION)
        assertEquals(15, ScreenShareConfig.FPS_STATIC)
        assertEquals(RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION, ScreenShareConfig.DEGRADATION_PREFERENCE)
    }

    @Test
    fun testOnePlus12RDimensions() {
        // OnePlus 12R display resolution: 2780 x 1264 (aspect ratio 19.8:9)
        val landscape = ScreenShareConfig.calculateDimensions(2780, 1264, isLandscape = true)
        assertEquals(1920, landscape.first)
        assertEquals(874, landscape.second)
        assertTrue("Width must be even", landscape.first % 2 == 0)
        assertTrue("Height must be even", landscape.second % 2 == 0)

        val portrait = ScreenShareConfig.calculateDimensions(1264, 2780, isLandscape = false)
        assertEquals(874, portrait.first)
        assertEquals(1920, portrait.second)
        assertTrue("Width must be even", portrait.first % 2 == 0)
        assertTrue("Height must be even", portrait.second % 2 == 0)
    }

    @Test
    fun testSamsungS24Dimensions() {
        // Samsung Galaxy S24 display resolution: 2340 x 1080 (aspect ratio 19.5:9)
        val landscape = ScreenShareConfig.calculateDimensions(2340, 1080, isLandscape = true)
        assertEquals(1920, landscape.first)
        assertEquals(886, landscape.second)
        assertTrue("Width must be even", landscape.first % 2 == 0)
        assertTrue("Height must be even", landscape.second % 2 == 0)

        val portrait = ScreenShareConfig.calculateDimensions(1080, 2340, isLandscape = false)
        assertEquals(886, portrait.first)
        assertEquals(1920, portrait.second)
        assertTrue("Width must be even", portrait.first % 2 == 0)
        assertTrue("Height must be even", portrait.second % 2 == 0)
    }

    @Test
    fun testArbitraryAspectRatioEvenDimensions() {
        // Test arbitrary resolutions to ensure even dimension clamping holds
        val arbitrary = listOf(
            Pair(2400, 1080),
            Pair(3200, 1440),
            Pair(1920, 1200),
            Pair(2560, 1600)
        )
        for ((w, h) in arbitrary) {
            val (lw, lh) = ScreenShareConfig.calculateDimensions(w, h, isLandscape = true)
            assertTrue("Width must be even: $lw", lw % 2 == 0)
            assertTrue("Height must be even: $lh", lh % 2 == 0)

            val (pw, ph) = ScreenShareConfig.calculateDimensions(h, w, isLandscape = false)
            assertTrue("Portrait width must be even: $pw", pw % 2 == 0)
            assertTrue("Portrait height must be even: $ph", ph % 2 == 0)
        }
    }

    @Test
    fun testSmallScreenNeverScalesUp() {
        // Screen with longer dimension 1600 px (smaller than 1920) must stay at 1600
        val landscape = ScreenShareConfig.calculateDimensions(1600, 900, isLandscape = true)
        assertEquals(1600, landscape.first)
        assertEquals(900, landscape.second)
        assertTrue(landscape.first <= 1600)

        val portrait = ScreenShareConfig.calculateDimensions(900, 1600, isLandscape = false)
        assertEquals(900, portrait.first)
        assertEquals(1600, portrait.second)
        assertTrue(portrait.second <= 1600)
    }

    @Test
    fun testFoldableAnd16x9Shapes() {
        // 16:9 1080p screen
        val fhd = ScreenShareConfig.calculateDimensions(1920, 1080, isLandscape = true)
        assertEquals(1920, fhd.first)
        assertEquals(1080, fhd.second)

        // Foldable inner screen (e.g. 2176 x 1812)
        val fold = ScreenShareConfig.calculateDimensions(2176, 1812, isLandscape = true)
        assertEquals(1920, fold.first)
        assertTrue("Foldable height must be even", fold.second % 2 == 0)
        assertTrue("Foldable height must be proportional", fold.second in 1590..1610)
    }
}
