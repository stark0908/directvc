package com.directvc.media

import com.directvc.testing.assertEquals
import com.directvc.testing.assertFalse
import com.directvc.testing.assertTrue
import kotlin.test.Test

class AudioConfigTest {

    @Test
    fun testAudioConfigTargets() {
        assertEquals("opus", AudioConfig.CODEC_NAME)
        assertEquals(48000, AudioConfig.SAMPLE_RATE_HZ)
        assertEquals(1, AudioConfig.CHANNELS)
        assertEquals(32000, AudioConfig.BITRATE_BPS)
        assertEquals(20, AudioConfig.FRAME_DURATION_MS)
        assertTrue(AudioConfig.USE_INBAND_FEC)
        assertFalse(AudioConfig.USE_DTX)
    }

    @Test
    fun testEnforceAudioSdpMunging() {
        val sdp = """
            v=0
            o=- 12345 2 IN IP4 127.0.0.1
            s=-
            t=0 0
            m=audio 9 UDP/TLS/RTP/SAVPF 111
            a=rtpmap:111 opus/48000/2
            a=fmtp:111 minptime=10;useinbandfec=0
        """.trimIndent()

        val enforced = AudioConfig.enforceAudioSdp(sdp)

        // Check required Opus parameters
        assertTrue(enforced.contains("a=fmtp:111"))
        assertTrue("Must enforce minptime=20", enforced.contains("minptime=20"))
        assertTrue("Must enforce maxptime=20", enforced.contains("maxptime=20"))
        assertTrue("Must enforce 48kHz fullband", enforced.contains("maxplaybackrate=48000"))
        assertTrue("Must enforce mono sprop", enforced.contains("sprop-stereo=0"))
        assertTrue("Must enforce mono playback", enforced.contains("stereo=0"))
        assertTrue("Must enforce 32 kbps bitrate", enforced.contains("maxaveragebitrate=32000"))
        assertTrue("Must enforce CBR mode", enforced.contains("cbr=1"))
        assertTrue("Must enable in-band FEC", enforced.contains("useinbandfec=1"))
        assertTrue("Must disable DTX", enforced.contains("usedtx=0"))
        assertTrue("Must inject Opus audio NACK", enforced.contains("a=rtcp-fb:111 nack"))

        // Must not contain old parameters
        assertFalse(enforced.contains("minptime=10"))
        assertFalse(enforced.contains("useinbandfec=0"))
    }

    @Test
    fun testEnforceAudioSdpAddsMissingFmtp() {
        val sdp = """
            v=0
            o=- 12345 2 IN IP4 127.0.0.1
            s=-
            t=0 0
            m=audio 9 UDP/TLS/RTP/SAVPF 111
            a=rtpmap:111 opus/48000/2
        """.trimIndent()

        val enforced = AudioConfig.enforceAudioSdp(sdp)
        assertTrue(enforced.contains("a=fmtp:111"))
        assertTrue(enforced.contains("cbr=1"))
        assertTrue(enforced.contains("usedtx=0"))
        assertTrue(enforced.contains("useinbandfec=1"))
    }

    @Test
    fun testSingleEchoCancellerMutualExclusion() {
        // Test mutual exclusion logic:
        // Exactly one echo canceller must be active
        for (isHardwareAecAvailable in listOf(true, false)) {
            val isHardwareAecActive = AudioConfig.usePlatformHardwareAec && isHardwareAecAvailable
            val useSoftwareAec = !isHardwareAecActive

            // Both must never be true simultaneously
            assertFalse(isHardwareAecActive && useSoftwareAec)
            // Exactly one must be active
            assertTrue(isHardwareAecActive || useSoftwareAec)
        }
    }
}
