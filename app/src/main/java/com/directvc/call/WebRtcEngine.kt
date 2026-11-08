package com.directvc.call

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import com.directvc.media.AudioConfig
import com.directvc.media.CodecErrorHandler
import com.directvc.media.CodecUtils
import com.directvc.media.CustomHardwareVideoDecoderFactory
import com.directvc.media.CustomHardwareVideoEncoderFactory
import com.directvc.media.ScreenShareConfig
import com.directvc.media.VideoConfig
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CryptoOptions
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtcCertificatePem
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

interface WebRtcEventListener {
    fun onLocalDescriptionCreated(sdp: SessionDescription)
    fun onLocalIceCandidateGathered(candidate: IceCandidate)
    fun onIceGatheringCompleted()
    fun onP2PMediaConnected()
    fun onConnectionLostTriggerReconnect()
    fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String)
    fun onCipherNegotiationRejected(reason: String)
    fun onRemoteVideoTrack(track: VideoTrack) {}
    fun onDataChannel(dc: DataChannel) {}
}

interface IWebRtcEngine {
    val isClosed: Boolean
    val isVideoSupported: Boolean
        get() = true
    val dataChannel: DataChannel?
    fun attachLocalSink(sink: VideoSink) {}
    fun attachRemoteSink(sink: VideoSink) {}
    fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int = VideoConfig.BITRATE_TARGET_WIFI_5G_BPS)
    fun createOffer(sdpObserver: SdpObserver, isIceRestart: Boolean = false)
    fun createAnswer(sdpObserver: SdpObserver)
    fun setLocalDescription(sdp: SessionDescription, sdpObserver: SdpObserver)
    fun setRemoteDescription(sdp: SessionDescription, sdpObserver: SdpObserver)
    fun addRemoteIceCandidate(candidate: IceCandidate)
    fun setAudioEnabled(enabled: Boolean)
    fun setVideoEnabled(enabled: Boolean)
    fun switchCamera(handler: CameraVideoCapturer.CameraSwitchHandler? = null)
    fun requestKeyframe()
    fun setVideoQualityMode(is1080p: Boolean) {}
    fun applyThermalMitigation(scaleDownTo720p: Boolean, targetFps: Int)
    fun startScreenShare(
        mediaProjectionPermissionResultData: Intent,
        targetWidth: Int,
        targetHeight: Int,
        projectionCallback: MediaProjection.Callback
    )
    fun updateScreenShareResolution(targetWidth: Int, targetHeight: Int)
    fun stopScreenShare()
    fun pollStatsSummary(onSample: ((codec: String?, enc: String?, dec: String?, txKbps: Long, rxKbps: Long, txFps: Double, rxFps: Double) -> Unit)? = null) {}
    fun pollWatchdogMetrics(onSample: (audioPackets: Long, videoPackets: Long, framesDecoded: Long, bweKbps: Int) -> Unit) {}
    fun pollStatsReport(callback: (org.webrtc.RTCStatsReport) -> Unit) {}
    fun reinitializeDecoder(): Boolean = false
    fun close()
}

