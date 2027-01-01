@file:OptIn(ExperimentalForeignApi::class)

package com.directvc.linux

import com.directvc.call.CallEngine
import com.directvc.call.CallEngineEvents
import com.directvc.call.DataPipe
import com.directvc.call.DescriptionResult
import com.directvc.call.DescriptionType
import com.directvc.call.IceDiagnostics
import com.directvc.call.RemoteIceCandidateQueue
import com.directvc.call.Stats
import com.directvc.call.StatsReport
import com.directvc.common.typeName
import com.directvc.door.DV_ENGINE_CAMERA_LOST
import com.directvc.door.DV_ENGINE_CANDIDATE
import com.directvc.door.DV_ENGINE_CHANNEL
import com.directvc.door.DV_ENGINE_CONNECTION
import com.directvc.door.DV_ENGINE_DECODER_LOST
import com.directvc.door.DV_ENGINE_DONE
import com.directvc.door.DV_ENGINE_ENCODER_LOST
import com.directvc.door.DV_ENGINE_FAILED
import com.directvc.door.DV_ENGINE_GATHERED
import com.directvc.door.DV_ENGINE_ICE
import com.directvc.door.DV_ENGINE_MESSAGE
import com.directvc.door.DV_ENGINE_SCREEN_STARTED
import com.directvc.door.DV_ENGINE_SCREEN_STOPPED
import com.directvc.door.DV_SOURCE_CAMERA
import com.directvc.door.DV_SOURCE_NONE
import com.directvc.door.DV_SOURCE_SCREEN
import com.directvc.json.JSONObject
import com.directvc.log.DeviceLog
import com.directvc.media.AudioConfig
import com.directvc.media.BitrateBounds
import com.directvc.media.QualityRung
import com.directvc.media.ScreenShareConfig
import com.directvc.media.VideoConfig
import com.directvc.media.VideoOutputController
import com.directvc.media.VideoOutputSink
import com.directvc.media.VideoQualityMode
import com.directvc.security.CipherValidationResult
import com.directvc.security.MediaSecurityValidator
import com.directvc.session.SessionScheduler
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * The rules of one direct connection on Linux: nothing is sent before the encryption is checked, candidates
 * wait for the other side's description, and the picture follows [VideoOutputController].
 * The C++ side, reached through [door], only does what it is told. Main thread only.
 */
