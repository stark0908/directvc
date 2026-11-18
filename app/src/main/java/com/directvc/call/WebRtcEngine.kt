package com.directvc.call

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.directvc.BuildConfig
import com.directvc.media.AudioConfig
import com.directvc.media.BitrateBounds
import com.directvc.media.CameraFloorProcessor
import com.directvc.media.CodecErrorHandler
import com.directvc.media.CodecUtils
import com.directvc.media.CustomHardwareVideoDecoderFactory
import com.directvc.media.CustomHardwareVideoEncoderFactory
import com.directvc.media.ScreenShareConfig
import com.directvc.media.QualityRung
import com.directvc.media.VideoConfig
import com.directvc.media.VideoOutputController
import com.directvc.media.VideoOutputSink
import com.directvc.media.VideoQualityMode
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
import java.util.concurrent.atomic.AtomicLong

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
    fun onCameraFacingChanged(isFrontCamera: Boolean) {}
    /** The camera was taken by another app or failed; capture has stopped. */
    fun onCameraLost() {}
}

interface IWebRtcEngine {
    val isClosed: Boolean
    val isCipherVerified: Boolean
        get() = false
    val isVideoSupported: Boolean
        get() = true
    val dataChannel: DataChannel?
    fun attachLocalSink(sink: VideoSink) {}
    fun attachRemoteSink(sink: VideoSink) {}
    fun detachSinks() {}
    fun isIceConnectingOrConnected(): Boolean = false
    fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int? = VideoConfig.BITRATE_TARGET_WIFI_5G_BPS)
    fun createOffer(sdpObserver: SdpObserver, isIceRestart: Boolean = false)
    fun createAnswer(sdpObserver: SdpObserver)
    fun setLocalDescription(sdp: SessionDescription, sdpObserver: SdpObserver)
    fun setRemoteDescription(sdp: SessionDescription, sdpObserver: SdpObserver)
    fun addRemoteIceCandidate(candidate: IceCandidate)
    fun setAudioEnabled(enabled: Boolean)
    fun setVideoEnabled(enabled: Boolean)
    fun switchCamera(handler: CameraVideoCapturer.CameraSwitchHandler? = null)
    fun requestKeyframe()
    fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int? = null) {}
    fun startScreenShare(
        mediaProjectionPermissionResultData: Intent,
        targetWidth: Int,
        targetHeight: Int,
        projectionCallback: MediaProjection.Callback
    )
    fun updateScreenShareResolution(targetWidth: Int, targetHeight: Int)
    fun setScreenShareTrackEnabled(enabled: Boolean)
    fun stopScreenShare()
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

    @Volatile
    override var isClosed: Boolean = false
        private set

    override var isCipherVerified: Boolean = false
        private set

    private var factory: PeerConnectionFactory? = null
    var peerConnection: PeerConnection? = null
        private set

    private val remoteCandidates = RemoteIceCandidateQueue<IceCandidate> { candidate ->
        peerConnection?.addIceCandidate(candidate)
    }

    private var audioSource: AudioSource? = null
    var localAudioTrack: AudioTrack? = null
        private set

    private var videoSource: VideoSource? = null
    var localVideoTrack: VideoTrack? = null
        private set

    private var videoCapturer: CameraVideoCapturer? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var screenTextureHelper: SurfaceTextureHelper? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private val videoOutput = VideoOutputController(object : VideoOutputSink {
        override fun adaptOutput(width: Int, height: Int, fps: Int, cameraFloor: Boolean) {
            val source = videoSource ?: return
            if (cameraFloor) source.setVideoProcessor(CameraFloorProcessor(width, height))
            source.adaptOutputFormat(width, height, fps)
            if (!cameraFloor) source.setVideoProcessor(null)
        }

        override fun updateBitrate(bounds: BitrateBounds): Boolean =
            peerConnection?.setBitrate(bounds.minBps, bounds.startBps, bounds.maxBps) == true

        override fun updateSender(bounds: BitrateBounds, fps: Int, sharing: Boolean): Boolean {
            val pc = peerConnection ?: return false
            val preference = if (sharing) ScreenShareConfig.DEGRADATION_PREFERENCE else VideoConfig.CAMERA_DEGRADATION_PREFERENCE
            return applyVideoSenderParameters(pc, bounds, preference, fps)
        }

        override fun changeCameraFormat(preferFhd: Boolean): Pair<Int, Int> {
            val (width, height, fps) = selectCameraResolution(preferFhd)
            try {
                videoCapturer?.changeCaptureFormat(width, height, fps)
            } catch (e: Exception) {
                com.directvc.log.DeviceLog.logError("CameraCaptureFormat", e.javaClass.simpleName)
            }
            return width to height
        }

        override fun selectScreenFormat(targetWidth: Int, targetHeight: Int): Triple<Int, Int, Int> {
            val activeEncoder = encoderFactory.supportedHardware.let {
                if (it.hasH265) it.h265EncoderName else it.h264EncoderName
            }
            return CodecUtils.selectScreenShareResolution(activeEncoder, targetWidth, targetHeight)
        }
    })

    private var localSink: VideoSink? = null
    private var remoteSink: VideoSink? = null
    private val debugRemoteFrames: VideoSink? = if (BuildConfig.DEBUG) {
        val lastFrameMs = AtomicLong(-1L)
        VideoSink {
            if (!isClosed) {
                val now = SystemClock.elapsedRealtime()
                val previous = lastFrameMs.getAndSet(now)
                if (previous < 0) com.directvc.log.DeviceLog.logHandoverEvent("REMOTE_VIDEO_STARTED")
                else if (now - previous >= 250L) com.directvc.log.DeviceLog.logRemoteVideoGap(now - previous)
            }
        }
    } else null
    var remoteVideoTrack: VideoTrack? = null
        private set

    var isScreenSharing: Boolean = false
        private set

    override var dataChannel: DataChannel? = null
        private set

    override fun attachLocalSink(sink: VideoSink) {
        localSink?.let { localVideoTrack?.removeSink(it) }
        localSink = sink
        localVideoTrack?.addSink(sink)
    }

    override fun attachRemoteSink(sink: VideoSink) {
        remoteSink?.let { remoteVideoTrack?.removeSink(it) }
        remoteSink = sink
        remoteVideoTrack?.addSink(sink)
    }

    override fun detachSinks() {
        localSink?.let { localVideoTrack?.removeSink(it) }
        remoteSink?.let { remoteVideoTrack?.removeSink(it) }
        localSink = null
        remoteSink = null
    }

    override fun isIceConnectingOrConnected(): Boolean = peerConnection?.iceConnectionState() in setOf(
        PeerConnection.IceConnectionState.CHECKING,
        PeerConnection.IceConnectionState.CONNECTED,
        PeerConnection.IceConnectionState.COMPLETED
    )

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

    override fun createPeerConnection(isOfferer: Boolean, startingBitrateBps: Int?) {
        com.directvc.log.DeviceLog.logIceNetwork(IceDiagnostics.activeNetworkType(context))
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )

        val rtcConfig = createCallIceConfig(iceServers).apply {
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
        }

        val pcObserver = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                handler.post { if (!isClosed) listener.onLocalIceCandidateGathered(candidate) }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                com.directvc.log.DeviceLog.logIceGathering(state.name)
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    handler.post { if (!isClosed) listener.onIceGatheringCompleted() }
                }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                com.directvc.log.DeviceLog.logIceConnection(state.name)
                com.directvc.log.DeviceLog.logIceNetwork(IceDiagnostics.activeNetworkType(context))
                when (state) {
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        // Grace period of 1 second before triggering restart (Section 2.2)
                        handler.postDelayed({
                            if (!isClosed && peerConnection?.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED) {
                                listener.onConnectionLostTriggerReconnect()
                            }
                        }, 1000)
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        peerConnection?.getStats { report ->
                            if (!isClosed) {
                                com.directvc.log.DeviceLog.logIcePairSummary(IceDiagnostics.summarizeFailedPairs(report))
                            }
                        }
                        handler.post { if (!isClosed) listener.onConnectionLostTriggerReconnect() }
                    }
                    else -> {}
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                com.directvc.log.DeviceLog.logPeerConnection(newState.name)
                if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
                    verifyNegotiatedCiphers()
                    handler.post { if (!isClosed) listener.onP2PMediaConnected() }
                }
            }

            override fun onDataChannel(dc: DataChannel) {
                handler.post {
                    if (isClosed) {
                        dc.close()
                    } else {
                        dataChannel = dc
                        listener.onDataChannel(dc)
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onAddStream(stream: org.webrtc.MediaStream) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    handler.post {
                        if (!isClosed) {
                            remoteSink?.let { remoteVideoTrack?.removeSink(it) }
                            debugRemoteFrames?.let { remoteVideoTrack?.removeSink(it) }
                            remoteVideoTrack = track
                            remoteSink?.let { track.addSink(it) }
                            debugRemoteFrames?.let { track.addSink(it) }
                            listener.onRemoteVideoTrack(track)
                        }
                    }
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

    private fun setupAudioAndVideoTracks(pc: PeerConnection, startingBitrateBps: Int?) {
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
            videoOutput.start(startingBitrateBps)

            // Start camera capture using zero-copy SurfaceTexture
            if (isVideoDesired) startCameraCapture()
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

    private fun applyVideoSenderParameters(
        pc: PeerConnection,
        bounds: BitrateBounds,
        degradationPreference: RtpParameters.DegradationPreference,
        maxFramerate: Int
    ): Boolean {
        var foundVideo = false
        var applied = true
        for (sender in pc.senders) {
            val track = sender.track()
            if (track is VideoTrack) {
                foundVideo = true
                val params = sender.parameters
                params.degradationPreference = degradationPreference
                for (encoding in params.encodings) {
                    encoding.minBitrateBps = bounds.minBps
                    encoding.maxBitrateBps = bounds.maxBps
                    encoding.maxFramerate = maxFramerate
                }
                if (!sender.setParameters(params)) applied = false
            }
        }
        return foundVideo && applied
    }

    private fun selectCameraResolution(preferFhd: Boolean): Triple<Int, Int, Int> {
        val activeEncoder = encoderFactory.supportedHardware.let {
            if (it.hasH265) it.h265EncoderName else it.h264EncoderName
        }
        return CodecUtils.selectCameraResolution(activeEncoder, preferFhd)
    }

    fun startCameraCapture() {
        try {
            if (videoCapturer == null) {
                val enumerator = Camera2Enumerator(context)
                val deviceNames = enumerator.deviceNames
                val cameraName = deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                    ?: deviceNames.firstOrNull()

                if (cameraName != null) {
                    videoCapturer = enumerator.createCapturer(cameraName, object : CameraVideoCapturer.CameraEventsHandler {
                        override fun onCameraError(errorDescription: String?) = listener.onCameraLost()
                        override fun onCameraDisconnected() = listener.onCameraLost()
                        override fun onCameraFreezed(errorDescription: String?) {}
                        override fun onCameraOpening(cameraName: String?) {}
                        override fun onFirstFrameAvailable() {}
                        override fun onCameraClosed() {}
                    })
                    if (surfaceTextureHelper == null) {
                        surfaceTextureHelper = SurfaceTextureHelper.create("DirectVCCaptureThread", eglBase.eglBaseContext)
                    }
                    videoCapturer?.initialize(surfaceTextureHelper, context, videoSource?.capturerObserver)

                    val (camW, camH, camFps) = selectCameraResolution(videoOutput.mode == VideoQualityMode.FHD)
                    videoOutput.setCameraCaptureSize(camW, camH)
                    val formats = enumerator.getSupportedFormats(cameraName)
                    val ranges = formats?.map { com.directvc.media.FpsRange(it.framerate.min, it.framerate.max) }
                    val bestRange = com.directvc.media.CameraConfigUtils.selectBestFpsRange(ranges)
                    val targetFps = if (bestRange != null) {
                        if (bestRange.upper > 1000) bestRange.upper / 1000 else bestRange.upper
                    } else {
                        camFps
                    }
                    videoCapturer?.let {
                        listener.onCameraFacingChanged(enumerator.isFrontFacing(cameraName))
                        it.startCapture(camW, camH, targetFps)
                    }
                }
            }
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("CameraCapture", t.javaClass.simpleName)
        }
    }

    fun stopCameraCapture() {
        try { videoCapturer?.stopCapture() } catch (_: Throwable) {}
        try { videoCapturer?.dispose() } catch (_: Throwable) {}
        videoCapturer = null
    }

    override fun switchCamera(handler: CameraVideoCapturer.CameraSwitchHandler?) {
        val capturer = videoCapturer ?: return
        try {
            capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                    this@WebRtcEngine.handler.post {
                        if (videoCapturer === capturer) listener.onCameraFacingChanged(isFrontCamera)
                    }
                    handler?.onCameraSwitchDone(isFrontCamera)
                }

                override fun onCameraSwitchError(errorDescription: String?) {
                    handler?.onCameraSwitchError(errorDescription)
                }
            })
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

    override fun setCameraOutput(mode: VideoQualityMode, rung: QualityRung, thermalLimited: Boolean, capKbps: Int?) {
        if (!isClosed) videoOutput.setCameraOutput(mode, rung, thermalLimited, capKbps)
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
        check(!isClosed && isCipherVerified && videoSource != null && peerConnection != null) { "MEDIA_NOT_READY" }
        if (isScreenSharing) return
        check(screenCleanup == null) { "CAPTURE_CLEANUP_PENDING" }

        var capturer: ScreenCapturerAndroid? = null
        try {
            // 1. Stop camera capture without renegotiation
            stopCameraCapture()

            // 2. Initialize screen capturer on the same video source
            val sc = ScreenCapturerAndroid(mediaProjectionPermissionResultData, projectionCallback)
            capturer = sc
            screenTextureHelper = SurfaceTextureHelper.create("DirectVCScreenShareThread", eglBase.eglBaseContext)
                ?: throw IllegalStateException("Failed to create screen capture helper")
            sc.initialize(screenTextureHelper, context, videoSource?.capturerObserver)
            val (finalW, finalH, finalFps) = videoOutput.showScreen(targetWidth, targetHeight)
            sc.startCapture(finalW, finalH, finalFps)
            screenCapturer = sc
            isScreenSharing = true

        } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("WebRtcEngineScreenShare", e.javaClass.simpleName)
            screenCapturer = capturer
            isScreenSharing = false
            releaseScreenCapture()
            videoOutput.showCamera()
            if (isVideoDesired && isCipherVerified && !isClosed) startCameraCapture()
            throw e
        }
    }

    override fun updateScreenShareResolution(targetWidth: Int, targetHeight: Int) {
        if (!isScreenSharing) return
        try {
            val (width, height, fps) = videoOutput.showScreen(targetWidth, targetHeight)
            screenCapturer?.changeCaptureFormat(width, height, fps)
        } catch (_: Throwable) {}
    }

    override fun setScreenShareTrackEnabled(enabled: Boolean) {
        if (!isScreenSharing) return
        val active = !isClosed && isCipherVerified && enabled
        localVideoTrack?.setEnabled(active)
    }

    private var screenCleanup: CallCleanup? = null
    private var closeCleanup: CallCleanup? = null

    private fun releaseScreenCapture() {
        if (screenCleanup == null) {
            val capturer = screenCapturer
            val helper = screenTextureHelper
            val release = CaptureRelease({ capturer?.stopCapture() }, { capturer?.dispose() })
            screenCleanup = CallCleanup("screen", listOf(
                { release.run(); screenCapturer = null },
                { helper?.dispose(); screenTextureHelper = null }
            ))
        }
        screenCleanup?.run()
        screenCleanup = null
    }

    override fun stopScreenShare() {
        if (!isScreenSharing && screenCleanup == null) return
        isScreenSharing = false
        releaseScreenCapture()
        videoOutput.showCamera()

        // Restore camera capture only if video is desired and cipher is verified
        val videoActive = !isClosed && isCipherVerified && isVideoDesired
        localVideoTrack?.setEnabled(videoActive)
        if (videoActive) {
            startCameraCapture()
        } else {
            stopCameraCapture()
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
        handler.post {
            if (isClosed) return@post
            remoteCandidates.beginDescription()
            peerConnection?.setRemoteDescription(object : SdpObserver {
                override fun onSetSuccess() {
                    handler.post {
                        if (!isClosed) {
                            remoteCandidates.descriptionSucceeded()
                            sdpObserver.onSetSuccess()
                        }
                    }
                }
                override fun onSetFailure(error: String?) {
                    handler.post { if (!isClosed) sdpObserver.onSetFailure(error) }
                }
                override fun onCreateSuccess(desc: SessionDescription?) = sdpObserver.onCreateSuccess(desc)
                override fun onCreateFailure(error: String?) = sdpObserver.onCreateFailure(error)
            }, SessionDescription(sdp.type, sanitized))
        }
    }

    override fun addRemoteIceCandidate(candidate: IceCandidate) {
        handler.post { if (!isClosed) remoteCandidates.add(candidate) }
    }

    @Volatile private var isAudioDesired: Boolean = true
    @Volatile private var isVideoDesired: Boolean = true

    override fun setAudioEnabled(enabled: Boolean) {
        isAudioDesired = enabled
        val audioActive = !isClosed && isCipherVerified && enabled
        localAudioTrack?.setEnabled(audioActive)
        try {
            audioDeviceModule?.setMicrophoneMute(!audioActive)
        } catch (_: Throwable) {}
    }

    override fun setVideoEnabled(enabled: Boolean) {
        isVideoDesired = enabled
        val videoActive = !isClosed && isCipherVerified && enabled
        localVideoTrack?.setEnabled(videoActive)
        if (videoActive && !isScreenSharing) {
            startCameraCapture()
        } else if (!videoActive) {
            // Section 6.2: Halt camera capture while muted or unverified to draw zero power
            stopCameraCapture()
        }
    }

    /**
     * Section 3.3: Confirm negotiated DTLS and SRTP ciphers from WebRTC stats.
     * Abort if either is not allowed.
     */
    fun verifyNegotiatedCiphers() {
        peerConnection?.getStats { report ->
            if (isClosed) return@getStats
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
            handler.post {
                if (isClosed) return@post
                com.directvc.log.DeviceLog.logMediaSecurity(dtlsCipher ?: "UNKNOWN", srtpCipher ?: "UNKNOWN")
                when (validation) {
                    is com.directvc.security.CipherValidationResult.Allowed -> {
                        isCipherVerified = true
                        localAudioTrack?.setEnabled(isAudioDesired)
                        setVideoEnabled(isVideoDesired)
                        try {
                            audioDeviceModule?.setMicrophoneMute(!isAudioDesired)
                        } catch (_: Throwable) {}
                        listener.onMediaCiphersVerified(srtpCipher!!, dtlsCipher!!)
                    }
                    is com.directvc.security.CipherValidationResult.Rejected -> {
                        isCipherVerified = false
                        localAudioTrack?.setEnabled(false)
                        localVideoTrack?.setEnabled(false)
                        try {
                            audioDeviceModule?.setMicrophoneMute(true)
                        } catch (_: Throwable) {}
                        com.directvc.log.DeviceLog.logSecurityRejected(validation.reason)
                        listener.onCipherNegotiationRejected(validation.reason)
                    }
                }
            }
        }
    }

    override fun close() {
        if (isClosed && closeCleanup == null) return
        if (closeCleanup == null) {
            isClosed = true
            isScreenSharing = false
            handler.post { remoteCandidates.clear() }
            val channel = dataChannel
            val camera = videoCapturer
            val cameraRelease = CaptureRelease({ camera?.stopCapture() }, { camera?.dispose() })
            closeCleanup = CallCleanup("engine", listOf(
                { detachSinks(); debugRemoteFrames?.let { remoteVideoTrack?.removeSink(it) }; remoteVideoTrack = null },
                { channel?.unregisterObserver() },
                { channel?.close(); dataChannel = null },
                { releaseScreenCapture() },
                { cameraRelease.run(); videoCapturer = null },
                { surfaceTextureHelper?.dispose(); surfaceTextureHelper = null },
                { localAudioTrack?.dispose(); localAudioTrack = null },
                { audioSource?.dispose(); audioSource = null },
                { localVideoTrack?.dispose(); localVideoTrack = null },
                { videoSource?.dispose(); videoSource = null },
                { peerConnection?.dispose(); peerConnection = null },
                { audioDeviceModule?.release(); audioDeviceModule = null },
                { factory?.dispose(); factory = null }
            ))
        }
        closeCleanup?.run()
        closeCleanup = null
    }
}