class WebRtcEngine(
    private val context: Context,
    private val eglBase: EglBase,
    private val listener: WebRtcEventListener,
    private val codecErrorHandler: CodecErrorHandler,
    private val handler: Handler = Handler(Looper.getMainLooper())
) : IWebRtcEngine {

    override var isClosed: Boolean = false
        private set

    private var factory: PeerConnectionFactory? = null
    var peerConnection: PeerConnection? = null
        private set

    private var audioSource: AudioSource? = null
    var localAudioTrack: AudioTrack? = null
        private set

    private var videoSource: VideoSource? = null
    var localVideoTrack: VideoTrack? = null
        private set

    private var videoCapturer: CameraVideoCapturer? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var is1080pMode: Boolean = false

    private var localSink: VideoSink? = null
    private var remoteSink: VideoSink? = null
    var remoteVideoTrack: VideoTrack? = null
        private set

    var isScreenSharing: Boolean = false
        private set

    override var dataChannel: DataChannel? = null
        private set

    var isDisconnectedFromDaemon = false
        private set

    override fun attachLocalSink(sink: VideoSink) {
        localSink = sink
        localVideoTrack?.addSink(sink)
    }

    override fun attachRemoteSink(sink: VideoSink) {
        remoteSink = sink
        remoteVideoTrack?.addSink(sink)
    }

    val encoderFactory: CustomHardwareVideoEncoderFactory by lazy {
        CustomHardwareVideoEncoderFactory(eglBase.eglBaseContext, codecErrorHandler)
    }
    val decoderFactory: CustomHardwareVideoDecoderFactory by lazy {
        CustomHardwareVideoDecoderFactory(eglBase.eglBaseContext, codecErrorHandler)
    }
    override val isVideoSupported: Boolean
        get() = encoderFactory.supportedCodecs.isNotEmpty()

    init {
        initializePeerConnectionFactory()
    }

    private fun initializePeerConnectionFactory() {
        val options = PeerConnectionFactory.InitializationOptions.builder(context)
            .setEnableInternalTracer(false)
            .setFieldTrials("WebRTC-StunKeepAliveIntervalMs/5000/WebRTC-Audio-Red-Send/Enabled/WebRTC-Audio-Red-Receive/Enabled/")
            .createInitializationOptions()
        PeerConnectionFactory.initialize(options)

        val pcfOptions = PeerConnectionFactory.Options().apply {
            disableNetworkMonitor = false
        }

        val useHardwareAec = AudioConfig.usePlatformHardwareAec &&
            try { JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported() } catch (_: Throwable) { false }

        val adm = try {
            JavaAudioDeviceModule.builder(context)
                .setSampleRate(AudioConfig.SAMPLE_RATE_HZ)
                .setUseStereoInput(false)
                .setUseStereoOutput(false)
                .setUseHardwareAcousticEchoCanceler(useHardwareAec)
                .setUseHardwareNoiseSuppressor(useHardwareAec && try { JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported() } catch (_: Throwable) { false })
                .createAudioDeviceModule()
        } catch (_: Throwable) {
            null
        }

        val builder = PeerConnectionFactory.builder()
            .setOptions(pcfOptions)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)

        audioDeviceModule = adm
        if (adm != null) {
            builder.setAudioDeviceModule(adm)
        }

        factory = builder.createPeerConnectionFactory()
    }

    override fun reinitializeDecoder(): Boolean {
        return decoderFactory.reinitializeDecoder()
    }

    override fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int) {
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            // Continual ICE gathering (Section 2.2 & 7.2)
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceCandidatePoolSize = 2
            disableIPv6OnWifi = false
            maxIPv6Networks = 5

            // Section 2.1 & Phase 15.2: Raise receiving timeout to 5000ms and ping interval to 2000ms
            iceConnectionReceivingTimeout = 5000
            iceBackupCandidatePairPingInterval = 2000

            // Section 3.3: Media Stream Security: Ephemeral DTLS keys, ECDSA certificates, AES-256-GCM
            try {
                certificate = RtcCertificatePem.generateCertificate(PeerConnection.KeyType.ECDSA)
            } catch (_: Throwable) {}

            cryptoOptions = CryptoOptions.builder()
                .setEnableGcmCryptoSuites(true)
                .setPreferGcmCryptoSuites(true)
                .setEnableAes128Sha1_80CryptoCipher(false)
                .setEnableAes128Sha1_32CryptoCipher(false)
                .setEnableEncryptedRtpHeaderExtensions(true)
                .createCryptoOptions()

            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
        }

        val pcObserver = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                handler.post { listener.onLocalIceCandidateGathered(candidate) }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                com.directvc.log.DeviceLog.logIceGathering(state.name)
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    handler.post { listener.onIceGatheringCompleted() }
                }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                com.directvc.log.DeviceLog.logIceConnection(state.name)
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED -> {
                        // Section 1.1 & 7.3: ICE established; full media activation awaits PeerConnectionState.CONNECTED (DTLS completion)
                        isDisconnectedFromDaemon = true
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        // Grace period of 1 second before triggering restart (Section 2.2)
                        handler.postDelayed({
                            if (peerConnection?.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED) {
                                listener.onConnectionLostTriggerReconnect()
                            }
                        }, 1000)
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        handler.post { listener.onConnectionLostTriggerReconnect() }
                    }
                    else -> {}
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                com.directvc.log.DeviceLog.logPeerConnection(newState.name)
                if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
                    isDisconnectedFromDaemon = true
                    verifyNegotiatedCiphers()
                    handler.post { listener.onP2PMediaConnected() }
                }
            }

            override fun onDataChannel(dc: DataChannel) {
                dataChannel = dc
                listener.onDataChannel(dc)
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onAddStream(stream: org.webrtc.MediaStream) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    remoteVideoTrack = track
                    remoteSink?.let { track.addSink(it) }
                    listener.onRemoteVideoTrack(track)
                }
            }
        }

        val pc = factory!!.createPeerConnection(rtcConfig, pcObserver)
            ?: throw IllegalStateException("Failed to create PeerConnection")
        peerConnection = pc

        setupAudioAndVideoTracks(pc, startingBitrateBps)

        if (isOfferer) {
            val dcInit = DataChannel.Init().apply {
                ordered = true
                negotiated = false
            }
            dataChannel = pc.createDataChannel("directvc-control", dcInit)
        }
    }

    private fun setupAudioAndVideoTracks(pc: PeerConnection, startingBitrateBps: Int) {
        val f = factory ?: return

        // Audio setup: Opus 48 kHz mono 32 kbps CBR, DTX OFF (Section 5)
        // Enable echo cancellation and noise suppression; WebRTC delegates to hardware AEC/NS
        // when available in the AudioDeviceModule and falls back cleanly to software APM.
        val audioConstraints = MediaConstraints().apply {
            optional.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            optional.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            optional.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        }

        audioSource = f.createAudioSource(audioConstraints)
        val audioTrack = f.createAudioTrack("directvc_audio", audioSource)
        audioTrack.setEnabled(false) // Section 3.3: Disabled until DTLS/SRTP cipher is verified
        localAudioTrack = audioTrack
        pc.addTrack(audioTrack, listOf("directvc_stream"))

        // Section 3.3: If hardware video is available, set up camera track; otherwise stay audio only
        if (isVideoSupported) {
            // Video setup: Camera feed (1080p at 24-30 fps, Section 4.3)
            videoSource = f.createVideoSource(false)
            val videoTrack = f.createVideoTrack("directvc_video", videoSource)
            videoTrack.setEnabled(false) // Section 3.3: Disabled until DTLS/SRTP cipher is verified
            localVideoTrack = videoTrack
            localSink?.let { videoTrack.addSink(it) }
            pc.addTrack(videoTrack, listOf("directvc_stream"))

            // Apply video bitrate bounds, starting bitrate, and degradation preference (Section 4.3)
            configureVideoSenderParameters(pc, startingBitrateBps)

            // Start camera capture using zero-copy SurfaceTexture
            startCameraCapture()
        }

        // Apply Opus audio bitrate (32 kbps CBR) and priority protection
        configureAudioSenderParameters(pc)
    }

    private fun configureAudioSenderParameters(pc: PeerConnection) {
        for (sender in pc.senders) {
            val track = sender.track()
            if (track is AudioTrack) {
                val params = sender.parameters
                for (encoding in params.encodings) {
                    encoding.minBitrateBps = AudioConfig.BITRATE_BPS
                    encoding.maxBitrateBps = AudioConfig.BITRATE_BPS // 32 kbps CBR (Section 5)
                    encoding.bitratePriority = 2.0 // Protect audio allocation over video
                }
                sender.parameters = params
            }
        }
    }

    private fun configureVideoSenderParameters(pc: PeerConnection, startingBitrateBps: Int) {
        val minBps = if (is1080pMode) VideoConfig.BITRATE_1080P_MIN else VideoConfig.BITRATE_720P_MIN
        val maxBps = if (is1080pMode) VideoConfig.BITRATE_1080P_MAX else VideoConfig.BITRATE_720P_MAX
        val initialBitrate = startingBitrateBps.coerceIn(minBps, maxBps)

        pc.setBitrate(
            minBps,
            initialBitrate,
            maxBps
        )

        for (sender in pc.senders) {
            val track = sender.track()
            if (track is VideoTrack) {
                val params = sender.parameters
                // Section 4.3: Preserve frame rate for camera
                params.degradationPreference = VideoConfig.CAMERA_DEGRADATION_PREFERENCE
                for (encoding in params.encodings) {
                    encoding.minBitrateBps = minBps
                    encoding.maxBitrateBps = maxBps
                    encoding.maxFramerate = VideoConfig.CAMERA_FPS_TARGET
                }
                sender.parameters = params
            }
        }
    }

    fun startCameraCapture() {
        try {
            if (videoCapturer == null) {
                val enumerator = Camera2Enumerator(context)
                val deviceNames = enumerator.deviceNames
                val frontCamera = deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                    ?: deviceNames.firstOrNull()

                if (frontCamera != null) {
                    videoCapturer = enumerator.createCapturer(frontCamera, null)
                    if (surfaceTextureHelper == null) {
                        surfaceTextureHelper = SurfaceTextureHelper.create("DirectVCCaptureThread", eglBase.eglBaseContext)
                    }
                    videoCapturer?.initialize(surfaceTextureHelper, context, videoSource?.capturerObserver)

                    val activeEncoder = encoderFactory.supportedHardware.let {
                        if (it.hasH265) it.h265EncoderName else it.h264EncoderName
                    }
                    val (camW, camH, camFps) = CodecUtils.selectCameraResolution(activeEncoder, is1080pMode)
                    videoCapturer?.startCapture(camW, camH, camFps)
                }
            }
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("CameraCapture", t.javaClass.simpleName)
        }
    }

    fun stopCameraCapture() {
        try {
            videoCapturer?.stopCapture()
        } catch (_: Throwable) {}
    }

    override fun switchCamera(handler: CameraVideoCapturer.CameraSwitchHandler?) {
        try {
            videoCapturer?.switchCamera(handler)
        } catch (_: Throwable) {}
    }

    override fun requestKeyframe() {
        try {
            encoderFactory.requestKeyframe()
            val bundle = android.os.Bundle().apply {
                putInt(android.media.MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            org.webrtc.DirectVcMediaCodecCustomizer.requestSyncFrame(bundle)
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("RequestKeyframe", t.javaClass.simpleName)
        }
    }

    override fun pollStatsReport(callback: (org.webrtc.RTCStatsReport) -> Unit) {
        peerConnection?.getStats { report ->
            callback(report)
        }
    }

    override fun pollWatchdogMetrics(onSample: (audioPackets: Long, videoPackets: Long, framesDecoded: Long, bweKbps: Int) -> Unit) {
        peerConnection?.getStats { report ->
            var audioPackets = 0L
            var videoPackets = 0L
            var framesDecoded = 0L
            var bweKbps = 0

            for (stat in report.statsMap.values) {
                if (stat.type == "inbound-rtp") {
                    val kind = stat.members["kind"] as? String
                    val packets = (stat.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                    if (kind == "audio") {
                        audioPackets += packets
                    } else if (kind == "video") {
                        videoPackets += packets
                        val decoded = (stat.members["framesDecoded"] as? Number)?.toLong() ?: 0L
                        framesDecoded += decoded
                    }
                } else if (stat.type == "candidate-pair") {
                    val isNominated = (stat.members["nominated"] as? Boolean) == true
                    val state = stat.members["state"] as? String
                    if (isNominated || state == "succeeded") {
                        val availableOutgoing = (stat.members["availableOutgoingBitrate"] as? Number)?.toInt()
                        if (availableOutgoing != null && availableOutgoing > 0) {
                            bweKbps = availableOutgoing / 1000
                        }
                    }
                }
            }
            onSample(audioPackets, videoPackets, framesDecoded, bweKbps)
        }
    }

    /**
     * Dynamic HD Quality Switch (720p vs 1080p):
     * Reconfigures camera capture format and WebRTC encoder bitrate bounds without renegotiation.
     */
    override fun setVideoQualityMode(is1080p: Boolean) {
        is1080pMode = is1080p
        if (isScreenSharing) return

        val width = if (is1080p) VideoConfig.CAMERA_WIDTH_1080P else VideoConfig.CAMERA_WIDTH_720P
        val height = if (is1080p) VideoConfig.CAMERA_HEIGHT_1080P else VideoConfig.CAMERA_HEIGHT_720P
        val fps = VideoConfig.CAMERA_FPS_TARGET

        val minBps = if (is1080p) VideoConfig.BITRATE_1080P_MIN else VideoConfig.BITRATE_720P_MIN
        val targetBps = if (is1080p) VideoConfig.BITRATE_1080P_TARGET else VideoConfig.BITRATE_720P_TARGET
        val maxBps = if (is1080p) VideoConfig.BITRATE_1080P_MAX else VideoConfig.BITRATE_720P_MAX

        try {
            videoCapturer?.changeCaptureFormat(width, height, fps)
            requestKeyframe()
        } catch (_: Throwable) {}

        peerConnection?.setBitrate(minBps, targetBps, maxBps)

        for (sender in peerConnection?.senders ?: emptyList()) {
            val track = sender.track()
            if (track is VideoTrack) {
                val params = sender.parameters
                params.degradationPreference = VideoConfig.CAMERA_DEGRADATION_PREFERENCE
                for (encoding in params.encodings) {
                    encoding.minBitrateBps = minBps
                    encoding.maxBitrateBps = maxBps
                    encoding.maxFramerate = fps
                }
                sender.parameters = params
            }
        }
    }

    /**
     * Section 6.2: Proactively scale down camera resolution (1080p -> 720p) and cap FPS
     * before thermal throttling.
     */
    override fun applyThermalMitigation(scaleDownTo720p: Boolean, targetFps: Int) {
        if (isScreenSharing) return
        val width = if (scaleDownTo720p || !is1080pMode) VideoConfig.CAMERA_WIDTH_720P else VideoConfig.CAMERA_WIDTH_1080P
        val height = if (scaleDownTo720p || !is1080pMode) VideoConfig.CAMERA_HEIGHT_720P else VideoConfig.CAMERA_HEIGHT_1080P
        try {
            videoCapturer?.changeCaptureFormat(width, height, targetFps)
            requestKeyframe()
        } catch (_: Throwable) {}
    }

    /**
     * Section 3.4 & 4.3: Seamlessly switch from camera to screen share without SDP renegotiation
     */
    override fun startScreenShare(
        mediaProjectionPermissionResultData: Intent,
        targetWidth: Int,
        targetHeight: Int,
        projectionCallback: MediaProjection.Callback
    ) {
        if (isScreenSharing) return

        try {
            // 1. Stop camera capture without renegotiation
            stopCameraCapture()

            // 2. Initialize screen capturer on the same video source
            val capturer = ScreenCapturerAndroid(mediaProjectionPermissionResultData, projectionCallback)
            if (surfaceTextureHelper == null) {
                surfaceTextureHelper = SurfaceTextureHelper.create("DirectVCCaptureThread", eglBase.eglBaseContext)
            }
            capturer.initialize(surfaceTextureHelper, context, videoSource?.capturerObserver)
            val activeEncoder = encoderFactory.supportedHardware.let {
                if (it.hasH265) it.h265EncoderName else it.h264EncoderName
            }
            val (finalW, finalH, finalFps) = CodecUtils.selectScreenShareResolution(
                activeEncoder,
                targetWidth,
                targetHeight
            )

            capturer.startCapture(finalW, finalH, finalFps)
            screenCapturer = capturer
            isScreenSharing = true

            // 3. Switch sender parameters to screen share profile:
            // MAINTAIN_RESOLUTION, 4.0 Mbps target, 60 FPS
            peerConnection?.setBitrate(
                ScreenShareConfig.BITRATE_MIN_BPS,
                ScreenShareConfig.BITRATE_TARGET_BPS,
                ScreenShareConfig.BITRATE_MAX_BPS
            )

            for (sender in peerConnection?.senders ?: emptyList()) {
                if (sender.track() is VideoTrack) {
                    val params = sender.parameters
                    params.degradationPreference = ScreenShareConfig.DEGRADATION_PREFERENCE
                    for (encoding in params.encodings) {
                        encoding.minBitrateBps = ScreenShareConfig.BITRATE_MIN_BPS
                        encoding.maxBitrateBps = ScreenShareConfig.BITRATE_MAX_BPS
                        encoding.maxFramerate = finalFps
                    }
                    sender.parameters = params
                }
            }
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("WebRtcEngineScreenShare", t.javaClass.simpleName)
            try {
                screenCapturer?.stopCapture()
                screenCapturer?.dispose()
            } catch (_: Throwable) {}
            screenCapturer = null
            isScreenSharing = false
            if (isVideoDesired) {
                startCameraCapture()
            }
            throw t
        }
    }

    override fun updateScreenShareResolution(targetWidth: Int, targetHeight: Int) {
        if (!isScreenSharing) return
        try {
            screenCapturer?.changeCaptureFormat(targetWidth, targetHeight, ScreenShareConfig.FPS_MOTION)
        } catch (_: Throwable) {}
    }

    override fun stopScreenShare() {
        if (!isScreenSharing) return
        isScreenSharing = false

        try {
            screenCapturer?.stopCapture()
            screenCapturer?.dispose()
        } catch (_: Throwable) {}
        screenCapturer = null

        // Restore camera capture
        startCameraCapture()

        val minBps = if (is1080pMode) VideoConfig.BITRATE_1080P_MIN else VideoConfig.BITRATE_720P_MIN
        val targetBps = if (is1080pMode) VideoConfig.BITRATE_1080P_TARGET else VideoConfig.BITRATE_720P_TARGET
        val maxBps = if (is1080pMode) VideoConfig.BITRATE_1080P_MAX else VideoConfig.BITRATE_720P_MAX

        // Restore camera bitrate and degradation parameters
        peerConnection?.setBitrate(minBps, targetBps, maxBps)

        for (sender in peerConnection?.senders ?: emptyList()) {
            if (sender.track() is VideoTrack) {
                val params = sender.parameters
                params.degradationPreference = VideoConfig.CAMERA_DEGRADATION_PREFERENCE
                for (encoding in params.encodings) {
                    encoding.minBitrateBps = minBps
                    encoding.maxBitrateBps = maxBps
                    encoding.maxFramerate = VideoConfig.CAMERA_FPS_TARGET
                }
                sender.parameters = params
            }
        }
    }

    override fun createOffer(sdpObserver: SdpObserver, isIceRestart: Boolean) {
        if (isIceRestart) {
            peerConnection?.restartIce()
        }
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
            if (isIceRestart) {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        }
        peerConnection?.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc != null) {
                    val secureSdp = com.directvc.security.MediaSecurityValidator.enforceSdpSecurity(desc.description)
                    val sanitized = AudioConfig.enforceAudioSdp(secureSdp)
                    sdpObserver.onCreateSuccess(SessionDescription(desc.type, sanitized))
                } else {
                    sdpObserver.onCreateSuccess(null)
                }
            }
            override fun onSetSuccess() = sdpObserver.onSetSuccess()
            override fun onCreateFailure(error: String?) = sdpObserver.onCreateFailure(error)
            override fun onSetFailure(error: String?) = sdpObserver.onSetFailure(error)
        }, constraints)
    }

    override fun createAnswer(sdpObserver: SdpObserver) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        peerConnection?.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc != null) {
                    val secureSdp = com.directvc.security.MediaSecurityValidator.enforceSdpSecurity(desc.description)
                    val sanitized = AudioConfig.enforceAudioSdp(secureSdp)
                    sdpObserver.onCreateSuccess(SessionDescription(desc.type, sanitized))
                } else {
                    sdpObserver.onCreateSuccess(null)
                }
            }
            override fun onSetSuccess() = sdpObserver.onSetSuccess()
            override fun onCreateFailure(error: String?) = sdpObserver.onCreateFailure(error)
            override fun onSetFailure(error: String?) = sdpObserver.onSetFailure(error)
        }, constraints)
    }

    override fun setLocalDescription(sdp: SessionDescription, sdpObserver: SdpObserver) {
        val secureSdp = com.directvc.security.MediaSecurityValidator.enforceSdpSecurity(sdp.description)
        val sanitized = AudioConfig.enforceAudioSdp(secureSdp)
        peerConnection?.setLocalDescription(sdpObserver, SessionDescription(sdp.type, sanitized))
    }

    override fun setRemoteDescription(sdp: SessionDescription, sdpObserver: SdpObserver) {
        val secureSdp = com.directvc.security.MediaSecurityValidator.enforceSdpSecurity(sdp.description)
        val sanitized = AudioConfig.enforceAudioSdp(secureSdp)
        peerConnection?.setRemoteDescription(sdpObserver, SessionDescription(sdp.type, sanitized))
    }

    override fun addRemoteIceCandidate(candidate: IceCandidate) {
        peerConnection?.addIceCandidate(candidate)
    }

    private var isAudioDesired: Boolean = true
    private var isVideoDesired: Boolean = true

    override fun setAudioEnabled(enabled: Boolean) {
        isAudioDesired = enabled
        localAudioTrack?.setEnabled(enabled)
        try {
            audioDeviceModule?.setMicrophoneMute(!enabled)
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audioManager?.isMicrophoneMute = !enabled
        } catch (_: Throwable) {}
    }

    override fun setVideoEnabled(enabled: Boolean) {
        isVideoDesired = enabled
        localVideoTrack?.setEnabled(enabled)
        if (enabled && !isScreenSharing) {
            startCameraCapture()
        } else if (!enabled) {
            // Section 6.2: Halt camera capture while muted to draw zero power
            stopCameraCapture()
        }
    }

    /**
     * Section 3.3: Confirm negotiated DTLS and SRTP ciphers from WebRTC stats.
     * Abort if either is not allowed.
     */
    fun verifyNegotiatedCiphers() {
        peerConnection?.getStats { report ->
            var srtpCipher: String? = null
            var dtlsCipher: String? = null

            for (stat in report.statsMap.values) {
                if (stat.type == "transport") {
                    val srtp = stat.members["srtpCipher"] as? String
                    val dtls = stat.members["dtlsCipher"] as? String
                    if (!srtp.isNullOrBlank()) srtpCipher = srtp
                    if (!dtls.isNullOrBlank()) dtlsCipher = dtls
                }
            }

            val validation = com.directvc.security.MediaSecurityValidator.validateNegotiatedCiphers(srtpCipher, dtlsCipher)
            when (validation) {
                is com.directvc.security.CipherValidationResult.Allowed -> {
                    com.directvc.log.DeviceLog.logMediaSecurity(dtlsCipher ?: "UNKNOWN", srtpCipher ?: "UNKNOWN")
                    val audioActive = !isClosed && isAudioDesired
                    localAudioTrack?.setEnabled(audioActive)
                    localVideoTrack?.setEnabled(!isClosed && isVideoDesired)
                    try {
                        audioDeviceModule?.setMicrophoneMute(!audioActive)
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        am?.isMicrophoneMute = !audioActive
                    } catch (_: Throwable) {}
                    handler.post {
                        listener.onMediaCiphersVerified(srtpCipher!!, dtlsCipher!!)
                    }
                }
                is com.directvc.security.CipherValidationResult.Rejected -> {
                    localAudioTrack?.setEnabled(false)
                    localVideoTrack?.setEnabled(false)
                    try {
                        audioDeviceModule?.setMicrophoneMute(true)
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        am?.isMicrophoneMute = true
                    } catch (_: Throwable) {}
                    com.directvc.log.DeviceLog.logMediaSecurity(dtlsCipher ?: "UNKNOWN", srtpCipher ?: "UNKNOWN")
                    com.directvc.log.DeviceLog.logSecurityRejected(validation.reason)
                    handler.post {
                        listener.onCipherNegotiationRejected(validation.reason)
                    }
                }
            }
        }
    }

    private var lastStatsBytesSent: Long = 0L
    private var lastStatsBytesReceived: Long = 0L
    private var lastStatsFramesSent: Long = 0L
    private var lastStatsFramesReceived: Long = 0L
    private var lastLoggedCodec: String? = null
    private var lastLoggedEncoder: String? = null
    private var lastLoggedDecoder: String? = null

    override fun pollStatsSummary(onSample: ((codec: String?, enc: String?, dec: String?, txKbps: Long, rxKbps: Long, txFps: Double, rxFps: Double) -> Unit)?) {
        peerConnection?.getStats { report ->
            var codecName: String? = null
            var encImpl: String? = null
            var decImpl: String? = null
            var bytesSent = 0L
            var bytesRecv = 0L
            var framesSent = 0L
            var framesRecv = 0L
            var activeOutboundCodecId: String? = null
            var activeInboundCodecId: String? = null

            for (stat in report.statsMap.values) {
                if (stat.type == "outbound-rtp") {
                    val kind = stat.members["kind"] as? String
                    if (kind == "video") {
                        (stat.members["encoderImplementation"] as? String)?.let { encImpl = it }
                        (stat.members["framesEncoded"] as? Number)?.let { framesSent = it.toLong() }
                        (stat.members["codecId"] as? String)?.let { activeOutboundCodecId = it }
                    }
                    (stat.members["bytesSent"] as? Number)?.let { bytesSent += it.toLong() }
                } else if (stat.type == "inbound-rtp") {
                    val kind = stat.members["kind"] as? String
                    if (kind == "video") {
                        (stat.members["decoderImplementation"] as? String)?.let { decImpl = it }
                        (stat.members["framesDecoded"] as? Number)?.let { framesRecv = it.toLong() }
                        (stat.members["codecId"] as? String)?.let { activeInboundCodecId = it }
                    }
                    (stat.members["bytesReceived"] as? Number)?.let { bytesRecv += it.toLong() }
                }
            }

            // Requirement 2: Use codecId of active video outbound-rtp and inbound-rtp stats to find real codec.
            // Remove "video/H265" fallback so unknown stays unknown.
            val targetCodecId = activeOutboundCodecId ?: activeInboundCodecId
            if (targetCodecId != null) {
                val codecStat = report.statsMap[targetCodecId]
                    ?: report.statsMap.values.find { it.id == targetCodecId && it.type == "codec" }
                val mime = codecStat?.members?.get("mimeType") as? String
                if (!mime.isNullOrBlank()) {
                    codecName = mime
                }
            }

            val currentCodec = codecName ?: "unknown"
            val currentEnc = encImpl ?: "unknown"
            val currentDec = decImpl ?: "unknown"

            // Requirement 2: Log CODEC_INFO when a value first becomes available and whenever it changes, not only once.
            if (currentCodec != "unknown" || currentEnc != "unknown" || currentDec != "unknown") {
                if (currentCodec != lastLoggedCodec || currentEnc != lastLoggedEncoder || currentDec != lastLoggedDecoder) {
                    lastLoggedCodec = currentCodec
                    lastLoggedEncoder = currentEnc
                    lastLoggedDecoder = currentDec
                    com.directvc.log.DeviceLog.logCodecInfo(
                        codec = currentCodec,
                        encoder = currentEnc,
                        decoder = currentDec
                    )
                }
            }

            val deltaBytesSent = if (lastStatsBytesSent > 0 && bytesSent >= lastStatsBytesSent) bytesSent - lastStatsBytesSent else 0L
            val deltaBytesRecv = if (lastStatsBytesReceived > 0 && bytesRecv >= lastStatsBytesReceived) bytesRecv - lastStatsBytesReceived else 0L
            val deltaFramesSent = if (lastStatsFramesSent > 0 && framesSent >= lastStatsFramesSent) framesSent - lastStatsFramesSent else 0L
            val deltaFramesRecv = if (lastStatsFramesReceived > 0 && framesRecv >= lastStatsFramesReceived) framesRecv - lastStatsFramesReceived else 0L

            lastStatsBytesSent = bytesSent
            lastStatsBytesReceived = bytesRecv
            lastStatsFramesSent = framesSent
            lastStatsFramesReceived = framesRecv

            val txKbps = (deltaBytesSent * 8L) / (1000L * 10L)
            val rxKbps = (deltaBytesRecv * 8L) / (1000L * 10L)
            val txFps = deltaFramesSent / 10.0
            val rxFps = deltaFramesRecv / 10.0

            com.directvc.log.DeviceLog.logStatsSummary(txKbps, rxKbps, txFps, rxFps)
            onSample?.invoke(codecName, encImpl, decImpl, txKbps, rxKbps, txFps, rxFps)
        }
    }

    override fun close() {
        isClosed = true
        try {
            localSink?.let { localVideoTrack?.removeSink(it) }
            remoteSink?.let { remoteVideoTrack?.removeSink(it) }
        } catch (_: Throwable) {}
        localSink = null
        remoteSink = null
        remoteVideoTrack = null
        dataChannel?.unregisterObserver()
        dataChannel?.close()
        dataChannel = null

        peerConnection?.dispose()
        peerConnection = null

        try {
            screenCapturer?.stopCapture()
            screenCapturer?.dispose()
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("WebRtcEngine", t.javaClass.simpleName)
        }
        screenCapturer = null

        try {
            videoCapturer?.stopCapture()
            videoCapturer?.dispose()
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("WebRtcEngine", t.javaClass.simpleName)
        }
        videoCapturer = null

        try {
            surfaceTextureHelper?.dispose()
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("WebRtcEngine", t.javaClass.simpleName)
        }
        surfaceTextureHelper = null

        localAudioTrack?.dispose()
        audioSource?.dispose()

        localVideoTrack?.dispose()
        videoSource?.dispose()

        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isMicrophoneMute = false
            audioDeviceModule?.setMicrophoneMute(false)
            audioDeviceModule?.release()
            audioDeviceModule = null
        } catch (_: Throwable) {}

        factory?.dispose()
        factory = null
    }
}
