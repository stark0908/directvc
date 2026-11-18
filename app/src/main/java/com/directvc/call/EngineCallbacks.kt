package com.directvc.call

import com.directvc.media.CodecErrorHandler
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.SessionDescription
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoTrack

/** Every callback, including codecs and ICE, is fenced by engine and attempt identity. */
class EngineCallbacks(
    private val scope: CallCallbackScope,
    private val token: CallCallbackScope.Engine,
    private val events: WebRtcEventListener,
    private val codecs: CodecErrorHandler
) : WebRtcEventListener, CodecErrorHandler {
    override fun onLocalDescriptionCreated(sdp: SessionDescription) = scope.post(token) { events.onLocalDescriptionCreated(sdp) }
    override fun onLocalIceCandidateGathered(candidate: IceCandidate) = scope.post(token) { events.onLocalIceCandidateGathered(candidate) }
    override fun onIceGatheringCompleted() = scope.post(token) { events.onIceGatheringCompleted() }
    override fun onP2PMediaConnected() = scope.post(token) { events.onP2PMediaConnected() }
    override fun onConnectionLostTriggerReconnect() = scope.post(token) { events.onConnectionLostTriggerReconnect() }
    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) = scope.post(token) { events.onMediaCiphersVerified(srtpCipher, dtlsCipher) }
    override fun onCipherNegotiationRejected(reason: String) = scope.post(token) { events.onCipherNegotiationRejected(reason) }
    override fun onRemoteVideoTrack(track: VideoTrack) = scope.post(token) { events.onRemoteVideoTrack(track) }
    override fun onDataChannel(dc: DataChannel) = scope.post(token) { events.onDataChannel(dc) }
    override fun onCameraFacingChanged(isFrontCamera: Boolean) = scope.post(token) { events.onCameraFacingChanged(isFrontCamera) }
    override fun onCameraLost() = scope.post(token) { events.onCameraLost() }
    override fun onVideoEncoderFatalError(status: VideoCodecStatus) = scope.post(token) { codecs.onVideoEncoderFatalError(status) }
    override fun onVideoDecoderFatalError(status: VideoCodecStatus) = scope.post(token) { codecs.onVideoDecoderFatalError(status) }
}
