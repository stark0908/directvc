@file:OptIn(ExperimentalForeignApi::class)

package com.directvc.linux

import com.directvc.call.CallEngineEvents
import com.directvc.call.DescriptionResult
import com.directvc.call.DescriptionType
import com.directvc.door.*
import com.directvc.media.QualityRung
import com.directvc.media.VideoQualityMode
import com.directvc.testing.*
import kotlin.test.Test
import kotlinx.cinterop.ExperimentalForeignApi

class LinuxEngineTest {
    private class FakeDoor : EngineDoor {
        val calls = mutableListOf<String>()
        var lastRequest = 0L
        var audio = false
        var video = false
        var source = DV_SOURCE_NONE
        var canOpen = true
        override fun open(id: Long, offerer: Boolean) = canOpen
        override fun close(id: Long) { calls += "close" }
        override fun show(id: Long) {}
        override fun create(id: Long, request: Long, offer: Boolean, iceRestart: Boolean) { lastRequest = request }
        override fun describe(id: Long, request: Long, local: Boolean, offer: Boolean, sdp: String) { lastRequest = request }
        override fun candidate(id: Long, mid: String, mline: Int, candidate: String) { calls += "candidate $candidate" }
        override fun sendMessage(id: Long, text: String) = true.also { calls += "message $text" }
        override fun audio(id: Long, on: Boolean) { audio = on }
        override fun video(id: Long, on: Boolean) { video = on }
        override fun source(id: Long, source: Int, width: Int, height: Int, fps: Int) { this.source = source; calls += "source $source ${width}x$height" }
        override fun nextCamera(id: Long) {}
        override fun pickScreen(id: Long, on: Boolean) { calls += "pick $on" }
        override fun output(id: Long, width: Int, height: Int, fps: Int) { calls += "output ${width}x$height@$fps" }
        override fun bitrate(id: Long, min: Int, start: Int, max: Int) = true
        override fun sender(id: Long, min: Int, max: Int, fps: Int) = true
        override fun keyframe(id: Long) {}
        override fun stats(id: Long, request: Long) { lastRequest = request }
    }

