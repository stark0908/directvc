package com.directvc.call

import com.directvc.SdpObserverAdapter
import com.directvc.media.CodecErrorHandler
import com.directvc.media.QualityRung
import com.directvc.media.VideoQualityMode
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoCodecStatus

/** Android's WebRTC engine, in the shared code's terms. */
class AndroidCallEngine(val webRtc: IWebRtcEngine) : CallEngine, MediaEngine by webRtc {
    override val dataPipe: DataPipe? get() = webRtc.dataChannel?.let(::WebRtcDataPipe)
    override fun isIceConnectingOrConnected() = webRtc.isIceConnectingOrConnected()
    override fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int?) = webRtc.createPeerConnection(isOfferer, startingBitrateBps)
    override fun createOffer(isIceRestart: Boolean, result: DescriptionResult) = webRtc.createOffer(observer("CreateOffer", result), isIceRestart)
    override fun createAnswer(result: DescriptionResult) = webRtc.createAnswer(observer("CreateAnswer", result))
    override fun setLocalDescription(type: DescriptionType, sdp: String, result: DescriptionResult) =
        webRtc.setLocalDescription(SessionDescription(type.webRtc, sdp), observer("SetLocal", result))
    override fun setRemoteDescription(type: DescriptionType, sdp: String, result: DescriptionResult) =
        webRtc.setRemoteDescription(SessionDescription(type.webRtc, sdp), observer("SetRemote", result))
    override fun addRemoteIceCandidate(mid: String, mline: Int, candidate: String) = webRtc.addRemoteIceCandidate(IceCandidate(mid, mline, candidate))
    override fun switchCamera() = webRtc.switchCamera()
    override fun requestKeyframe() = webRtc.requestKeyframe()
    override fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int?) =
        webRtc.setCameraOutput(mode, rung, thermalLimited, capKbps)
    override fun pollStats(callback: (() -> StatsReport) -> Unit) = webRtc.pollStatsReport { report -> callback { report.shared() } }
    override fun reinitializeDecoder() = webRtc.reinitializeDecoder()
    override fun close() = webRtc.close()

    private val DescriptionType.webRtc get() = when (this) {
        DescriptionType.OFFER -> SessionDescription.Type.OFFER
        DescriptionType.ANSWER -> SessionDescription.Type.ANSWER
    }

    private fun observer(tag: String, result: DescriptionResult): SdpObserver = object : SdpObserverAdapter(tag, { result.failed() }) {
        override fun onCreateSuccess(desc: SessionDescription) = result.done(desc.description)
        override fun onSetSuccess() = result.done("")
    }
}

/** Passes WebRTC's callbacks on in the shared code's terms. */
class WebRtcEvents(private val events: CallEngineEvents) : WebRtcEventListener, CodecErrorHandler {
    override fun onLocalDescriptionCreated(sdp: SessionDescription) {}
    override fun onLocalIceCandidateGathered(candidate: IceCandidate) =
        events.onLocalIceCandidateGathered(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
    override fun onIceGatheringCompleted() = events.onIceGatheringCompleted()
    override fun onP2PMediaConnected() = events.onP2PMediaConnected()
    override fun onConnectionLostTriggerReconnect() = events.onConnectionLostTriggerReconnect()
    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) = events.onMediaCiphersVerified(srtpCipher, dtlsCipher)
    override fun onCipherNegotiationRejected(reason: String) = events.onCipherNegotiationRejected(reason)
    override fun onDataChannel(dc: DataChannel) = events.onDataChannel(WebRtcDataPipe(dc))
    override fun onCameraFacingChanged(isFrontCamera: Boolean) = events.onCameraFacingChanged(isFrontCamera)
    override fun onCameraLost() = events.onCameraLost()
    override fun onVideoEncoderFatalError(status: VideoCodecStatus) = events.onVideoEncoderFatalError()
    override fun onVideoDecoderFatalError(status: VideoCodecStatus) = events.onVideoDecoderFatalError()
}
