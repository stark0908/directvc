package com.directvc.media

import com.directvc.media.VideoQualityMode.FHD
import com.directvc.media.VideoQualityMode.HD
import com.directvc.media.VideoQualityMode.SD
import com.directvc.testing.assertEquals
import kotlin.test.Test

class VideoQualityModeTest {
    @Test fun lowerModeWinsAndAnUnknownPeerAllowsAtMostHd() {
        val remotes = listOf(SD, HD, FHD, null)
        val expectedByLocal = mapOf(
            SD to listOf(SD, SD, SD, SD),
            HD to listOf(SD, HD, HD, HD),
            FHD to listOf(SD, HD, FHD, HD)
        )
        for ((local, expected) in expectedByLocal) {
            assertEquals(expected, remotes.map { VideoQualityMode.negotiate(local, it) })
        }
    }
}