    private val seen = mutableListOf<String>()
    private val events = object : CallEngineEvents {
        override fun onLocalIceCandidateGathered(mid: String, mline: Int, candidate: String) { seen += "candidate $mid $mline $candidate" }
        override fun onIceGatheringCompleted() { seen += "gathered" }
        override fun onP2PMediaConnected() {}
        override fun onConnectionLostTriggerReconnect() { seen += "lost" }
        override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) { seen += "verified" }
        override fun onCipherNegotiationRejected(reason: String) { seen += "rejected" }
        override fun onCameraLost() { seen += "camera lost" }
        override fun onVideoEncoderFatalError() {}
        override fun onVideoDecoderFatalError() {}
    }
    private var now = 0L
    private val loop = MainLoop({}, {}, { now })
    private val door = FakeDoor()
    private val engine = LinuxEngine(7, door, loop.newScheduler(), events, object : LinuxEngine.ScreenPicker {
        override fun picked(width: Int, height: Int) { seen += "picked ${width}x$height" }
        override fun gone() { seen += "gone" }
    })

    private fun event(kind: Int, request: Long = 0, number: Int = 0, extra: String = "", text: String = "") =
        engine.onEvent(kind, request, number, extra, text)

    private fun connect(srtp: String = "AEAD_AES_256_GCM", dtls: String = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384") {
        engine.createPeerConnection(true, 2_500_000)
        event(DV_ENGINE_CONNECTION, text = "connected")
        event(DV_ENGINE_DONE, door.lastRequest, text = """[{"type":"transport","id":"T1","timestamp":1.5,"srtpCipher":"$srtp","dtlsCipher":"$dtls"}]""")
    }

    @Test fun unreadableStatisticsCountAsWrongEncryption() {
        for (text in listOf("", "[{}]", "nonsense")) {
            seen.clear()
            val one = LinuxEngine(8, door, loop.newScheduler(), events, object : LinuxEngine.ScreenPicker {
                override fun picked(width: Int, height: Int) {}
                override fun gone() {}
            })
            one.createPeerConnection(true, null)
            one.onEvent(DV_ENGINE_CONNECTION, 0, 0, "", "connected")
            one.onEvent(DV_ENGINE_DONE, door.lastRequest, 0, "", text)
            assertEquals(listOf("rejected"), seen.filter { it == "rejected" || it == "verified" })
            assertFalse(one.isCipherVerified || door.audio || door.video)
        }
    }

    @Test fun anUnreadableReportIsSkipped() {
        engine.createPeerConnection(true, null)
        var reports = 0
        for (text in listOf("nonsense", """[{"type":"a","id":"b","timestamp":1.5,"x":nan}]""", """[{"type":"a","id":"b","timestamp":1.5}]""")) {
            engine.pollStats { report -> report(); reports++ }
            event(DV_ENGINE_DONE, door.lastRequest, text = text)
        }
        assertEquals(1, reports)
    }

    @Test fun nothingIsSentBeforeTheEncryptionIsChecked() {
        engine.createPeerConnection(true, null)
        engine.setAudioEnabled(true)
        engine.setVideoEnabled(true)
        event(DV_ENGINE_CONNECTION, text = "connected")
        assertFalse(door.audio || door.video)
        assertEquals(DV_SOURCE_NONE, door.source)
        event(DV_ENGINE_DONE, door.lastRequest, text =
            """[{"type":"transport","id":"T","srtpCipher":"AEAD_AES_256_GCM","dtlsCipher":"TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"}]""")
        assertTrue(engine.isCipherVerified && door.audio && door.video)
        assertEquals(DV_SOURCE_CAMERA, door.source)
        assertEquals(listOf("verified"), seen)
    }

    @Test fun weakOrMissingEncryptionIsRefused() {
        connect(srtp = "AES_CM_128_HMAC_SHA1_80")
        assertEquals(listOf("rejected"), seen)
        engine.setAudioEnabled(true)
        engine.setVideoEnabled(true)
        assertFalse(engine.isCipherVerified || door.audio || door.video)
        assertEquals(DV_SOURCE_NONE, door.source)
    }

    @Test fun candidatesWaitForTheOtherSidesDescription() {
        engine.createPeerConnection(false, null)
        engine.addRemoteIceCandidate("0", 0, "early")
        engine.setRemoteDescription(DescriptionType.OFFER, "v=0\r\n", DescriptionResult({ seen += "set" }, {}))
        assertFalse("candidate early" in door.calls)
        event(DV_ENGINE_DONE, door.lastRequest)
        assertTrue("candidate early" in door.calls)
        assertEquals(listOf("set"), seen)
        event(DV_ENGINE_DONE, door.lastRequest) // the same answer twice counts once
        assertEquals(1, seen.size)
    }

    @Test fun aShortGapIsNotALostConnection() {
        engine.createPeerConnection(true, null)
        event(DV_ENGINE_ICE, text = "disconnected")
        event(DV_ENGINE_ICE, text = "connected")
        now = 2000; loop.tick()
        assertEquals(emptyList<String>(), seen)
        event(DV_ENGINE_ICE, text = "disconnected")
        now = 3001; loop.tick()
        assertEquals(listOf("lost"), seen)
    }

    @Test fun aCameraThatIsOffIsClosed() {
        connect()
        engine.setVideoEnabled(false)
        assertFalse(door.video)
        assertEquals(DV_SOURCE_NONE, door.source)
        event(DV_ENGINE_CAMERA_LOST)
        assertFalse("camera lost" in seen)
    }

    @Test fun fullHdChangesTheCameraSize() {
        connect()
        engine.setCameraOutput(VideoQualityMode.FHD, QualityRung.P1080_30, false, null)
        assertTrue("source 1 1920x1080" in door.calls)
    }

    @Test fun aScreenIsSentOnlyAfterItIsPickedAndTheCameraComesBack() {
        connect()
        engine.pickScreen()
        assertEquals(DV_SOURCE_CAMERA, door.source)
        event(DV_ENGINE_SCREEN_STARTED, number = 2560, extra = "1440")
        assertTrue("picked 2560x1440" in seen)
        engine.startScreenShare(2560, 1440)
        assertEquals(DV_SOURCE_SCREEN, door.source)
        assertTrue("output 1920x1080@30" in door.calls)
        engine.setVideoEnabled(false) // the camera's switch does not stop the screen
        assertEquals(DV_SOURCE_SCREEN, door.source)
        engine.stopScreenShare()
        assertTrue("pick false" in door.calls)
        engine.setVideoEnabled(true)
        assertEquals(DV_SOURCE_CAMERA, door.source)
    }

    @Test fun aClosedEngineIsSilent() {
        connect()
        engine.close()
        engine.close()
        assertEquals(1, door.calls.count { it == "close" })
        seen.clear()
        event(DV_ENGINE_ICE, text = "failed")
        event(DV_ENGINE_CANDIDATE, text = "x")
        assertEquals(emptyList<String>(), seen)
        assertFalse(engine.dataPipe.isOpen)
    }

    @Test fun anEngineThatCannotOpenIsAnError() {
        door.canOpen = false
        assertThrows<IllegalStateException> { engine.createPeerConnection(true, null) }
        engine.close()
        assertFalse("close" in door.calls)
    }
}