class LinuxEngine(
    private val id: Long,
    private val door: EngineDoor,
    private val scheduler: SessionScheduler,
    private val events: CallEngineEvents,
    private val picker: ScreenPicker
) : CallEngine {
    /** The user's answer to the system's question which screen or window to share. */
    interface ScreenPicker {
        fun picked(width: Int, height: Int)
        /** Nothing was picked, or the picked screen is gone. */
        fun gone()
    }

    override var isClosed = false
        private set
    override var isCipherVerified = false
        private set
    private var nextRequest = 1L
    private val requests = mutableMapOf<Long, Request>()
    private class Request(val done: (String) -> Unit, val failed: () -> Unit)
    private var ice = "new"
    private var audioWanted = true
    private var videoWanted = true
    private var sharing = false
    private var source = DV_SOURCE_NONE
    private var opened = false
    private val candidates = RemoteIceCandidateQueue<Triple<String, Int, String>> { (mid, line, text) -> door.candidate(id, mid, line, text) }
    private val channel = Channel()
    private val lostPath = Any()

    private val output = VideoOutputController(object : VideoOutputSink {
        override fun adaptOutput(width: Int, height: Int, fps: Int, cameraFloor: Boolean) = door.output(id, width, height, fps)
        override fun updateBitrate(bounds: BitrateBounds) = door.bitrate(id, bounds.minBps, bounds.startBps ?: 0, bounds.maxBps)
        override fun updateSender(bounds: BitrateBounds, fps: Int, sharing: Boolean) = door.sender(id, bounds.minBps, bounds.maxBps, fps)
        override fun changeCameraFormat(preferFhd: Boolean): Pair<Int, Int> {
            if (source == DV_SOURCE_CAMERA) showCamera(preferFhd)
            return cameraSize(preferFhd)
        }
        override fun selectScreenFormat(targetWidth: Int, targetHeight: Int): Triple<Int, Int, Int> {
            val (width, height) = ScreenShareConfig.calculateDimensions(targetWidth, targetHeight, targetWidth >= targetHeight)
            return Triple(width, height, ScreenShareConfig.FPS_MOTION)
        }
    })

    override val dataPipe: DataPipe get() = channel
    override fun isIceConnectingOrConnected() = ice in setOf("checking", "connected", "completed")

    override fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int?) {
        check(!isClosed && !opened) { "ENGINE_STATE" }
        check(door.open(id, isOfferer)) { "ENGINE_OPEN" }
        opened = true
        output.start(startingBitrateBps)
    }

    override fun createOffer(isIceRestart: Boolean, result: DescriptionResult) =
        door.create(id, request({ result.done(secured(it)) }, result.failed), offer = true, iceRestart = isIceRestart)

    override fun createAnswer(result: DescriptionResult) =
        door.create(id, request({ result.done(secured(it)) }, result.failed), offer = false, iceRestart = false)

    override fun setLocalDescription(type: DescriptionType, sdp: String, result: DescriptionResult) =
        door.describe(id, request(result.done, result.failed), local = true, offer = type == DescriptionType.OFFER, sdp = secured(sdp))

    override fun setRemoteDescription(type: DescriptionType, sdp: String, result: DescriptionResult) {
        candidates.beginDescription()
        val request = request({ candidates.descriptionSucceeded(); result.done(it) }, result.failed)
        door.describe(id, request, local = false, offer = type == DescriptionType.OFFER, sdp = secured(sdp))
    }

    private fun secured(sdp: String) = AudioConfig.enforceAudioSdp(MediaSecurityValidator.enforceSdpSecurity(sdp))

    private fun request(done: (String) -> Unit, failed: () -> Unit): Long =
        nextRequest++.also { requests[it] = Request(done, failed) }

    override fun addRemoteIceCandidate(mid: String, mline: Int, candidate: String) {
        if (!isClosed) candidates.add(Triple(mid, mline, candidate))
    }

    override fun setAudioEnabled(enabled: Boolean) {
        audioWanted = enabled
        if (opened) door.audio(id, !isClosed && isCipherVerified && enabled)
    }

    override fun setVideoEnabled(enabled: Boolean) {
        videoWanted = enabled
        if (sharing || !opened) return
        val active = !isClosed && isCipherVerified && enabled
        door.video(id, active)
        // A camera that is not needed is closed, so its light is off.
        if (active) showCamera(output.mode == VideoQualityMode.FHD) else show(DV_SOURCE_NONE)
    }

    private fun cameraSize(fullHd: Boolean) = if (fullHd) VideoConfig.CAMERA_WIDTH_1080P to VideoConfig.CAMERA_HEIGHT_1080P
        else VideoConfig.CAMERA_WIDTH_720P to VideoConfig.CAMERA_HEIGHT_720P

    private fun showCamera(fullHd: Boolean) {
        val (width, height) = cameraSize(fullHd)
        output.setCameraCaptureSize(width, height)
        show(DV_SOURCE_CAMERA, width, height)
    }

    private fun show(source: Int, width: Int = 0, height: Int = 0) {
        this.source = source
        door.source(id, source, width, height, VideoConfig.CAMERA_FPS_TARGET)
    }

    /** The system asks the user what to share. Nothing of it is sent before [startScreenShare]. */
    fun pickScreen() = door.pickScreen(id, true)
    fun cancelPick() = door.pickScreen(id, false)

    fun startScreenShare(width: Int, height: Int) {
        check(!isClosed && isCipherVerified) { "MEDIA_NOT_READY" }
        if (sharing) return
        sharing = true
        output.showScreen(width, height)
        show(DV_SOURCE_SCREEN)
    }

    override fun setScreenShareTrackEnabled(enabled: Boolean) {
        if (sharing) door.video(id, !isClosed && isCipherVerified && enabled)
    }

    override fun stopScreenShare() {
        if (!sharing) return
        sharing = false
        cancelPick()
        show(DV_SOURCE_NONE)
        output.showCamera()
        // MediaController reapplies the current camera policy after stopping capture.
    }

    override fun switchCamera() = door.nextCamera(id)
    override fun requestKeyframe() = door.keyframe(id)
    /** The decoder on the C++ side restarts itself with the next key picture, which the caller asks for. */
    override fun reinitializeDecoder() = true

    override fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int?) {
        if (!isClosed) output.setCameraOutput(mode, rung, thermalLimited, capKbps)
    }

    override fun pollStats(callback: (report: () -> StatsReport) -> Unit) {
        // One that cannot be read counts as one that never came.
        readStats { report -> if (report != null) callback { report } }
    }

    private fun readStats(done: (StatsReport?) -> Unit) {
        if (!isClosed) door.stats(id, request({ done(readable(it)) }, {}))
    }

    /** Called for everything the C++ side reports about this engine. */
    fun onEvent(kind: Int, request: Long, number: Int, extra: String, text: String) {
        if (isClosed) return
        when (kind) {
            DV_ENGINE_DONE -> requests.remove(request)?.done?.invoke(text)
            DV_ENGINE_FAILED -> requests.remove(request)?.failed?.invoke()
            DV_ENGINE_CANDIDATE -> events.onLocalIceCandidateGathered(extra, number, text)
            DV_ENGINE_GATHERED -> events.onIceGatheringCompleted()
            DV_ENGINE_ICE -> onIce(text)
            DV_ENGINE_CONNECTION -> {
                DeviceLog.logPeerConnection(text.uppercase())
                if (text == "connected") checkCiphers()
            }
            DV_ENGINE_CHANNEL -> channel.changed(number == 1)
            DV_ENGINE_MESSAGE -> channel.received(text)
            DV_ENGINE_CAMERA_LOST -> if (source == DV_SOURCE_CAMERA) events.onCameraLost()
            DV_ENGINE_ENCODER_LOST -> events.onVideoEncoderFatalError()
            DV_ENGINE_DECODER_LOST -> events.onVideoDecoderFatalError()
            DV_ENGINE_SCREEN_STARTED -> {
                val height = extra.toIntOrNull() ?: 0
                if (sharing) output.showScreen(number, height) else picker.picked(number, height)
            }
            DV_ENGINE_SCREEN_STOPPED -> picker.gone()
        }
    }

    private fun onIce(state: String) {
        ice = state
        DeviceLog.logIceConnection(state.uppercase())
        scheduler.cancel(lostPath)
        when (state) {
            // A short gap often heals by itself.
            "disconnected" -> scheduler.postDelayed(1000, lostPath) { if (!isClosed) events.onConnectionLostTriggerReconnect() }
            "failed" -> {
                pollStats { report -> DeviceLog.logIcePairSummary(IceDiagnostics.summarizeFailedPairs(report())) }
                events.onConnectionLostTriggerReconnect()
            }
        }
    }

    private fun readable(text: String): StatsReport? = try {
        parseStats(text)
    } catch (e: Exception) {
        DeviceLog.logError("Statistics", e.typeName)
        null
    }

    /** Sound and picture stay off until the connection is known to use the one allowed encryption. */
    private fun checkCiphers() = readStats { report ->
        // Without readable statistics the encryption is unknown, and that is refused below.
        val transports = report?.statsMap?.values.orEmpty().filter { it.type == "transport" }
        val srtp = transports.firstNotNullOfOrNull { (it.members["srtpCipher"] as? String)?.ifBlank { null } }
        val dtls = transports.firstNotNullOfOrNull { (it.members["dtlsCipher"] as? String)?.ifBlank { null } }
        DeviceLog.logMediaSecurity(dtls ?: "UNKNOWN", srtp ?: "UNKNOWN")
        when (val result = MediaSecurityValidator.validateNegotiatedCiphers(srtp, dtls)) {
            is CipherValidationResult.Allowed -> {
                isCipherVerified = true
                setAudioEnabled(audioWanted)
                setVideoEnabled(videoWanted)
                events.onMediaCiphersVerified(requireNotNull(srtp), requireNotNull(dtls))
            }
            is CipherValidationResult.Rejected -> {
                isCipherVerified = false
                door.audio(id, false)
                door.video(id, false)
                DeviceLog.logSecurityRejected(result.reason)
                events.onCipherNegotiationRejected(result.reason)
            }
        }
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        sharing = false
        scheduler.cancel(lostPath)
        requests.clear()
        candidates.clear()
        channel.changed(false)
        if (opened) door.close(id)
    }

    private inner class Channel : DataPipe {
        private var onState: (() -> Unit)? = null
        private var onMessage: ((ByteArray) -> Unit)? = null
        override var isOpen = false
            private set
        override fun send(data: ByteArray) = isOpen && !isClosed && door.sendMessage(id, data.decodeToString())
        override fun listen(onState: () -> Unit, onMessage: (ByteArray) -> Unit) { this.onState = onState; this.onMessage = onMessage }
        override fun stopListening() { onState = null; onMessage = null }
        override fun close() { isOpen = false } // the C++ side closes it with the connection
        fun changed(open: Boolean) { isOpen = open; onState?.invoke() }
        fun received(text: String) { onMessage?.invoke(text.encodeToByteArray()) }
    }

    internal companion object {
        /** WebRTC writes its statistics as a list of objects, each with its own type and id. */
        fun parseStats(text: String): StatsReport {
            val list = JSONObject("{\"list\":$text}").getJSONArray("list")
            return StatsReport((0 until list.length()).associate { at ->
                val item = list.getJSONObject(at)
                val members = item.names.associateWith { item.get(it) }
                item.getString("id") to Stats(item.getString("type"), item.getString("id"), members - setOf("id", "type", "timestamp"))
            })
        }
    }
}

/** The engine half of door.h. */
interface EngineDoor {
    fun open(id: Long, offerer: Boolean): Boolean
    fun close(id: Long)
    fun show(id: Long)
    fun create(id: Long, request: Long, offer: Boolean, iceRestart: Boolean)
    fun describe(id: Long, request: Long, local: Boolean, offer: Boolean, sdp: String)
    fun candidate(id: Long, mid: String, mline: Int, candidate: String)
    fun sendMessage(id: Long, text: String): Boolean
    fun audio(id: Long, on: Boolean)
    fun video(id: Long, on: Boolean)
    fun source(id: Long, source: Int, width: Int, height: Int, fps: Int)
    fun nextCamera(id: Long)
    fun pickScreen(id: Long, on: Boolean)
    fun output(id: Long, width: Int, height: Int, fps: Int)
    fun bitrate(id: Long, min: Int, start: Int, max: Int): Boolean
    fun sender(id: Long, min: Int, max: Int, fps: Int): Boolean
    fun keyframe(id: Long)
    fun stats(id: Long, request: Long)
}
