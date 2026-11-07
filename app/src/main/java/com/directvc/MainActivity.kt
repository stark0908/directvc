package com.directvc

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.directvc.call.AudioFocusListener
import com.directvc.call.AudioRouter
import com.directvc.call.CallService
import com.directvc.call.CallState
import com.directvc.call.CallStateListener
import com.directvc.call.CallStateMachine
import com.directvc.call.DataChannelController
import com.directvc.call.DataChannelListener
import com.directvc.call.MediaWatchdog
import com.directvc.call.MediaWatchdogListener
import com.directvc.call.WebRtcEngine
import com.directvc.call.WebRtcEventListener
import com.directvc.media.ScreenShareConfig
import com.directvc.media.VideoConfig
import com.directvc.crypto.AndroidKeystoreIdentitySigner
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import com.directvc.media.CodecErrorHandler
import com.directvc.net.NetworkMonitor
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.pairing.PairingManager
import com.directvc.pairing.SharedPreferencesAppStorage
import com.directvc.session.HandshakeState
import com.directvc.session.ProtocolException
import com.directvc.session.SessionHandshakeManager
import com.directvc.thermal.ThermalListener
import com.directvc.thermal.ThermalMonitor
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCodecStatus
import android.view.Surface

class MainActivity : AppCompatActivity(), CallStateListener, SignalingListener,
    WebRtcEventListener, CodecErrorHandler, DataChannelListener,
    MediaWatchdogListener, AudioFocusListener, ThermalListener {

    private lateinit var remoteVideoView: SurfaceViewRenderer
    private lateinit var localVideoView: SurfaceViewRenderer
    private lateinit var waitingLayout: LinearLayout
    private lateinit var tvStatus: TextView
    private lateinit var tvSubstatus: TextView
    private lateinit var btnAction: Button
    private lateinit var tvScreenShareIndicator: TextView

    private lateinit var controlsLayout: LinearLayout
    private lateinit var btnMic: ImageButton
    private lateinit var btnCamera: ImageButton
    private lateinit var btnSwitchCamera: ImageButton
    private lateinit var btnScreenShare: ImageButton
    private lateinit var btnEndCall: ImageButton

    // Pairing container
    private lateinit var pairingContainer: LinearLayout
    private lateinit var etServerUrl: EditText
    private lateinit var btnPair: Button
    private lateinit var tvPairingCode: TextView
    private lateinit var btnMatch: Button
    private lateinit var btnResetPairing: Button

    // Infrastructure & Managers
    private lateinit var storage: SharedPreferencesAppStorage
    private lateinit var identitySigner: IdentitySigner
    private lateinit var pairingManager: PairingManager
    private lateinit var callStateMachine: CallStateMachine
    private lateinit var audioRouter: AudioRouter
    private lateinit var networkMonitor: NetworkMonitor
    private lateinit var mediaWatchdog: MediaWatchdog
    private lateinit var dataChannelController: DataChannelController
    private lateinit var thermalMonitor: ThermalMonitor

    private var signalingClient: SignalingClient? = null
    private var handshakeManager: SessionHandshakeManager? = null
    private var handshakeResender: com.directvc.session.HandshakeResender? = null
    private var webRtcEngine: WebRtcEngine? = null
    private var eglBase: EglBase? = null

    private var isMicMuted = false
    private var isCameraOff = false
    private var isScreenSharing = false
    private var iceGeneration = 1

    private val mediaProjectionManager by lazy {
        getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    private val screenShareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startScreenSharing(result.data!!)
        } else {
            isScreenSharing = false
            updateScreenShareUi()
        }
    }

    companion object {
        private const val PERMISSION_REQUEST_CODE = 2001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Section 3.4: FLAG_SECURE
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        // Section 2.4: Keep screen on
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_VOICE_CALL

        setContentView(R.layout.activity_main)

        storage = SharedPreferencesAppStorage(this)
        identitySigner = AndroidKeystoreIdentitySigner()
        pairingManager = PairingManager(identitySigner, storage)
        callStateMachine = CallStateMachine(this)
        audioRouter = AudioRouter(this, this)
        networkMonitor = NetworkMonitor(this)
        mediaWatchdog = MediaWatchdog(this)
        dataChannelController = DataChannelController(this)
        thermalMonitor = ThermalMonitor(this, this)

        bindViews()
        initVideoRenderers()
        checkPermissionsAndStart()
    }

    private fun bindViews() {
        remoteVideoView = findViewById(R.id.remote_video_view)
        localVideoView = findViewById(R.id.local_video_view)
        waitingLayout = findViewById(R.id.waiting_layout)
        tvStatus = findViewById(R.id.tv_status)
        tvSubstatus = findViewById(R.id.tv_substatus)
        btnAction = findViewById(R.id.btn_action)
        tvScreenShareIndicator = findViewById(R.id.tv_screen_share_indicator)

        controlsLayout = findViewById(R.id.controls_layout)
        btnMic = findViewById(R.id.btn_mic)
        btnCamera = findViewById(R.id.btn_camera)
        btnSwitchCamera = findViewById(R.id.btn_switch_camera)
        btnScreenShare = findViewById(R.id.btn_screen_share)
        btnEndCall = findViewById(R.id.btn_end_call)

        pairingContainer = findViewById(R.id.pairing_container)
        etServerUrl = findViewById(R.id.et_server_url)
        btnPair = findViewById(R.id.btn_pair)
        tvPairingCode = findViewById(R.id.tv_pairing_code)
        btnMatch = findViewById(R.id.btn_match)
        btnResetPairing = findViewById(R.id.btn_reset_pairing)

        btnEndCall.setOnClickListener { terminateCallAndExit() }
        btnMic.setOnClickListener { toggleMic() }
        btnCamera.setOnClickListener { toggleCamera() }
        btnSwitchCamera.setOnClickListener { switchCamera() }
        btnScreenShare.setOnClickListener { toggleScreenShare() }
        btnPair.setOnClickListener { startPairingFlow() }
        btnMatch.setOnClickListener { onMatchClicked() }
        btnResetPairing.setOnClickListener { resetDevicePairing() }
    }

    private fun initVideoRenderers() {
        eglBase = EglBase.create()
        localVideoView.init(eglBase!!.eglBaseContext, null)
        remoteVideoView.init(eglBase!!.eglBaseContext, null)
        localVideoView.setZOrderMediaOverlay(true)
        localVideoView.setEnableHardwareScaler(true)
        remoteVideoView.setEnableHardwareScaler(true)
    }

    private fun checkPermissionsAndStart() {
        val permissions = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            onPermissionsReady()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onPermissionsReady()
    }

    private fun onPermissionsReady() {
        if (!pairingManager.isPairedAndLocked()) {
            showPairingUi()
        } else {
            startCallFlow()
        }
    }

    private fun showPairingUi() {
        waitingLayout.visibility = View.VISIBLE
        pairingContainer.visibility = View.VISIBLE
        controlsLayout.visibility = View.GONE
        tvStatus.text = "Pair New Device"
        tvSubstatus.visibility = View.GONE
        btnAction.visibility = View.GONE
        etServerUrl.setText(storage.getServerUrl())
    }

    private fun startPairingFlow() {
        val serverUrl = etServerUrl.text.toString().trim()
        if (serverUrl.isNotEmpty()) {
            storage.setServerUrl(serverUrl)
        }

        signalingClient?.disconnect()
        signalingClient = SignalingClient(
            storage.getServerUrl(),
            identitySigner,
            mode = "pair",
            listener = this
        )
        signalingClient?.connect()
        tvStatus.text = "Connecting to pairing server…"
    }

    private fun onMatchClicked() {
        val confirmPayload = pairingManager.userConfirmedMatch()
        signalingClient?.sendPairConfirm(
            confirmPayload.keys,
            confirmPayload.nonces,
            confirmPayload.sig
        )
        tvStatus.text = "Awaiting laptop approval…"
        tvSubstatus.text = "Run 'directvc approve ${pairingManager.derivedCode}' on the laptop."
        btnMatch.visibility = View.GONE
    }

    private fun resetDevicePairing() {
        pairingManager.resetIdentityAndPairing()
        showPairingUi()
    }

    private fun startCallFlow() {
        val serverUrl = storage.getServerUrl()
        if (serverUrl.isEmpty()) {
            showPairingUi()
            return
        }
        callStateMachine.transitionTo(CallState.WAITING_FOR_SERVER)
        val pinnedKey = storage.getPinnedPeerKey() ?: return

        handshakeManager = SessionHandshakeManager(identitySigner, pinnedKey)
        signalingClient?.disconnect()
        signalingClient = SignalingClient(
            serverUrl,
            identitySigner,
            mode = "call",
            listener = this
        )
        signalingClient?.connect()
    }

    // CallStateListener implementation
    override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
        runOnUiThread {
            when (newState) {
                CallState.WAITING_FOR_SERVER -> {
                    showWaiting("Waiting for server…", "Connecting to laptop signaling daemon")
                }
                CallState.WAITING_FOR_PEER -> {
                    showWaiting("Waiting for peer…", "App open on peer device will connect automatically")
                }
                CallState.HANDSHAKE -> {
                    showWaiting("Authenticating…", "Verifying hardware Keystore signature")
                }
                CallState.CONNECTING -> {
                    showWaiting("Establishing direct path…", "Connecting peer-to-peer via IPv6 / STUN")
                }
                CallState.CONNECTED -> {
                    showActiveCall()
                }
                CallState.RECONNECTING -> {
                    showWaiting("Reconnecting…", "Network interrupted, attempting seamless path recovery")
                }
                CallState.NO_DIRECT_PATH -> {
                    showErrorState("No Direct Path", "Try changing Wi-Fi / mobile network", "Try Again") {
                        startCallFlow()
                    }
                }
                CallState.TIMED_OUT -> {
                    showErrorState("Timed Out", "Peer did not appear within 10 minutes", "Try Again") {
                        startCallFlow()
                    }
                }
                CallState.CALL_ENDED -> {
                    showErrorState("Call Ended", "Peer ended the call", "Rejoin") {
                        startCallFlow()
                    }
                }
                else -> {}
            }
        }
    }

    // SignalingListener implementation
    override fun onConnectedToServer() {
        // Connected to daemon socket; awaiting challenge
    }

    override fun onServerUnreachable(error: String) {
        if (callStateMachine.currentState != CallState.CONNECTED) {
            callStateMachine.transitionTo(CallState.WAITING_FOR_SERVER, error)
        }
    }

    override fun onAuthOk() {
        if (signalingClient?.mode == "call") {
            callStateMachine.transitionTo(CallState.WAITING_FOR_PEER)
        }
    }

    override fun onAuthFailed(code: Int, reason: String) {
        runOnUiThread {
            showErrorState("Authentication Failed", "Device public key is not approved ($code)", "Pair Again") {
                showPairingUi()
            }
        }
    }

    override fun onPeerPresent() {
        callStateMachine.transitionTo(CallState.HANDSHAKE)
        val hm = handshakeManager ?: return

        // Launch WebRTC engine
        val engine = WebRtcEngine(
            this,
            eglBase!!,
            this,
            this
        )
        webRtcEngine = engine
        val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
        engine.createPeerConnection(hm.isOfferer, startingBitrate)
        dataChannelController.dataChannel = engine.dataChannel

        // Send hello with 2-second periodic resend (Section 2.1)
        val helloMsg = hm.startSession()
        val dataB64 = CryptoUtils.toBase64Url(helloMsg.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)

        handshakeResender?.stop()
        handshakeResender = com.directvc.session.HandshakeResender(
            sendAction = { b64 -> signalingClient?.sendRelay(b64) },
            intervalMs = 2000L,
            handler = android.os.Handler(android.os.Looper.getMainLooper())
        ).apply {
            startResendingHello(dataB64)
        }
    }

    override fun onPeerLeft() {
        handshakeResender?.stop()
        if (callStateMachine.currentState == CallState.HANDSHAKE) {
            callStateMachine.transitionTo(CallState.WAITING_FOR_PEER, "Peer left during handshake")
        } else if (callStateMachine.currentState == CallState.CONNECTED) {
            callStateMachine.transitionTo(CallState.RECONNECTING, "Peer disconnected from daemon")
        }
    }

    override fun onPairReady() {
        val commit = pairingManager.startPairing()
        val commitJson = JSONObject().apply {
            put("t", "commit")
            put("c", CryptoUtils.toBase64Url(commit))
        }
        val dataB64 = CryptoUtils.toBase64Url(commitJson.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)
    }

    override fun onPairDone() {
        pairingManager.onPairingDone()
        runOnUiThread {
            tvStatus.text = "Pairing Complete!"
            tvSubstatus.text = "Device pinned securely. Starting call..."
            tvPairingCode.visibility = View.GONE
            btnMatch.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            startCallFlow()
        }
    }

    override fun onPairFailed(reason: String) {
        runOnUiThread {
            showErrorState("Pairing Failed", reason, "Try Again") {
                showPairingUi()
            }
        }
    }

    override fun onRelayMessageReceived(dataBase64: String) {
        try {
            val rawBytes = CryptoUtils.fromBase64Url(dataBase64)
            val json = JSONObject(String(rawBytes, Charsets.UTF_8))

            // Pairing mode relay
            if (signalingClient?.mode == "pair") {
                handlePairingRelay(json)
                return
            }

            // Call mode relay
            handleCallRelay(json)
        } catch (_: Exception) {}
    }

    private fun handlePairingRelay(json: JSONObject) {
        when (json.optString("t")) {
            "commit" -> {
                val peerCommit = CryptoUtils.fromBase64Url(json.getString("c"))
                val (myKey, myNonce) = pairingManager.onPeerCommitmentReceived(peerCommit)
                val revealJson = JSONObject().apply {
                    put("t", "reveal")
                    put("key", CryptoUtils.toBase64Url(myKey))
                    put("nonce", CryptoUtils.toBase64Url(myNonce))
                }
                val dataB64 = CryptoUtils.toBase64Url(revealJson.toString().toByteArray(Charsets.UTF_8))
                signalingClient?.sendRelay(dataB64)
            }
            "reveal" -> {
                val peerKey = CryptoUtils.fromBase64Url(json.getString("key"))
                val peerNonce = CryptoUtils.fromBase64Url(json.getString("nonce"))
                val code = pairingManager.onPeerRevealReceived(peerKey, peerNonce)

                runOnUiThread {
                    tvStatus.text = "Compare 8-digit Code"
                    tvSubstatus.text = "Verify code on voice call before tapping Match"
                    tvSubstatus.visibility = View.VISIBLE
                    tvPairingCode.text = code
                    tvPairingCode.visibility = View.VISIBLE
                    btnMatch.visibility = View.VISIBLE
                    btnPair.visibility = View.GONE
                }
            }
        }
    }

    private fun handleCallRelay(json: JSONObject) {
        val hm = handshakeManager ?: return
        val engine = webRtcEngine ?: return

        when (json.optString("t")) {
            "hello" -> {
                handshakeResender?.onPeerHelloReceived()
                val sigJson = try {
                    hm.handlePeerHello(json)
                } catch (e: ProtocolException) {
                    runOnUiThread {
                        showErrorState(
                            "Update Needed",
                            "Protocol version mismatch. Please update both DirectVC apps to continue.",
                            "Try Again"
                        ) {
                            startCallFlow()
                        }
                    }
                    return
                }
                val sigB64 = CryptoUtils.toBase64Url(sigJson.toString().toByteArray(Charsets.UTF_8))
                signalingClient?.sendRelay(sigB64)

                // If offerer, pipeline encrypted offer right after sig (Section 2.1 & 3.2)
                if (hm.isOfferer) {
                    callStateMachine.transitionTo(CallState.CONNECTING)
                    engine.createOffer(object : SdpObserverAdapter() {
                        override fun onCreateSuccess(desc: SessionDescription) {
                            engine.setLocalDescription(desc, object : SdpObserverAdapter() {})
                            val encOffer = hm.createEncryptedOffer(desc.description, iceGeneration)
                            val offerB64 = CryptoUtils.toBase64Url(encOffer.toString().toByteArray(Charsets.UTF_8))
                            signalingClient?.sendRelay(offerB64)
                            handshakeResender?.startResendingSigAndOffer(sigB64, offerB64)
                        }
                    })
                } else {
                    handshakeResender?.startResendingSigAndOffer(sigB64, null)
                }
            }
            "sig" -> {
                handshakeResender?.onPeerSigReceived()
                hm.handlePeerSig(json)
                // If answerer, process held offer now that signature verified
                if (!hm.isOfferer) {
                    val offer = hm.processHeldOffer()
                    if (offer != null) {
                        applyOfferAndCreateAnswer(offer)
                    }
                }
            }
            "enc" -> {
                val decrypted = if (!hm.isOfferer && !hm.peerSignatureVerified) {
                    hm.receiveEncryptedOffer(json)
                } else if (hm.isOfferer && json.optLong("ctr") == 1L) {
                    hm.receiveEncryptedAnswer(json)
                } else {
                    hm.receiveEncryptedIceCandidate(json)
                }

                if (decrypted != null) {
                    when (decrypted.optString("t")) {
                        "offer" -> applyOfferAndCreateAnswer(decrypted)
                        "answer" -> {
                            handshakeResender?.onAnswerReceived()
                            val sdpStr = decrypted.getString("sdp")
                            val sdp = SessionDescription(SessionDescription.Type.ANSWER, sdpStr)
                            engine.setRemoteDescription(sdp, object : SdpObserverAdapter() {})
                        }
                        "ice" -> {
                            val mid = decrypted.getString("mid")
                            val mline = decrypted.getInt("mline")
                            val cand = decrypted.getString("cand")
                            if (cand.isNotEmpty()) {
                                engine.addRemoteIceCandidate(IceCandidate(mid, mline, cand))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun applyOfferAndCreateAnswer(offerJson: JSONObject) {
        val hm = handshakeManager ?: return

        // Section 7.3: A repeated offer gets the same answer again
        val existingAnswer = hm.getAnswerForOffer(offerJson)
        if (existingAnswer != null) {
            val ansB64 = CryptoUtils.toBase64Url(existingAnswer.toString().toByteArray(Charsets.UTF_8))
            signalingClient?.sendRelay(ansB64)
            return
        }

        val engine = webRtcEngine ?: return
        val sdpStr = offerJson.getString("sdp")
        val sdp = SessionDescription(SessionDescription.Type.OFFER, sdpStr)

        callStateMachine.transitionTo(CallState.CONNECTING)
        engine.setRemoteDescription(sdp, object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                engine.createAnswer(object : SdpObserverAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        engine.setLocalDescription(desc, object : SdpObserverAdapter() {})
                        val encAnswer = hm.createEncryptedAnswer(desc.description, sdpStr, iceGeneration)
                        val ansB64 = CryptoUtils.toBase64Url(encAnswer.toString().toByteArray(Charsets.UTF_8))
                        signalingClient?.sendRelay(ansB64)
                    }
                })
            }
        })
    }

    // WebRtcEventListener implementation
    override fun onLocalDescriptionCreated(sdp: SessionDescription) {}

    override fun onLocalIceCandidateGathered(candidate: IceCandidate) {
        val hm = handshakeManager ?: return
        val encIce = hm.createEncryptedIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp, iceGeneration)
        val dataB64 = CryptoUtils.toBase64Url(encIce.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)
    }

    override fun onIceGatheringCompleted() {
        val hm = handshakeManager ?: return
        // Section 2.1: An ice message with an empty cand marks the end of candidates
        val endIce = hm.createEncryptedIceCandidate("", 0, "", iceGeneration)
        val dataB64 = CryptoUtils.toBase64Url(endIce.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)
    }

    override fun onP2PMediaConnected() {
        runOnUiThread {
            // Section 1.1 & 7.3: Disconnect-on-Connect
            signalingClient?.disconnect()

            callStateMachine.transitionTo(CallState.CONNECTED)
            audioRouter.requestAudioFocus()
            audioRouter.routeAudioAutomatically()
            audioRouter.playConnectChime()
            networkMonitor.acquireWifiLock()
            mediaWatchdog.start()
            thermalMonitor.start()
            clampDisplayRefreshRate(30f)

            // Start foreground call service
            val serviceIntent = Intent(this, CallService::class.java).apply {
                action = CallService.ACTION_START_CALL
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        }
    }

    override fun onConnectionLostTriggerReconnect() {
        runOnUiThread {
            callStateMachine.transitionTo(CallState.RECONNECTING)
            // Trigger ICE restart: send reconnect and reconnect to daemon
            dataChannelController.sendReconnect()
            signalingClient?.connect()
        }
    }

    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) {
        // Ciphers validated (SRTP_AEAD_AES_256_GCM)
    }

    override fun onCipherNegotiationRejected(reason: String) {
        runOnUiThread {
            terminateCallAndExit()
        }
    }

    // CodecErrorHandler implementation
    override fun onVideoEncoderFatalError(status: VideoCodecStatus) {
        runOnUiThread {
            tvSubstatus.text = "Video hardware encoder error. Audio continuing."
            tvSubstatus.visibility = View.VISIBLE
        }
    }

    override fun onVideoDecoderFatalError(status: VideoCodecStatus) {
        runOnUiThread {
            tvSubstatus.text = "Video hardware decoder error. Audio continuing."
            tvSubstatus.visibility = View.VISIBLE
        }
    }

    // DataChannelListener implementation
    override fun onEndCallReceived() {
        runOnUiThread {
            terminateCallLocally(showEnded = true)
        }
    }

    override fun onCameraStateChanged(isOn: Boolean) {
        mediaWatchdog.updatePeerState(cameraOn = isOn, paused = false, videoPaused = false)
    }

    override fun onPausedStateChanged(isPaused: Boolean) {
        mediaWatchdog.updatePeerState(cameraOn = !isCameraOff, paused = isPaused, videoPaused = false)
    }

    override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {
        mediaWatchdog.updatePeerState(cameraOn = !isCameraOff, paused = false, videoPaused = isVideoPaused)
    }

    override fun onReconnectRequested() {
        onConnectionLostTriggerReconnect()
    }

    override fun onEncryptedMessageReceived(encJson: JSONObject) {
        val hm = handshakeManager ?: return
        val decrypted = hm.decryptPayload(encJson) ?: return
        if (decrypted.optString("t") == "ice") {
            val mid = decrypted.optString("mid", "")
            val mline = decrypted.optInt("mline", 0)
            val cand = decrypted.optString("cand", "")
            if (cand.isNotEmpty()) {
                webRtcEngine?.addRemoteIceCandidate(IceCandidate(mid, mline, cand))
            }
        }
    }

    override fun onKeyframeRequested() {
        webRtcEngine?.requestKeyframe()
    }

    // MediaWatchdogListener implementation
    override fun onAudioLostTriggerReconnect() {
        onConnectionLostTriggerReconnect()
    }

    override fun onRequestKeyframe() {
        dataChannelController.sendKeyframeRequest()
    }

    override fun onDecoderStallReinit() {
        dataChannelController.sendKeyframeRequest()
    }
    override fun onBandwidthLowPauseVideo() {
        webRtcEngine?.setVideoEnabled(false)
        dataChannelController.sendVideoPausedState(true)
    }

    override fun onBandwidthRecoveredResumeVideo() {
        webRtcEngine?.setVideoEnabled(true)
        dataChannelController.sendVideoPausedState(false)
    }

    // AudioFocusListener implementation
    override fun onAudioFocusLost() {
        webRtcEngine?.setAudioEnabled(false)
        webRtcEngine?.setVideoEnabled(false)
        dataChannelController.sendPausedState(true)
    }

    override fun onAudioFocusGained() {
        webRtcEngine?.setAudioEnabled(!isMicMuted)
        webRtcEngine?.setVideoEnabled(!isCameraOff)
        dataChannelController.sendPausedState(false)
    }

    private fun toggleMic() {
        isMicMuted = !isMicMuted
        webRtcEngine?.setAudioEnabled(!isMicMuted)
        btnMic.setImageResource(if (isMicMuted) R.drawable.ic_mic_off else R.drawable.ic_mic_on)
    }

    private fun toggleCamera() {
        isCameraOff = !isCameraOff
        webRtcEngine?.setVideoEnabled(!isCameraOff)
        dataChannelController.sendCameraState(!isCameraOff)
        btnCamera.setImageResource(if (isCameraOff) R.drawable.ic_camera_off else R.drawable.ic_camera_on)
    }

    private fun switchCamera() {
        webRtcEngine?.switchCamera()
    }

    private fun toggleScreenShare() {
        if (callStateMachine.currentState != CallState.CONNECTED) return
        if (isScreenSharing) {
            stopScreenSharing()
        } else {
            // Android 14+ requires new user consent for each sharing session (Section 3.4)
            screenShareLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
        }
    }

    private fun startScreenSharing(permissionData: Intent) {
        isScreenSharing = true
        updateScreenShareUi()
        clampDisplayRefreshRate(60f)

        // 1. Add FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION to CallService and update notification
        val serviceIntent = Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_UPDATE_SHARING
            putExtra(CallService.EXTRA_SHARING_ACTIVE, true)
        }
        startService(serviceIntent)

        // 2. Calculate dimensions (Section 4.3: 1920x874 on 12R, 1920x886 on S24, even dims)
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (targetW, targetH) = ScreenShareConfig.calculateDimensions(
            resources.displayMetrics.widthPixels,
            resources.displayMetrics.heightPixels,
            isLandscape
        )

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                runOnUiThread { stopScreenSharing() }
            }
        }

        // 3. Seamlessly switch video capturer without renegotiation
        webRtcEngine?.startScreenShare(permissionData, targetW, targetH, callback)
    }

    private fun stopScreenSharing() {
        if (!isScreenSharing) return
        isScreenSharing = false
        updateScreenShareUi()
        clampDisplayRefreshRate(30f)

        // 1. Remove FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        val serviceIntent = Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_UPDATE_SHARING
            putExtra(CallService.EXTRA_SHARING_ACTIVE, false)
        }
        startService(serviceIntent)

        // 2. Return to camera
        webRtcEngine?.stopScreenShare()
    }

    private fun updateScreenShareUi() {
        tvScreenShareIndicator.visibility = if (isScreenSharing) View.VISIBLE else View.GONE
    }

    private fun terminateCallAndExit() {
        dataChannelController.sendEndCall()
        terminateCallLocally(showEnded = false)
        finish()
    }

    private fun terminateCallLocally(showEnded: Boolean) {
        if (isScreenSharing) {
            stopScreenSharing()
        }
        thermalMonitor.stop()
        mediaWatchdog.stop()
        networkMonitor.releaseAll()
        audioRouter.abandonAudioFocus()

        val serviceIntent = Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_STOP_CALL
        }
        startService(serviceIntent)

        webRtcEngine?.close()
        webRtcEngine = null
        signalingClient?.disconnect()
        signalingClient = null
        handshakeResender?.stop()
        handshakeResender = null
        handshakeManager?.eraseSession()
        handshakeManager = null

        if (showEnded) {
            callStateMachine.transitionTo(CallState.CALL_ENDED)
        }
    }

    private fun showWaiting(title: String, subtitle: String) {
        waitingLayout.visibility = View.VISIBLE
        controlsLayout.visibility = View.GONE
        remoteVideoView.visibility = View.GONE
        localVideoView.visibility = View.GONE
        btnAction.visibility = View.GONE
        pairingContainer.visibility = View.GONE
        tvStatus.text = title
        tvSubstatus.text = subtitle
        tvSubstatus.visibility = View.VISIBLE
    }

    private fun showActiveCall() {
        waitingLayout.visibility = View.GONE
        controlsLayout.visibility = View.VISIBLE
        remoteVideoView.visibility = View.VISIBLE
        localVideoView.visibility = View.VISIBLE
    }

    private fun showErrorState(title: String, subtitle: String, actionText: String, onAction: () -> Unit) {
        waitingLayout.visibility = View.VISIBLE
        controlsLayout.visibility = View.GONE
        tvStatus.text = title
        tvSubstatus.text = subtitle
        tvSubstatus.visibility = View.VISIBLE
        btnAction.text = actionText
        btnAction.visibility = View.VISIBLE
        btnAction.setOnClickListener { onAction() }
    }

    override fun onPause() {
        super.onPause()
        // Section 3.4 & 2.4: Camera and mic stopped when minimized, unless screen sharing. Peer sees Paused.
        if (!isScreenSharing && callStateMachine.currentState == CallState.CONNECTED) {
            webRtcEngine?.setAudioEnabled(false)
            webRtcEngine?.setVideoEnabled(false)
            dataChannelController.sendPausedState(true)
        } else if (callStateMachine.currentState == CallState.WAITING_FOR_PEER ||
                   callStateMachine.currentState == CallState.WAITING_FOR_SERVER) {
            // Section 2.4: Closes daemon connection if minimized while waiting
            signalingClient?.disconnect()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isScreenSharing && callStateMachine.currentState == CallState.CONNECTED) {
            webRtcEngine?.setAudioEnabled(!isMicMuted)
            webRtcEngine?.setVideoEnabled(!isCameraOff)
            dataChannelController.sendPausedState(false)
        } else if (callStateMachine.currentState == CallState.WAITING_FOR_PEER ||
                   callStateMachine.currentState == CallState.WAITING_FOR_SERVER) {
            // Reconnects on return
            signalingClient?.connect()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Section 4.3: Handle portrait and landscape orientation
        val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        remoteVideoView.setScalingType(
            if (isLandscape) org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT
            else org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FILL
        )
        if (isScreenSharing) {
            val (w, h) = ScreenShareConfig.calculateDimensions(
                resources.displayMetrics.widthPixels,
                resources.displayMetrics.heightPixels,
                isLandscape
            )
            webRtcEngine?.updateScreenShareResolution(w, h)
        }
    }

    /**
     * Section 6.2: Display Refresh Rate Clamping:
     * Clamps display rendering to 30 Hz for camera and 60 Hz for screen share,
     * preventing 120 Hz LTPO display GPU compositing waste.
     */
    fun clampDisplayRefreshRate(fps: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                remoteVideoView.holder.surface?.let { surface ->
                    if (surface.isValid) {
                        surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                    }
                }
                localVideoView.holder.surface?.let { surface ->
                    if (surface.isValid) {
                        surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    override fun onThermalMitigationRequired(scaleDownTo720p: Boolean, targetFps: Int) {
        webRtcEngine?.applyThermalMitigation(scaleDownTo720p, targetFps)
    }

    override fun onThermalNormalized() {
        webRtcEngine?.applyThermalMitigation(false, VideoConfig.CAMERA_FPS_TARGET)
    }

    override fun onDestroy() {
        super.onDestroy()
        terminateCallLocally(showEnded = false)
        localVideoView.release()
        remoteVideoView.release()
        eglBase?.release()
    }
}

open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}
