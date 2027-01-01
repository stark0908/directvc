package com.directvc.media

import com.directvc.testing.assertFalse
import com.directvc.testing.assertTrue
import kotlin.test.Test

class VideoFitTest {
    private val phones = listOf(1080 to 2400, 1080 to 1920, 1440 to 3200)

    @Test fun twoUprightPhonesFillTheScreenAsBefore() {
        for ((w, h) in phones) for ((vw, vh) in listOf(720 to 1280, 1080 to 1920, 480 to 640, 144 to 256)) assertFalse(VideoFit.showWhole(vw, vh, w, h))
    }

    @Test fun aSidewaysPhoneShowsEverythingAsBefore() {
        for ((w, h) in phones) for ((vw, vh) in listOf(1280 to 720, 1920 to 1200, 720 to 1280)) assertTrue(VideoFit.showWhole(vw, vh, h, w))
    }

    @Test fun aWidePictureOnAnUprightPhoneIsShownWhole() {
        for ((w, h) in phones) for ((vw, vh) in listOf(1280 to 720, 1920 to 1200, 640 to 480)) assertTrue(VideoFit.showWhole(vw, vh, w, h))
    }

    @Test fun unknownSizesFill() {
        assertFalse(VideoFit.showWhole(0, 0, 1080, 2400))
        assertFalse(VideoFit.showWhole(1280, 720, 0, 0))
    }
}
