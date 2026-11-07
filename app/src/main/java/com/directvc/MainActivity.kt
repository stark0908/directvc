package com.directvc

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Rational
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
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
import com.directvc.call.IWebRtcEngine
import com.directvc.call.RecoveryCoordinator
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
import com.directvc.session.SessionRouter
import com.directvc.session.SessionRouterListener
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
    private lateinit var btnServerSettings: ImageButton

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
    private lateinit var btnShareLogs: Button
    private lateinit var tvDebugStatus: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var statsSummaryRunnable: Runnable? = null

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
    private var sessionRouter: SessionRouter? = null
    var webRtcEngine: IWebRtcEngine? = null
    var webRtcEngineFactory: ((Context, EglBase, WebRtcEventListener, CodecErrorHandler) -> IWebRtcEngine) =
        { ctx, egl, l, err -> WebRtcEngine(ctx, egl, l, err) }
    private var eglBase: EglBase? = null
    lateinit var recoveryCoordinator: RecoveryCoordinator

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

    private val resetLockLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            executeReset()
        }
    }

    private val shareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        com.directvc.log.DeviceLog.deleteExportedDiagnostics(this)
    }

    companion object {
        private const val PERMISSION_REQUEST_CODE = 2001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        com.directvc.log.DeviceLog.init(this)
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            com.directvc.log.DeviceLog.logAppCrash(throwable)
            com.directvc.log.DeviceLog.flush()
            defaultHandler?.uncaughtException(thread, throwable)
        }
        com.directvc.log.DeviceLog.logAppStart(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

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
        identitySigner = AndroidKeystoreIdentitySigner(context = this)
        pairingManager = PairingManager(identitySigner, storage)
        callStateMachine = CallStateMachine(this)
        audioRouter = AudioRouter(this, this)
        networkMonitor = NetworkMonitor(this)
        mediaWatchdog = MediaWatchdog(this, mainHandler)
        dataChannelController = DataChannelController(this)
        thermalMonitor = ThermalMonitor(this, this, mainHandler)

        bindViews()
        initVideoRenderers()
        logDeviceCapabilities()
        setupBackPressAndPip()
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
        btnServerSettings = findViewById(R.id.btn_server_settings)
        btnServerSettings.setOnClickListener { showServerSettingsDialog() }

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
        btnShareLogs = findViewById(R.id.btn_share_logs)
        tvDebugStatus = findViewById(R.id.tv_debug_status)

        btnEndCall.setOnClickListener { terminateCallAndExit() }
        btnMic.setOnClickListener { toggleMic() }
        btnCamera.setOnClickListener { toggleCamera() }
        btnSwitchCamera.setOnClickListener { switchCamera() }
        btnScreenShare.setOnClickListener { toggleScreenShare() }
        btnPair.setOnClickListener { startPairingFlow() }
        btnMatch.setOnClickListener { onMatchClicked() }
        btnResetPairing.setOnClickListener { requestResetWithScreenLock() }

        btnShareLogs.setOnClickListener {
            val exportFile = com.directvc.log.DeviceLog.exportLogsForSharing(this) ?: return@setOnClickListener
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "${packageName}.fileprovider", exportFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            shareLauncher.launch(Intent.createChooser(shareIntent, "Share Logs"))
        }

        if (BuildConfig.DEBUG) {
            tvDebugStatus.visibility = View.VISIBLE
            com.directvc.log.DeviceLog.onDebugStatusListener = { status ->
                runOnUiThread { tvDebugStatus.text = status }
            }
        } else {
            tvDebugStatus.visibility = View.GONE
        }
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
            return
        }

        // Section 3.1 & Phase 15.1 Gap 1: If CallService already owns an active running call,
        // reattach MainActivity to the existing call rather than tearing it down!
        val existingEngine = CallService.activeEngine
        if (existingEngine != null && !existingEngine.isClosed) {
            webRtcEngine = existingEngine
            existingEngine.attachLocalSink(localVideoView)
            existingEngine.attachRemoteSink(remoteVideoView)
            sessionRouter = CallService.activeSessionRouter as? com.directvc.session.SessionRouter
            signalingClient = CallService.activeSignalingClient as? com.directvc.net.SignalingClient
            callStateMachine.transitionTo(CallState.CONNECTED)
            showActiveCall()
            startStatsLogging()
            return
        }

        startCallFlow()
    }

    private fun showPairingUi() {
        waitingLayout.visibility = View.VISIBLE
        pairingContainer.visibility = View.VISIBLE
        controlsLayout.visibility = View.GONE
        btnServerSettings.visibility = View.GONE
        tvStatus.text = "Pair New Device"
        tvSubstatus.visibility = View.GONE
        btnAction.visibility = View.GONE
        btnShareLogs.visibility = View.GONE
        etServerUrl.setText(storage.getServerUrl())
    }

    private fun ensureIdentityKeyOrHandleMissing(): Boolean {
        val hasPinnedPeer = storage.getPinnedPeerKey() != null
        val hasKey = try {
            identitySigner.hasKey()
        } catch (t: Throwable) {
            showErrorState(
                "Keystore Error",
                "Secure hardware Keystore reported an error. Please retry.",
                "Retry"
            ) {
                ensureIdentityKeyOrHandleMissing()
            }
            return false
        }

        if (!hasKey) {
            if (hasPinnedPeer) {
                // Key missing but pinned peer exists: clear the pin and show "Pair again"
                storage.clearPinnedPeer()
                showErrorState(
                    "Identity Key Missing",
                    "Device identity key is missing from secure hardware. Pinned pairing has been cleared. Please pair again.",
                    "Pair Again"
                ) {
                    showPairingUi()
                }
                return false
            } else {
                // Key missing and no pinned peer: create a key
                try {
                    identitySigner.createKeyIfNeeded()
                } catch (se: SecurityException) {
                    showErrorState("Security Rejection", se.message ?: "Software keys rejected", "Close") { finish() }
                    return false
                } catch (t: Throwable) {
                    showErrorState("Keystore Error", "Failed to generate identity key: ${t.javaClass.simpleName}", "Retry") {
                        ensureIdentityKeyOrHandleMissing()
                    }
                    return false
                }
            }
        }
        return true
    }

    private fun requestBatteryOptimizationExemptionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("BatteryExemption", t.javaClass.simpleName)
            }
        }
    }

    private fun startPairingFlow() {
        requestBatteryOptimizationExemptionIfNeeded()
        if (!ensureIdentityKeyOrHandleMissing()) return
        val inputUrl = etServerUrl.text.toString().trim()
        val effectiveUrl = if (inputUrl.isNotEmpty()) inputUrl else storage.getServerUrl()
        if (!com.directvc.net.ServerAddress.isValid(effectiveUrl)) {
            showErrorState(
                "Invalid Address",
                "Enter a wss:// server address (e.g. wss://<laptop>.ts.net/ws).",
                "Back"
            ) {
                showPairingUi()
            }
            return
        }
        storage.setServerUrl(effectiveUrl)

        signalingClient?.disconnect()
        signalingClient = SignalingClient(
            effectiveUrl,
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

    private fun requestResetWithScreenLock() {
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isSecure = keyguardManager?.isDeviceSecure ?: false
        if (!isSecure) {
            showErrorState(
                "Screen Lock Required",
                "DirectVC requires a device screen lock (PIN, pattern, or password) to reset identity keys. Set a screen lock in Android Settings before resetting.",
                "Back"
            ) {
                showPairingUi()
            }
            return
        }

        val confirmIntent = keyguardManager?.createConfirmDeviceCredentialIntent(
            "Reset Identity & Pairing",
            "Confirm your screen lock to delete your identity key and reset pairing."
        )

        if (confirmIntent != null) {
            resetLockLauncher.launch(confirmIntent)
        } else {
            showErrorState(
                "Screen Lock Unavailable",
                "Unable to authenticate device screen lock.",
                "Back"
            ) {
                showPairingUi()
            }
        }
    }

    fun executeReset() {
        com.directvc.log.DeviceLog.reset()
        pairingManager.resetIdentityAndPairing()
        // Create fresh identity key for the next pairing session (fixes reset crash)
        identitySigner.createKeyIfNeeded()
        showPairingUi()
    }

    private fun startCallFlow() {
        closeWebRtcEngine()
        if (::recoveryCoordinator.isInitialized) {
            recoveryCoordinator.pendingRecoveryPayloads.clear()
        }
        if (!ensureIdentityKeyOrHandleMissing()) return
        val serverUrl = storage.getServerUrl()
        if (!com.directvc.net.ServerAddress.isValid(serverUrl)) {
            showPairingUi()
            showErrorState(
                "Invalid Address",
                "Enter a wss:// server address.",
                "Back"
            ) {
                showPairingUi()
            }
            return
        }
        val pinnedKey = storage.getPinnedPeerKey()
        if (pinnedKey == null) {
            showPairingUi()
            return
        }
        callStateMachine.transitionTo(CallState.WAITING_FOR_SERVER)

        setupSessionRouter(pinnedKey)
        signalingClient?.disconnect()
        signalingClient = SignalingClient(
            serverUrl,
            identitySigner,
            mode = "call",
            listener = this
        )
        signalingClient?.connect()
    }

    private fun setupSessionRouter(pinnedKey: ByteArray) {
        val router = SessionRouter(
            localSigner = identitySigner,
            pinnedPeerPublicKey = pinnedKey,
            listener = object : SessionRouterListener {
                override fun sendRelayMessage(json: JSONObject) {
                    recoveryCoordinator.sendRelayOrRecoveryPayload(json)
                }

                override fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (sdp: String) -> Unit) {
                    runOnUiThread {
                        if (!isIceRestart && callStateMachine.currentState != CallState.HANDSHAKE && callStateMachine.currentState != CallState.RECONNECTING) {
                            callStateMachine.transitionTo(CallState.CONNECTING)
                        }
                        webRtcEngine?.createOffer(object : SdpObserverAdapter() {
                            override fun onCreateSuccess(desc: SessionDescription) {
                                webRtcEngine?.setLocalDescription(desc, object : SdpObserverAdapter() {})
                                onOfferReady(desc.description)
                            }
                        }, isIceRestart = isIceRestart)
                    }
                }

                override fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (sdp: String) -> Unit) {
                    runOnUiThread {
                        if (gen <= 1 && callStateMachine.currentState != CallState.RECONNECTING) {
                            callStateMachine.transitionTo(CallState.CONNECTING)
                        }
                        val engine = webRtcEngine ?: return@runOnUiThread
                        val sessionDesc = SessionDescription(SessionDescription.Type.OFFER, sdp)
                        engine.setRemoteDescription(sessionDesc, object : SdpObserverAdapter() {
                            override fun onSetSuccess() {
                                engine.createAnswer(object : SdpObserverAdapter() {
                                    override fun onCreateSuccess(desc: SessionDescription) {
                                        engine.setLocalDescription(desc, object : SdpObserverAdapter() {})
                                        onAnswerReady(desc.description)
                                    }
                                })
                            }
                        })
                    }
                }

                override fun onAnswerReceived(sdp: String, gen: Int) {
                    runOnUiThread {
                        val sessionDesc = SessionDescription(SessionDescription.Type.ANSWER, sdp)
                        webRtcEngine?.setRemoteDescription(sessionDesc, object : SdpObserverAdapter() {})
                    }
                }

                override fun onIceCandidateReceived(mid: String, mline: Int, cand: String) {
                    runOnUiThread {
                        webRtcEngine?.addRemoteIceCandidate(IceCandidate(mid, mline, cand))
                    }
                }

                override fun onEndOfCandidates() {}

                override fun onSessionActivated(isOfferer: Boolean) {}

                override fun onSessionReplaced(isOfferer: Boolean) {
                    runOnUiThread {
                        closeWebRtcEngine()
                        val engine = webRtcEngineFactory(this@MainActivity, eglBase!!, this@MainActivity, this@MainActivity)
                        webRtcEngine = engine
                        val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
                        engine.createPeerConnection(isOfferer, startingBitrate)
                        dataChannelController.dataChannel = engine.dataChannel
                    }
                }

                override fun onProtocolMismatch(error: String) {
                    runOnUiThread {
                        showErrorState(
                            "Update Needed",
                            "Protocol version mismatch. Please update both DirectVC apps to continue.",
                            "Try Again"
                        ) {
                            startCallFlow()
                        }
                    }
                }

                override fun onHandshakeFailed(reason: String) {
                    runOnUiThread {
                        showErrorState("Handshake Failed", reason, "Try Again") {
                            startCallFlow()
                        }
                    }
                }

                override fun onHandshakeTimeout() {
                    runOnUiThread {
                        recoveryCoordinator.handleHandshakeTimeout()
                    }
                }

                override fun onPeerSignatureVerified() {
                    runOnUiThread {
                        if (callStateMachine.currentState != CallState.RECONNECTING) {
                            callStateMachine.transitionTo(CallState.CONNECTING)
                        }
                    }
                }
            }
        )
        sessionRouter = router
        recoveryCoordinator = RecoveryCoordinator(
            callStateMachine = callStateMachine,
            sessionRouter = router,
            dataChannelController = dataChannelController,
            sendDaemonRelay = { json ->
                val dataB64 = CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8))
                signalingClient?.sendRelay(dataB64)
            },
            isDaemonAuthenticated = { signalingClient?.isAuthenticated == true },
            connectDaemon = { signalingClient?.connect() },
            disconnectDaemon = { signalingClient?.disconnect() },
            createEngine = { isOfferer ->
                val engine = webRtcEngineFactory(this@MainActivity, eglBase!!, this@MainActivity, this@MainActivity)
                webRtcEngine = engine
                engine.attachLocalSink(localVideoView)
                engine.attachRemoteSink(remoteVideoView)
                val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
                engine.createPeerConnection(isOfferer, startingBitrate)
                dataChannelController.dataChannel = engine.dataChannel
                engine
            },
            closeEngine = { closeWebRtcEngine() }
        )
    }

    fun closeWebRtcEngine() {
        CallService.activeEngine = null
        CallService.activeSessionRouter = null
        CallService.activeSignalingClient = null
        webRtcEngine?.close()
        webRtcEngine = null
        dataChannelController.channelWrapper = null
    }

    // CallStateListener implementation
    override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
        runOnUiThread {
            if (oldState == CallState.CONNECTED && newState != CallState.CONNECTED) {
                stopStatsLogging()
            }
            if (newState == CallState.CONNECTED) {
                startStatsLogging()
            }

            if (oldState == CallState.HANDSHAKE && newState == CallState.WAITING_FOR_PEER) {
                if (::recoveryCoordinator.isInitialized) {
                    recoveryCoordinator.handleHandshakeTimeout()
                }
            } else if (newState == CallState.RECOVERY_FAILED) {
                if (::recoveryCoordinator.isInitialized) {
                    recoveryCoordinator.handleRecoveryFailure()
                }
            }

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

    override fun onInvalidServerAddress(error: String) {
        runOnUiThread {
            showErrorState(
                "Invalid Address",
                error,
                "Back"
            ) {
                showPairingUi()
            }
        }
    }

    override fun onAuthOk() {
        runOnUiThread {
            if (callStateMachine.currentState == CallState.RECONNECTING) {
                if (::recoveryCoordinator.isInitialized) {
                    recoveryCoordinator.flushPendingRecoveryPayloadsIfReady()
                }
            } else if (signalingClient?.mode == "call") {
                callStateMachine.transitionTo(CallState.WAITING_FOR_PEER)
            }
        }
    }

    override fun onConnectionReplaced() {
        runOnUiThread {
            showErrorState(
                "Connection Replaced",
                "This connection was replaced by a newer session.",
                "Rejoin"
            ) {
                startCallFlow()
            }
        }
    }

    override fun onAuthFailed(code: Int, reason: String) {
        runOnUiThread {
            if (code == 4409) {
                onConnectionReplaced()
                return@runOnUiThread
            }
            showErrorState("Authentication Failed", "Device public key is not approved ($code)", "Pair Again") {
                showPairingUi()
            }
        }
    }

    override fun onPeerPresent() {
        runOnUiThread {
            if (::recoveryCoordinator.isInitialized) {
                recoveryCoordinator.onPeerPresent()
            }
        }
    }

    override fun onPeerLeft() {
        if (callStateMachine.currentState == CallState.HANDSHAKE) {
            sessionRouter?.reset()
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

            // Call mode relay routed through SessionRouter
            sessionRouter?.onRelayMessageReceived(json)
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

    // WebRtcEventListener implementation
    override fun onLocalDescriptionCreated(sdp: SessionDescription) {}

    override fun onLocalIceCandidateGathered(candidate: IceCandidate) {
        sessionRouter?.sendIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
    }

    override fun onIceGatheringCompleted() {
        sessionRouter?.sendEndOfCandidates()
    }

    override fun onRemoteVideoTrack(track: org.webrtc.VideoTrack) {
        runOnUiThread {
            track.addSink(remoteVideoView)
        }
    }

    override fun onP2PMediaConnected() {
        runOnUiThread {
            // Section 1.1 & 7.3: Disconnect-on-Connect
            signalingClient?.disconnect()

            CallService.activeEngine = webRtcEngine
            CallService.activeSessionRouter = sessionRouter
            CallService.activeSignalingClient = signalingClient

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
            if (::recoveryCoordinator.isInitialized) {
                recoveryCoordinator.triggerReconnect()
            }
        }
    }

    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) {
        // Ciphers validated (SRTP_AEAD_AES_256_GCM)
    }

    override fun onCipherNegotiationRejected(reason: String) {
        runOnUiThread {
            terminateCallLocally(showEnded = false)
            showErrorState(
                "Security Rejection",
                reason,
                "Close"
            ) {
                finish()
            }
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
        runOnUiThread {
            if (::recoveryCoordinator.isInitialized) {
                recoveryCoordinator.handleIncomingReconnect()
            }
        }
    }

    override fun onEncryptedMessageReceived(encJson: JSONObject) {
        sessionRouter?.onRelayMessageReceived(encJson)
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
        webRtcEngine?.reinitializeDecoder()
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

        // 2. Calculate dimensions using maximumWindowMetrics (Section 3.5)
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val bounds = windowManager.maximumWindowMetrics.bounds
        val (targetW, targetH) = ScreenShareConfig.calculateDimensions(
            bounds.width(),
            bounds.height(),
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
        CallService.activeEngine = null
        CallService.activeSessionRouter = null
        CallService.activeSignalingClient = null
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

        closeWebRtcEngine()
        if (::recoveryCoordinator.isInitialized) {
            recoveryCoordinator.pendingRecoveryPayloads.clear()
        }
        signalingClient?.disconnect()
        signalingClient = null
        sessionRouter?.reset()
        sessionRouter = null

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
        btnServerSettings.visibility = View.VISIBLE
        btnShareLogs.visibility = View.VISIBLE
        tvStatus.text = title
        tvSubstatus.text = subtitle
        tvSubstatus.visibility = View.VISIBLE
    }

    private fun showServerSettingsDialog() {
        val input = EditText(this).apply {
            setText(storage.getServerUrl())
            hint = "wss://<host>/ws"
            setSingleLine(true)
            setPadding(48, 32, 48, 32)
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Server Address")
            .setMessage("Update the signaling server WebSocket URL (e.g. for Azure):")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newUrl = input.text.toString().trim()
                if (com.directvc.net.ServerAddress.isValid(newUrl)) {
                    storage.setServerUrl(newUrl)
                    signalingClient?.disconnect()
                    if (pairingManager.isPairedAndLocked()) {
                        startCallFlow()
                    } else {
                        startPairingFlow()
                    }
                } else {
                    showErrorState(
                        "Invalid Address",
                        "Address must be a valid wss:// URL.",
                        "Back"
                    ) {
                        showWaiting(tvStatus.text.toString(), tvSubstatus.text.toString())
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showActiveCall() {
        btnServerSettings.visibility = View.GONE
        val isVideo = webRtcEngine?.isVideoSupported != false
        if (isVideo) {
            waitingLayout.visibility = View.GONE
            controlsLayout.visibility = View.VISIBLE
            remoteVideoView.visibility = View.VISIBLE
            localVideoView.visibility = View.VISIBLE
            btnCamera.visibility = View.VISIBLE
            btnSwitchCamera.visibility = View.VISIBLE
            btnScreenShare.visibility = View.VISIBLE
        } else {
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            btnCamera.visibility = View.GONE
            btnSwitchCamera.visibility = View.GONE
            btnScreenShare.visibility = View.GONE
            controlsLayout.visibility = View.VISIBLE
            waitingLayout.visibility = View.VISIBLE
            pairingContainer.visibility = View.GONE
            btnAction.visibility = View.GONE
            tvStatus.text = "Connected (Audio Only)"
            tvSubstatus.text = "Video isn't supported on this phone"
            tvSubstatus.visibility = View.VISIBLE
            com.directvc.log.DeviceLog.logStateChange("CONNECTED", "AUDIO_ONLY", "Video isn't supported on this phone")
        }
        btnShareLogs.visibility = View.GONE
    }

    private fun showErrorState(title: String, subtitle: String, actionText: String, onAction: () -> Unit) {
        waitingLayout.visibility = View.VISIBLE
        controlsLayout.visibility = View.GONE
        btnServerSettings.visibility = View.VISIBLE
        tvStatus.text = title
        tvSubstatus.text = subtitle
        tvSubstatus.visibility = View.VISIBLE
        btnAction.text = actionText
        btnAction.visibility = View.VISIBLE
        btnAction.setOnClickListener { onAction() }
        btnShareLogs.visibility = View.VISIBLE
    }

    private fun setupBackPressAndPip() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (callStateMachine.currentState == CallState.CONNECTED && !isScreenSharing) {
                    enterCallPictureInPicture()
                } else if (callStateMachine.currentState == CallState.CONNECTED) {
                    moveTaskToBack(true)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (callStateMachine.currentState == CallState.CONNECTED && !isScreenSharing) {
            enterCallPictureInPicture()
        }
    }

    private fun enterCallPictureInPicture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val aspectRatio = if (isLandscape) Rational(16, 9) else Rational(9, 16)
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(aspectRatio)
                    .build()
                enterPictureInPictureMode(params)
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("PiP", t.javaClass.simpleName)
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            controlsLayout.visibility = View.GONE
            waitingLayout.visibility = View.GONE
            tvDebugStatus.visibility = View.GONE
        } else {
            if (callStateMachine.currentState == CallState.CONNECTED) {
                controlsLayout.visibility = View.VISIBLE
                if (BuildConfig.DEBUG) {
                    tvDebugStatus.visibility = View.VISIBLE
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isInteractive = pm?.isInteractive ?: true

        // Phase 15.1: If screen is off (power button or pocket), pause camera capturer only.
        // NEVER mute microphone! Audio continues streaming uninterrupted.
        if (!isInteractive && !isScreenSharing && callStateMachine.currentState == CallState.CONNECTED) {
            webRtcEngine?.setVideoEnabled(false)
            dataChannelController.sendVideoPausedState(true)
        } else if (!isScreenSharing && callStateMachine.currentState == CallState.CONNECTED && !isInPictureInPictureMode) {
            // Minimized without PiP: pause video only
            webRtcEngine?.setVideoEnabled(false)
            dataChannelController.sendVideoPausedState(true)
        } else if (callStateMachine.currentState == CallState.WAITING_FOR_PEER ||
                   callStateMachine.currentState == CallState.WAITING_FOR_SERVER) {
            signalingClient?.disconnect()
        }
    }

    override fun onResume() {
        super.onResume()
        com.directvc.log.DeviceLog.deleteExportedDiagnostics(this)
        if (!isScreenSharing && callStateMachine.currentState == CallState.CONNECTED) {
            webRtcEngine?.setAudioEnabled(!isMicMuted)
            if (!isCameraOff) {
                webRtcEngine?.setVideoEnabled(true)
                dataChannelController.sendVideoPausedState(false)
            }
        } else if (callStateMachine.currentState == CallState.WAITING_FOR_PEER ||
                   callStateMachine.currentState == CallState.WAITING_FOR_SERVER) {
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
            val bounds = windowManager.maximumWindowMetrics.bounds
            val (w, h) = ScreenShareConfig.calculateDimensions(
                bounds.width(),
                bounds.height(),
                isLandscape
            )
            webRtcEngine?.updateScreenShareResolution(w, h)
        }
    }

    private fun logDeviceCapabilities() {
        try {
            val sdk = Build.VERSION.SDK_INT
            val hasStrongBox = packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            val keyLevel = if (hasStrongBox) "STRONGBOX" else "TEE"
            com.directvc.log.DeviceLog.logDeviceSecurity(sdk, hasStrongBox, keyLevel)

            val codecs = com.directvc.media.CodecUtils.getDeviceSupportedCodecs()
            com.directvc.log.DeviceLog.logDeviceCodecs(
                codecs.h265EncoderName,
                codecs.h265DecoderName,
                codecs.h264EncoderName,
                codecs.h264DecoderName
            )

            val bounds = windowManager.maximumWindowMetrics.bounds
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val (targetW, targetH) = com.directvc.media.ScreenShareConfig.calculateDimensions(
                bounds.width(),
                bounds.height(),
                isLandscape
            )
            com.directvc.log.DeviceLog.logDeviceSizes(
                com.directvc.media.VideoConfig.CAMERA_WIDTH,
                com.directvc.media.VideoConfig.CAMERA_HEIGHT,
                targetW,
                targetH,
                com.directvc.media.ScreenShareConfig.FPS_MOTION
            )
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("MainActivity", t.javaClass.simpleName)
        }
    }

    private fun startStatsLogging() {
        stopStatsLogging()
        var secondsCount = 0
        val runnable = object : Runnable {
            override fun run() {
                if (callStateMachine.currentState == CallState.CONNECTED) {
                    secondsCount++
                    // 1-second watchdog sample feeding onStatsSample (Section 2.3)
                    webRtcEngine?.pollWatchdogMetrics { audioPackets, videoPackets, framesDecoded, bweKbps ->
                        mediaWatchdog.onStatsSample(audioPackets, videoPackets, framesDecoded, bweKbps)
                    }

                    // 1-second weak Wi-Fi check for cellular standby backup (Section 2.2)
                    networkMonitor.checkCurrentWifiSignal()

                    // 10-second stats summary for device log (Section 3.7)
                    if (secondsCount >= 10) {
                        secondsCount = 0
                        webRtcEngine?.pollStatsSummary()
                    }
                    mainHandler.postDelayed(this, 1000L)
                }
            }
        }
        statsSummaryRunnable = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    private fun stopStatsLogging() {
        statsSummaryRunnable?.let { mainHandler.removeCallbacks(it) }
        statsSummaryRunnable = null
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
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("MainActivity", t.javaClass.simpleName)
            }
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
        stopStatsLogging()
        // If user tapped End Call or closed app, terminate call.
        // If Android kills the Activity to reclaim RAM while backgrounded, CallService keeps call alive!
        if (isFinishing) {
            terminateCallLocally(showEnded = false)
        }
        localVideoView.release()
        remoteVideoView.release()
        eglBase?.release()
        com.directvc.log.DeviceLog.flush()
    }
}

open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}
