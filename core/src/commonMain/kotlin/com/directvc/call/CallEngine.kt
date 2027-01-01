package com.directvc.call

import com.directvc.media.QualityRung
import com.directvc.media.VideoQualityMode

enum class DescriptionType { OFFER, ANSWER }

/** How one step of the media setup ended. Called at most once, on any thread. */
class DescriptionResult(val done: (sdp: String) -> Unit, val failed: () -> Unit)

/** One direct connection with its media. Each app wraps its own WebRTC library. */
interface CallEngine : MediaEngine {
    /** The message channel, if this side creates it. The other side gets it from [CallEngineEvents.onDataChannel]. */
    val dataPipe: DataPipe?
    fun isIceConnectingOrConnected(): Boolean
    fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int?)
    fun createOffer(isIceRestart: Boolean, result: DescriptionResult)
    fun createAnswer(result: DescriptionResult)
    fun setLocalDescription(type: DescriptionType, sdp: String, result: DescriptionResult)
    fun setRemoteDescription(type: DescriptionType, sdp: String, result: DescriptionResult)
    fun addRemoteIceCandidate(mid: String, mline: Int, candidate: String)
    fun switchCamera()
    fun requestKeyframe()
    fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int?)
    /** [callback] may come on any thread and reads the report only when it needs it. */
    fun pollStats(callback: (report: () -> StatsReport) -> Unit)
    fun reinitializeDecoder(): Boolean
    fun close()
}

/** What an engine reports, on any thread. */
interface CallEngineEvents {
    fun onLocalIceCandidateGathered(mid: String, mline: Int, candidate: String)
    fun onIceGatheringCompleted()
    fun onP2PMediaConnected()
    fun onConnectionLostTriggerReconnect()
    fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String)
    fun onCipherNegotiationRejected(reason: String)
    fun onDataChannel(pipe: DataPipe) {}
    fun onCameraFacingChanged(isFrontCamera: Boolean) {}
    /** The camera was taken by another app or failed; capture has stopped. */
    fun onCameraLost() {}
    fun onVideoEncoderFatalError()
    fun onVideoDecoderFatalError()
}

/** Every callback, including codecs and ICE, is fenced by engine and attempt identity. */
class ScopedEngineEvents(
    private val scope: CallCallbackScope,
    private val token: CallCallbackScope.Engine,
    private val events: CallEngineEvents
) : CallEngineEvents {
    override fun onLocalIceCandidateGathered(mid: String, mline: Int, candidate: String) =
        scope.post(token) { events.onLocalIceCandidateGathered(mid, mline, candidate) }
    override fun onIceGatheringCompleted() = scope.post(token) { events.onIceGatheringCompleted() }
    override fun onP2PMediaConnected() = scope.post(token) { events.onP2PMediaConnected() }
    override fun onConnectionLostTriggerReconnect() = scope.post(token) { events.onConnectionLostTriggerReconnect() }
    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) =
        scope.post(token) { events.onMediaCiphersVerified(srtpCipher, dtlsCipher) }
    override fun onCipherNegotiationRejected(reason: String) = scope.post(token) { events.onCipherNegotiationRejected(reason) }
    override fun onDataChannel(pipe: DataPipe) = scope.post(token) { events.onDataChannel(pipe) }
    override fun onCameraFacingChanged(isFrontCamera: Boolean) = scope.post(token) { events.onCameraFacingChanged(isFrontCamera) }
    override fun onCameraLost() = scope.post(token) { events.onCameraLost() }
    override fun onVideoEncoderFatalError() = scope.post(token) { events.onVideoEncoderFatalError() }
    override fun onVideoDecoderFatalError() = scope.post(token) { events.onVideoDecoderFatalError() }
}
