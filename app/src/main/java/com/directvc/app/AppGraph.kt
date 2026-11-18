package com.directvc.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.directvc.call.*
import com.directvc.crypto.*
import com.directvc.media.*
import com.directvc.net.NetworkMonitor
import com.directvc.net.ConnectionController
import com.directvc.net.ConnectionModel
import com.directvc.net.ServerAddress
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.pairing.*
import com.directvc.session.*
import com.directvc.thermal.*
import com.directvc.ui.*
import org.json.JSONObject
import org.webrtc.*

import android.content.ContextWrapper
import com.directvc.BuildConfig
import com.directvc.SdpObserverAdapter
import com.directvc.common.Observable

/** Application-context coordinator. Platform callbacks never target an activity. */
class AppGraph(context: Context) : ContextWrapper(context.applicationContext), CallStateListener, SignalingListener,
    WebRtcEventListener, CodecErrorHandler, DataChannelListener, MediaWatchdogListener, AudioFocusListener, ThermalListener {
    enum class UiRequest { PERMISSIONS, RESET, SETTINGS, BATTERY, CLOSE }
    val screen = Observable<UiState>(UiState.ConnectingToServer(0, ""))
    val uiRequest = Observable<UiRequest?>(null)
    val debugStatus = Observable("")
    val presence = Observable(false to false)
    val advisory = Observable(NetworkAdvisoryState.GREEN)
    val foregroundUi = ForegroundLifetime(::setForeground)
    var foreground = false
        private set
    val mainHandler = Handler(Looper.getMainLooper())
    val storage = SharedPreferencesAppStorage(applicationContext)
    val identitySigner = AndroidKeystoreIdentitySigner(context = applicationContext)
    val pairingManager = PairingManager(identitySigner, storage)
    val pairingConnectionController = PairingConnectionController(pairingManager, storage)
    val pairingController = PairingController(pairingManager, { address, listener ->
        SignalingClient(address, identitySigner, mode = "pair", listener = listener)
    }, BuildConfig.DEBUG)
    val appPresenter = AppPresenter()
    val callStateMachine = CallStateMachine(this, mainHandler, ownsTimeouts = false)
    private val idleCall by lazy { CallController(DefaultSessionScheduler(mainHandler)) {} }
    private val idleMedia = MediaController()
    private val callOwners = CallOwnerStore(::createCallOwners)
    private fun createCallOwners(): CallOwners {
        lateinit var call: CallController
        call = CallController(DefaultSessionScheduler(mainHandler), android.os.SystemClock::elapsedRealtime) { effect ->
            if (callOwners.current?.call === call) executeCallEffect(effect)
        }
        val media = MediaController(shareStopped = { request ->
            sharingRequests.cancel(request)
            updateSharingService(request, false)
        }, permissionRemoved = { id -> call.dispatch(CallEvent.Failed(id, CallOutcome.PERMISSION_REMOVED)) })
        return CallOwners(call, media)
    }
    val callController: CallController get() = callOwners.current?.call ?: idleCall
    val mediaController: MediaController get() = callOwners.current?.media ?: idleMedia
    val mediaChanges = Observable(MediaModel())

    private fun beginCallOwners() {
        val owners = callOwners.begin()
        val callSubscription = owners.call.observe(::renderCallModel)
        val mediaSubscription = owners.media.changes.observe { model ->
            val previous = mediaChanges.value
            if (previous.attemptId != model.attemptId || previous.cameraEnabled != model.cameraEnabled ||
                previous.shareInProgress != model.shareInProgress) {
                cameraStatsGeneration++
                callVideoQuality?.pause()
                if (statsSummaryRunnable != null) statsHandler.post { CallDiagnosticsCollector.resetQpBaseline() }
            }
            if (previous.sharing != model.sharing) dataChannelController.sendCameraState(model.sharing || !model.cameraOff)
            mediaChanges.set(model)
            (currentUiState as? UiState.InCall)?.let { setUiState(model.applyTo(it)) }
        }
        owners.detachObservers = { callSubscription(); mediaSubscription() }
    }
    private fun releaseCallOwners() {
        callOwners.current?.let(callOwners::release)
        mediaChanges.set(idleMedia.state)
    }
    val callCallbacks = CallCallbackScope({ runOnUiThread(it) }, isAttemptActive = { id ->
        callController.state.attemptId == id && callController.state.phase in setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)
    }, failed = { id, error ->
        com.directvc.log.DeviceLog.logError("CallCallback", error.javaClass.simpleName)
        callController.dispatch(CallEvent.Failed(id))
    })
    val sharingRequests = ShareServiceRequests()
    var pendingShareConsent: ShareRequest? = null
    val audioRouter = AudioRouter(applicationContext, this)
    val networkMonitor = NetworkMonitor(applicationContext)
    val mediaWatchdog = MediaWatchdog(this, mainHandler, bandwidthVideoPauseEnabled = false)
    val dataChannelController = DataChannelController(this, { mainHandler.post(it) }) { activeCallAttemptId }
    val thermalMonitor = ThermalMonitor(applicationContext, this, mainHandler)
    val networkHealthEvaluator = NetworkHealthEvaluator()
    var signalingClient: ConnectionController? = null
    val video = CallVideoAttachment(::onVideoAttachmentFailure)
    var webRtcEngine: IWebRtcEngine?
        get() = video.engine
        set(value) { video.replaceEngine(value) }
    private fun onVideoAttachmentFailure(origin: IWebRtcEngine, error: Exception) {
        com.directvc.log.DeviceLog.logError("VideoAttachment", error.javaClass.simpleName)
        if (webRtcEngine === origin) activeCallAttemptId?.let { callController.dispatch(CallEvent.Failed(it)) }
    }
    var webRtcEngineFactory: ((Context, EglBase, WebRtcEventListener, CodecErrorHandler) -> IWebRtcEngine) =
        { ctx, egl, listener, codecs -> WebRtcEngine(ctx, egl, listener, codecs) }
    val eglBase: EglBase by lazy { EglBase.create() }
    var sessionRouter: SessionRouter? = null
    private var recoveryCoordinator: RecoveryCoordinator? = null
    @Volatile private var engineCallbackToken: CallCallbackScope.Engine? = null
    private var resourceAttemptId: String? = null
    private var pendingCallCleanup: CallCleanup? = null
    private val invitationProtocol = InvitationProtocol(storage::getPinnedPeerKey, storage::getCallAttemptId)
    private val iceCandidateCounts = mutableMapOf<Pair<Int, String>, Int>()
    private var callVideoQuality: CallVideoQuality? = null
    @Volatile private var cameraStatsGeneration = 0L
    private var statsSummaryRunnable: Runnable? = null
    /** Reads stats reports off the UI thread. One thread for the app, so readings never overlap. */
    private val statsHandler: Handler by lazy { Handler(HandlerThread("directvc-stats").apply { start() }.looper) }
    /** Changes on every stats start/stop, so readings from an earlier run are dropped. */
    @Volatile private var statsGeneration = 0
    private var approvalCheckRunnable: Runnable? = null
    private var callTimerRunnable: Runnable? = null
    private var isPeerOnline = false
    private val activeCallAttemptId: String? get() = callController.state.attemptId
    private val currentUiState: UiState get() = screen.value
    private val peerMedia: PeerMediaFacts get() = mediaController.state.peer
    private val isMicMuted: Boolean get() = mediaController.state.micMuted
    private val isCameraOff: Boolean get() = mediaController.state.cameraOff
    private val isScreenSharing: Boolean get() = mediaController.state.sharing
    private var isPeerMicMuted: Boolean
        get() = peerMedia.micMuted
        set(value) { activeCallAttemptId?.let { mediaController.peer(it, peerMedia.copy(micMuted = value)) } }
    private var peerCameraOn: Boolean
        get() = peerMedia.cameraOn
        set(value) { activeCallAttemptId?.let { mediaController.peer(it, peerMedia.copy(cameraOn = value)) } }
    private var peerAudioPaused: Boolean
        get() = peerMedia.audioPaused
        set(value) { activeCallAttemptId?.let { mediaController.peer(it, peerMedia.copy(audioPaused = value)) } }
    private var peerVideoPaused: Boolean
        get() = peerMedia.videoPaused
        set(value) { activeCallAttemptId?.let { mediaController.peer(it, peerMedia.copy(videoPaused = value)) } }
    init {
        if (BuildConfig.DEBUG) com.directvc.log.DeviceLog.onDebugStatusListener = { status ->
            runOnUiThread { debugStatus.set(status) }
        }
        pairingController.observe { model ->
            if (model.phase != PairingPhase.IDLE || currentUiState is UiState.Pairing) {
                setUiState(model.screen())
                if (model.phase == PairingPhase.APPROVAL) startCallFlow()
            }
        }
    }
    fun requestUi(request: UiRequest) { uiRequest.set(request) }
    fun consumeUiRequest(request: UiRequest): Boolean {
        if (uiRequest.value != request) return false
        uiRequest.set(null)
        return true
    }
    private fun runOnUiThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }
    fun hasCapturePermissions() = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        .all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    fun setUiState(state: UiState) {
        screen.set(if (state is UiState.InCall) mediaController.state.applyTo(state) else state)
    }
    fun updatePresenceDots(serverConnected: Boolean, peerOnline: Boolean) {
        isPeerOnline = peerOnline
        presence.set(serverConnected to peerOnline)
    }
    fun onCallServiceStopped(expectedId: String?) {
        if (expectedId != null && activeCallAttemptId == expectedId && callController.state.phase in
            setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)) {
            callController.dispatch(CallEvent.Failed(expectedId))
        }
    }

    fun startCallTimer() {
        stopCallTimer()
        val tick = object : Runnable {
            override fun run() {
                if (callTimerRunnable !== this) return
                refreshMediaPermissions()
                if (callTimerRunnable === this) mainHandler.postDelayed(this, 1000L)
            }
        }
        callTimerRunnable = tick
        mainHandler.postDelayed(tick, 1000L)
    }
    fun stopCallTimer() {
        callTimerRunnable?.let(mainHandler::removeCallbacks)
        callTimerRunnable = null
    }
    fun setForeground(visible: Boolean, replacing: Boolean = false) {
        foreground = visible
        if (visible) {
            refreshMediaPermissions()
            if (pairingManager.isPairedAndLocked()) signalingClient?.connect()
        } else if (!replacing && callController.state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
            pairingController.cancel()
            signalingClient?.disconnect()
            cancelApprovalCheck()
        }
    }

    fun scheduleApprovalCheck() {
        cancelApprovalCheck()
        val runnable = Runnable {
            if (signalingClient?.mode == "call" && pairingConnectionController.pendingApproval() != null) {
                signalingClient?.connect()
            }
        }
        approvalCheckRunnable = runnable
        mainHandler.postDelayed(runnable, 4000L)
    }

    fun cancelApprovalCheck() {
        approvalCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        approvalCheckRunnable = null
    }

    fun getFormattedCallDuration(): String {
        val total = callController.durationMs() / 1000
        return String.format(java.util.Locale.ROOT, "%02d:%02d", total / 60, total % 60)
    }

    fun standbyState(
        isPeerOnline: Boolean,
        peerLabel: String = if (isPeerOnline) "User is Online" else "Waiting for User…",
        substatus: String = if (isPeerOnline) "Ready for a new direct call." else "DirectVC will notify when User opens the app."
    ): UiState.Standby {
        appPresenter.recordOutcome(peerLabel, substatus)
        val facts = signalingClient?.state ?: ConnectionModel()
        val interrupted = storage.getCallAttemptId() != null && callController.state.outcome == null && callController.state.phase == CallPhase.IDLE
        val presentation = appPresenter.standby(facts, peerLabel, substatus)
        return UiState.Standby(
        peerLabel = presentation.title,
        substatus = if (presentation.online && interrupted &&
            presentation.title !in setOf("No Answer", "Missed Call", "Call Declined", "Call Cancelled")) {
            "Previous call was interrupted. Rejoin to start a fresh secure session."
        } else presentation.message,
        isPeerOnline = presentation.online,
        actionText = if (interrupted) "Rejoin" else "Start Call",
    )
    }

    fun mediaAction(id: String? = activeCallAttemptId, action: () -> Unit) {
        if (id == null) return
        try { action() } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("MediaAction", e.javaClass.simpleName)
            callController.dispatch(CallEvent.Failed(id))
        }
    }

    fun refreshMediaPermissions() {
        mediaController.state.attemptId?.let { id -> mediaAction(id) { mediaController.permissions(id, hasCapturePermissions()) } }
    }

    fun requireCallPermissions(): Boolean {
        val granted = hasCapturePermissions() && ContextCompat.checkSelfPermission(this,
            Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            refreshMediaPermissions()
            requestUi(UiRequest.PERMISSIONS)
        }
        return granted
    }

    fun onPermissionsReady() {
        if (showPairingProblem()) return
        if (pairingController.state.phase in setOf(PairingPhase.CONNECTING, PairingPhase.WAITING,
                PairingPhase.STARTING, PairingPhase.COMMIT, PairingPhase.CHECKING_COMMIT,
                PairingPhase.REVEAL, PairingPhase.CHECKING_REVEAL, PairingPhase.COMPARE,
                PairingPhase.SIGNING, PairingPhase.CONFIRMING, PairingPhase.SAVING)) {
            setUiState(pairingController.state.screen())
            return
        }
        if (!pairingManager.isPairedAndLocked()) {
            showPairingUi()
            return
        }

        if (!storage.isServerApproved()) {
            val pendingCode = storage.getPendingApprovalCode() ?: ""
            setUiState(UiState.Pairing.AwaitingApproval(pendingCode))
            if (signalingClient == null) startCallFlow() else signalingClient?.connect()
            scheduleApprovalCheck()
            return
        }

        if (callController.state.phase != CallPhase.IDLE) return
        if (signalingClient != null) {
            if (currentUiState is UiState.PermissionRequired) setUiState(standbyState(isPeerOnline))
            signalingClient?.connect()
            return
        }

        startCallFlow()
    }

    fun showErrorState(title: String, subtitle: String, actionText: String, action: UiAction) {
        setUiState(UiState.Error(title, subtitle, actionText, action))
    }

    fun showPairingUi() {
        if (showPairingProblem()) return
        cancelApprovalCheck()
        setUiState(UiState.Pairing.EnterAddress)
    }

    fun ensureIdentityKeyOrHandleMissing(): Boolean {
        val hasPinnedPeer = storage.getPinnedPeerKey() != null
        val hasKey = try {
            identitySigner.hasKey()
        } catch (t: Throwable) {
            showErrorState(
                "Keystore Error",
                "Secure hardware Keystore reported an error. Please retry.",
                "Retry",
                UiAction.RetryIdentity
            )
            return false
        }

        if (!hasKey) {
            if (hasPinnedPeer) {
                storage.clearPinnedPeer()
                showErrorState(
                    "Identity Key Missing",
                    "Device identity key is missing from secure hardware. Pinned pairing has been cleared. Please pair again.",
                    "Pair Again",
                    UiAction.ShowPairing
                )
                return false
            } else {
                try {
                    identitySigner.createKeyIfNeeded()
                } catch (se: SecurityException) {
                    showErrorState("Security Rejection", se.message ?: "Software keys rejected", "Close", UiAction.Close)
                    return false
                } catch (t: Throwable) {
                    showErrorState("Keystore Error", "Failed to generate identity key: ${t.javaClass.simpleName}", "Retry", UiAction.RetryIdentity)
                    return false
                }
            }
        }
        return true
    }

    fun startPairingFlow() {
        if (!requireCallPermissions()) return
        if (showPairingProblem()) return
        cancelApprovalCheck()
        requestUi(UiRequest.BATTERY)
        if (!ensureIdentityKeyOrHandleMissing()) return

        if (pairingManager.isPairedAndLocked()) {
            if (!storage.isServerApproved()) {
                if (!pairingManager.resetPairing()) {
                    showPairingProblem()
                    return
                }
            } else {
                requestUi(UiRequest.RESET)
                return
            }
        }

        val serverUrl = storage.getServerUrl()
        if (!ServerAddress.isValid(serverUrl)) {
            requestUi(UiRequest.SETTINGS)
            return
        }

        signalingClient?.disconnect()
        signalingClient = null
        pairingController.start(java.util.UUID.randomUUID().toString(), serverUrl)
    }

    fun cancelPairing() {
        cancelApprovalCheck()
        pairingController.cancel()
        signalingClient?.disconnect()
    }

    fun showPairingProblem(): Boolean {
        val problem = pairingConnectionController.blockingState() ?: return false
        cancelApprovalCheck()
        signalingClient?.disconnect()
        setUiState(problem)
        return true
    }

    fun retryPairingSave() {
        when (pairingManager.retrySave()) {
            PairingWrite.Clear -> startPairingFlow()
            PairingWrite.ResetIdentity -> finishIdentityReset()
            is PairingWrite.Save -> onPermissionsReady()
            null -> showPairingProblem()
        }
    }

    fun finishIdentityReset() {
        cancelApprovalCheck()
        pairingController.cancel()
        signalingClient?.disconnect()
        com.directvc.log.DeviceLog.reset()
        if (!ensureIdentityKeyOrHandleMissing()) return
        showPairingUi()
        com.directvc.log.DeviceLog.logStateChange("IDENTITY", "RESET", "Local identity and pairing reset. Peer must also reset.")
    }

    fun startCallFlow() {
        if (!requireCallPermissions()) return
        if (showPairingProblem()) return
        closeWebRtcEngine()
        recoveryCoordinator?.pendingRecoveryPayloads?.clear()
        if (!ensureIdentityKeyOrHandleMissing()) return
        val serverUrl = storage.getServerUrl()
        if (!ServerAddress.isValid(serverUrl)) {
            showPairingUi()
            showErrorState(
                "Invalid Address",
                "Enter a wss:// server address.",
                "Back",
                UiAction.ShowPairing
            )
            return
        }
        val pinnedKey = storage.getPinnedPeerKey()
        if (pinnedKey == null) {
            showPairingUi()
            return
        }

        if (currentUiState !is UiState.Pairing.AwaitingApproval) {
            setUiState(UiState.Connecting("Connecting to server…"))
        }
        callStateMachine.transitionTo(CallState.WAITING_FOR_SERVER)

        signalingClient?.disconnect()
        if (signalingClient == null) signalingClient = ConnectionController({ listener ->
            SignalingClient(storage.getServerUrl(), identitySigner, mode = "call", listener = listener)
        }, this)
        signalingClient?.connect()
    }

    fun setupSessionRouter(pinnedKey: ByteArray) {
        sessionRouter?.reset()
        resetIceCandidateCounts()
        val attempt = callCallbacks.begin(requireNotNull(activeCallAttemptId))
        if (resourceAttemptId != attempt.id || callVideoQuality == null) {
            callVideoQuality = CallVideoQuality(storage.getVideoQualityMode(), android.os.SystemClock::elapsedRealtime)
        }
        resourceAttemptId = attempt.id
        mediaController.begin(attempt.id, newCall = false)
        lateinit var coordinator: RecoveryCoordinator

        fun createEngine(isOfferer: Boolean): IWebRtcEngine {
            val token = callCallbacks.newEngine(attempt)
            engineCallbackToken = token
            val callbacks = EngineCallbacks(callCallbacks, token, this, this)
            val engine = webRtcEngineFactory(applicationContext, eglBase, callbacks, callbacks)
            webRtcEngine = engine
            mediaController.attachEngine(attempt.id, engine)
            applyCameraQuality(engine)
            val startingBitrate = callVideoQuality?.takeStartHint(networkMonitor::getRecommendedStartingBitrateBps)
            engine.createPeerConnection(isOfferer, startingBitrate)
            dataChannelController.dataChannel = engine.dataChannel
            return engine
        }

        val router = SessionRouter(
            localSigner = identitySigner,
            pinnedPeerPublicKey = pinnedKey,
            listener = object : SessionRouterListener {
                override fun sendRelayMessage(json: JSONObject) = callCallbacks.post(attempt) {
                    coordinator.sendRelayOrRecoveryPayload(json)
                }

                override fun sendTerminalMessage(json: JSONObject) {
                    if (resourceAttemptId == attempt.id) coordinator.sendTerminalPayload(json)
                }

                override fun onEndCallReceived() = callCallbacks.post(attempt) {
                    callController.dispatch(CallEvent.End(attempt.id, notifyPeer = false))
                }

                override fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (String) -> Unit) = callCallbacks.post(attempt) {
                    val engine = webRtcEngine ?: createEngine(true)
                    val token = requireNotNull(engineCallbackToken)
                    engine.createOffer(scopedSdpObserver(token, "CreateOffer", created = { desc ->
                        engine.setLocalDescription(desc, scopedSdpObserver(token, "SetLocalOffer", set = {
                            onOfferReady(desc.description)
                        }))
                    }), isIceRestart)
                }

                override fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (String) -> Unit) = callCallbacks.post(attempt) {
                    val engine = webRtcEngine ?: createEngine(false)
                    val token = requireNotNull(engineCallbackToken)
                    val sanitized = AudioConfig.enforceAudioSdp(sdp)
                    engine.setRemoteDescription(SessionDescription(SessionDescription.Type.OFFER, sanitized),
                        scopedSdpObserver(token, "SetRemoteOffer", set = {
                            engine.createAnswer(scopedSdpObserver(token, "CreateAnswer", created = { desc ->
                                engine.setLocalDescription(desc, scopedSdpObserver(token, "SetLocalAnswer", set = {
                                    onAnswerReady(desc.description)
                                }))
                            }))
                        }))
                }

                override fun onAnswerReceived(sdp: String, gen: Int) = callCallbacks.post(attempt) {
                    val token = engineCallbackToken ?: return@post
                    val sanitized = AudioConfig.enforceAudioSdp(sdp)
                    webRtcEngine?.setRemoteDescription(SessionDescription(SessionDescription.Type.ANSWER, sanitized),
                        scopedSdpObserver(token, "SetRemoteAnswer"))
                }

                override fun onIceCandidateReceived(mid: String, mline: Int, cand: String) = callCallbacks.post(attempt) {
                    recordIceCandidate("REMOTE", cand)
                    webRtcEngine?.addRemoteIceCandidate(IceCandidate(mid, mline, cand))
                }

                override fun onEndOfCandidates() = callCallbacks.post(attempt) {
                    val generation = sessionRouter?.iceGeneration ?: 1
                    com.directvc.log.DeviceLog.logIceCandidateSetComplete("REMOTE", generation, iceCandidateCount(generation, "REMOTE"))
                }

                override fun onSessionActivated(isOfferer: Boolean) = callCallbacks.post(attempt) {
                    if (callController.state.phase == CallPhase.SETUP) {
                        callController.dispatch(CallEvent.Connecting(attempt.id))
                        callStateMachine.transitionTo(CallState.CONNECTING)
                        // Cipher verification can finish before the SDP completion callback.
                        if (webRtcEngine?.isCipherVerified == true) onP2PMediaConnected()
                    }
                }

                override fun onSessionReplaced(isOfferer: Boolean) = callCallbacks.post(attempt) { closeWebRtcEngine() }
                override fun onProtocolMismatch(error: String) = callCallbacks.post(attempt) {
                    callController.dispatch(CallEvent.Failed(attempt.id, CallOutcome.HANDSHAKE_FAILED))
                }
                override fun onHandshakeFailed(reason: String) = callCallbacks.post(attempt) {
                    callController.dispatch(CallEvent.Failed(attempt.id, CallOutcome.HANDSHAKE_FAILED))
                }
                override fun onHandshakeTimeout() = callCallbacks.post(attempt) {
                    callController.dispatch(CallEvent.Deadline(attempt.id, CallDeadline.HANDSHAKE))
                }
            }
        )
        sessionRouter = router
        coordinator = RecoveryCoordinator(
            callStateMachine = callStateMachine,
            sessionRouter = router,
            dataChannelController = dataChannelController,
            sendDaemonRelay = { json ->
                val correlated = CallAttemptCorrelation.tag(json, attempt.id)
                val dataB64 = CryptoUtils.toBase64Url(correlated.toString().toByteArray(Charsets.UTF_8))
                signalingClient?.sendRelay(dataB64)
            },
            isDaemonAuthenticated = { signalingClient?.isAuthenticated == true },
            connectDaemon = { signalingClient?.connect() },
            disconnectDaemon = { signalingClient?.disconnect() },
            createEngine = ::createEngine,
            closeEngine = { if (resourceAttemptId == attempt.id) closeWebRtcEngine() }
        )
        recoveryCoordinator = coordinator
    }

    fun scopedSdpObserver(
        token: CallCallbackScope.Engine, tag: String,
        created: (SessionDescription) -> Unit = {}, set: () -> Unit = {}
    ): SdpObserver = object : SdpObserverAdapter(tag, {
        callCallbacks.post(token) { callController.dispatch(CallEvent.Failed(token.attempt.id, CallOutcome.HANDSHAKE_FAILED)) }
    }) {
        override fun onCreateSuccess(desc: SessionDescription) = callCallbacks.post(token) { created(desc) }
        override fun onSetSuccess() = callCallbacks.post(token, set)
    }

    fun closeWebRtcEngine() {
        callCallbacks.invalidateEngine()
        engineCallbackToken = null

        val engine = webRtcEngine
        activeCallAttemptId?.let { mediaController.attachEngine(it, null) }
        webRtcEngine = null
        engine?.close()
        dataChannelController.close()
        callVideoQuality?.pause()
        CallDiagnosticsCollector.clearSnapshot()
        if (statsSummaryRunnable != null) statsHandler.post { CallDiagnosticsCollector.resetCounters() }
    }

    // CallStateListener implementation

    override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
        val expectedId = activeCallAttemptId
        runOnUiThread {
            if (expectedId != activeCallAttemptId) return@runOnUiThread
            activeCallAttemptId?.let { id ->
                when (newState) {
                    CallState.CONNECTED -> callController.dispatch(CallEvent.PhaseChanged(id, CallPhase.ACTIVE, android.os.SystemClock.elapsedRealtime()))
                    CallState.RECONNECTING -> callController.dispatch(CallEvent.PhaseChanged(id, CallPhase.RECOVERING, android.os.SystemClock.elapsedRealtime()))
                    else -> Unit
                }
            }
            if (oldState == CallState.CONNECTED && newState != CallState.CONNECTED) {
                stopStatsLogging()
                if (newState != CallState.RECONNECTING) stopCallTimer()
            }
            if (newState == CallState.CONNECTED) {
                startStatsLogging()
                startCallTimer()
            }

            when (newState) {
                CallState.WAITING_FOR_SERVER -> {
                    if (!storage.isServerApproved() && storage.isPairingLocked()) {
                        if (currentUiState !is UiState.Pairing.AwaitingApproval) {
                            val codeStr = storage.getPendingApprovalCode() ?: ""
                            setUiState(UiState.Pairing.AwaitingApproval(codeStr))
                        }
                    } else if (currentUiState !is UiState.Pairing.AwaitingApproval) {
                        setUiState(UiState.ConnectingToServer(0, storage.getServerUrl()))
                    }
                }
                CallState.WAITING_FOR_PEER -> {
                    if (currentUiState is UiState.InCall || currentUiState is UiState.Connecting) {
                        setUiState(standbyState(isPeerOnline))
                    } else if (currentUiState !is UiState.OutgoingCall && currentUiState !is UiState.IncomingCall) {
                        setUiState(standbyState(isPeerOnline))
                    }
                }
                CallState.HANDSHAKE -> {
                    setUiState(UiState.Connecting("Authenticating with User…"))
                }
                CallState.CONNECTING -> {
                    setUiState(UiState.Connecting("Establishing direct peer-to-peer path…"))
                }
                CallState.CONNECTED -> {
                    setUiState(peerMedia.applyTo(UiState.InCall(
                        isVideo = webRtcEngine?.isVideoSupported != false,
                        isMicMuted = isMicMuted,
                        isCameraOff = isCameraOff,
                        isScreenSharing = isScreenSharing,
                        isRemoteCameraOff = !peerCameraOn,
                        isRemoteMicMuted = isPeerMicMuted,
                        audioDevice = audioRouter.currentRoute
                    )))
                }
                CallState.RECONNECTING -> {
                    mediaWatchdog.rearmAudioGrace()
                    if (currentUiState is UiState.InCall) {
                        setUiState((currentUiState as UiState.InCall).copy(isReconnecting = true))
                    }
                }
                CallState.NO_DIRECT_PATH, CallState.TIMED_OUT, CallState.RECOVERY_FAILED -> {
                    activeCallAttemptId?.let { callController.dispatch(CallEvent.Failed(it,
                        if (newState == CallState.RECOVERY_FAILED) CallOutcome.RECOVERY_FAILED else CallOutcome.NO_DIRECT_PATH)) }
                }
                CallState.CALL_ENDED -> stopCallTimer()
                else -> {}
            }
        }
    }

    // SignalingListener implementation

    override fun onConnectedToServer() {
        updatePresenceDots(serverConnected = true, peerOnline = false)
        if (currentUiState is UiState.Standby) setUiState(standbyState(isPeerOnline = false))
    }

    override fun onServerUnreachable(error: String) {
        if (showPairingProblem()) return
        updatePresenceDots(serverConnected = false, peerOnline = false)
        if (currentUiState is UiState.Standby) {
            setUiState(standbyState(isPeerOnline = false))
            return
        }
        if (pairingConnectionController.pendingApproval() != null) {
            scheduleApprovalCheck()
            return
        }
        if (callController.state.phase in setOf(CallPhase.ENDED, CallPhase.TERMINATING)) return
        if (recoveryCoordinator?.onServerUnreachable(error) != false) {
            setUiState(UiState.ConnectingToServer(retryCount = 10, serverUrl = storage.getServerUrl()))
        }
    }

    override fun onInvalidServerAddress(error: String) {
        runOnUiThread {
            showErrorState(
                "Invalid Address",
                error,
                "Back",
                UiAction.ShowPairing
            )
        }
    }

    override fun onAuthOk() {
        updatePresenceDots(serverConnected = true, peerOnline = false)
        runOnUiThread {
            cancelApprovalCheck()
            val mode = signalingClient?.mode ?: return@runOnUiThread
            val pairingState = pairingConnectionController.onAuthenticated(mode)
            if (showPairingProblem()) return@runOnUiThread
            if (pairingState != null) {
                setUiState(pairingState)
                return@runOnUiThread
            }
            if (currentUiState is UiState.Pairing.AwaitingApproval) {
                Toast.makeText(this, "Pairing approved by server!", Toast.LENGTH_SHORT).show()
            }
            recoveryCoordinator?.flushPendingRecoveryPayloadsIfReady()
            if (signalingClient?.mode == "call" && callStateMachine.currentState in setOf(
                    CallState.WAITING_FOR_SERVER, CallState.WAITING_FOR_PEER
                )) {
                callStateMachine.transitionTo(CallState.WAITING_FOR_PEER)
                if (callController.state.phase == CallPhase.IDLE && currentUiState !is UiState.InCall) {
                    setUiState(standbyState(isPeerOnline = false))
                }
            }
        }
    }

    override fun onPeerPresent() {
        updatePresenceDots(serverConnected = true, peerOnline = true)
        runOnUiThread {
            if (showPairingProblem()) return@runOnUiThread
            if (signalingClient?.mode != "call") return@runOnUiThread
            if (callStateMachine.currentState in setOf(
                    CallState.HANDSHAKE, CallState.CONNECTING,
                    CallState.CONNECTED, CallState.RECONNECTING
                )) return@runOnUiThread

            // Presence dots update independently. If call teardown already returned
            // the card to standby, refresh that snapshot even when the state machine
            // still says CALL_ENDED; otherwise the dots can be green while the card
            // continues to say the peer is offline.
            if (currentUiState is UiState.Standby) {
                setUiState(standbyState(isPeerOnline = true))
                return@runOnUiThread
            }
            if (callStateMachine.currentState == CallState.CALL_ENDED) return@runOnUiThread

            if (currentUiState !is UiState.InCall && currentUiState !is UiState.OutgoingCall && currentUiState !is UiState.IncomingCall) {
                setUiState(standbyState(isPeerOnline = true))
            }
        }
    }

    override fun onPeerLeft() {
        updatePresenceDots(serverConnected = true, peerOnline = false)
        runOnUiThread {
            val pending = callController.state.phase in setOf(CallPhase.OUTGOING, CallPhase.INCOMING)
            if (pending) {
                callController.state.attemptId?.let { callController.dispatch(CallEvent.PeerUnavailable(it)) }
            } else if (callStateMachine.currentState == CallState.CONNECTING &&
                       webRtcEngine?.isIceConnectingOrConnected() == true) {
                // The peer may have disconnected signaling after establishing ICE.
            } else if (callStateMachine.currentState == CallState.HANDSHAKE ||
                       callStateMachine.currentState == CallState.CONNECTING) {
                activeCallAttemptId?.let { callController.dispatch(CallEvent.Failed(it, CallOutcome.OFFLINE)) }
            } else if (callStateMachine.currentState == CallState.CONNECTED) {
                // Section 2.1 Rule 4: P2P is connected directly; daemon disconnect is expected.
                // Do NOT abort healthy P2P calls or transition to RECONNECTING on daemon peer_left!
            } else if (currentUiState is UiState.Standby) {
                setUiState(standbyState(isPeerOnline = false))
            }
        }
    }

    override fun onConnectionReplaced() {
        runOnUiThread {
            showErrorState(
                "Connection Replaced",
                "This connection was replaced by a newer session.",
                "Rejoin",
                UiAction.Reconnect
            )
        }
    }

    override fun onAuthFailed(code: Int, reason: String) {
        runOnUiThread {
            if (code == 4409) {
                onConnectionReplaced()
                return@runOnUiThread
            }
            if (code == 4404) {
                showErrorState("Room Full", "Another active session is currently occupying the server.", "Retry", UiAction.RetryConnection)
                return@runOnUiThread
            }
            if (code == 4403) {
                val pairingState = pairingConnectionController.onForbidden(signalingClient?.mode ?: "")
                if (pairingState != null) {
                    cancelApprovalCheck()
                    setUiState(pairingState)
                    if (pairingState is UiState.Pairing.AwaitingApproval) {
                        scheduleApprovalCheck()
                    } else {
                        signalingClient?.disconnect()
                    }
                    return@runOnUiThread
                }
                showErrorState("Key Not Approved", "This device is not approved by server.", "Pair Again", UiAction.PairAgain)
                return@runOnUiThread
            }
            showErrorState("Authentication Failed", reason, "Pair Again", UiAction.PairAgain)
        }
    }

    fun pairAgainAfterAuthFailure() {
        if (showPairingProblem()) return
        if (pairingConnectionController.requiresScreenLockForPairAgain()) {
            requestUi(UiRequest.RESET)
        } else if (pairingManager.resetPairing()) {
            startPairingFlow()
        } else {
            showPairingProblem()
        }
    }

    // Pair-mode messages are consumed by the attempt-scoped PairingController listener.

    override fun onPairReady() = Unit

    override fun onPairDone() = Unit

    override fun onPairFailed(reason: String) = Unit

    override fun onRelayMessageReceived(dataBase64: String) {
        try {
            val rawBytes = CryptoUtils.fromBase64Url(dataBase64)
            val json = JSONObject(String(rawBytes, Charsets.UTF_8))

            // In-app call invitations
            when (json.optString("t")) {
                "call_request" -> handleIncomingCallRequest(json)
                "call_accepted" -> handleCallAccepted(json)
                "call_declined" -> handleCallDeclined(json)
                "call_cancelled" -> handleCallCancelled(json)
                else -> {
                    // Tier 2: Consent gating - drop unsolicited handshake/media packets in Standby
                    if (callController.state.phase in setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)) {
                        if (!CallAttemptCorrelation.matches(json, activeCallAttemptId)) {
                            com.directvc.log.DeviceLog.logError("CallAttempt", "StaleOrUncorrelatedRelayDropped")
                            return
                        }
                        json.remove(CallAttemptCorrelation.FIELD)
                        sessionRouter?.onRelayMessageReceived(json)
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun setCallAttemptId(callId: String) { storage.setCallAttemptId(callId) }

    fun clearCallAttemptId(expectedCallId: String? = null) {
        if (expectedCallId != null && storage.getCallAttemptId() != expectedCallId) return
        storage.setCallAttemptId(null)
    }

    fun sendCallRequest() {
        if (!requireCallPermissions()) return
        if (showPairingProblem()) return
        val allowed = pairingManager.isPairedAndLocked() &&
            signalingClient?.state?.let { it.authorized && it.peerOnline } == true
        if (allowed && callController.state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) beginCallOwners()
        callController.dispatch(CallEvent.Start(CryptoUtils.toBase64Url(CryptoUtils.generateRandomNonce(16)), allowed))
    }

    fun dispatchUiAction(action: UiAction) {
        when (action) {
            is UiAction.RequestPermissions -> requestUi(UiRequest.PERMISSIONS)
            UiAction.ResetPairing -> requestUi(UiRequest.RESET)
            UiAction.StartPairing -> startPairingFlow()
            is UiAction.MatchCode -> pairingController.dispatch(PairingEvent.Match(action.attemptId))
            is UiAction.RejectCode -> pairingController.dispatch(PairingEvent.Cancel(action.attemptId, mismatch = true))
            UiAction.CheckApproval -> {
                val approval = screen.value as? UiState.Pairing.AwaitingApproval ?: return
                cancelApprovalCheck()
                setUiState(approval.copy(checking = true))
                signalingClient?.connect()
            }
            UiAction.RetryPairingSave -> retryPairingSave()
            UiAction.ShowPairing -> showPairingUi()
            UiAction.RetryIdentity -> if (ensureIdentityKeyOrHandleMissing()) onPermissionsReady()
            UiAction.Close -> requestUi(UiRequest.CLOSE)
            UiAction.Reconnect -> startCallFlow()
            UiAction.RetryConnection -> if (pairingManager.isPairedAndLocked()) startCallFlow() else startPairingFlow()
            UiAction.PairAgain -> pairAgainAfterAuthFailure()
            UiAction.DismissOutcome -> if (screen.value is UiState.Standby) {
                appPresenter.dismissOutcome()
                setUiState(standbyState(isPeerOnline))
            }
            is UiAction.RetryCleanup -> action.attemptId?.let { callController.dispatch(CallEvent.RetryCleanup(it)) }
            is UiAction.RestoreScreen -> {
                // Reset authentication can finish after the call has moved on. Never restore an old live screen.
                if (action.screen is UiState.InCall || action.screen is UiState.Connecting ||
                    action.screen is UiState.IncomingCall || action.screen is UiState.OutgoingCall) {
                    when (callController.state.phase) {
                        CallPhase.ACTIVE, CallPhase.RECOVERING -> setUiState(mediaController.state.applyTo(UiState.InCall()))
                        CallPhase.IDLE -> onPermissionsReady()
                        else -> renderCallModel(callController.state)
                    }
                } else setUiState(action.screen)
            }
            UiAction.StartCall -> sendCallRequest()
            is UiAction.AcceptCall -> if (!showPairingProblem() && requireCallPermissions()) callController.dispatch(CallEvent.Accept(action.attemptId))
            is UiAction.DeclineCall -> callController.dispatch(CallEvent.Decline(action.attemptId))
            is UiAction.CancelCall -> callController.dispatch(CallEvent.Cancel(action.attemptId))
            is UiAction.ReturnToStandby -> if (callController.state.phase == CallPhase.ENDED &&
                callController.state.attemptId == action.attemptId) {
                action.attemptId?.let { callController.dispatch(CallEvent.Dismiss(it)) }
                releaseCallOwners()
                startCallFlow()
            }
            is UiAction.CallAgain -> if (callController.state.phase == CallPhase.ENDED &&
                callController.state.attemptId == action.attemptId) {
                action.attemptId?.let { callController.dispatch(CallEvent.Dismiss(it)) }
                releaseCallOwners()
                if (signalingClient?.state?.let { it.authorized && it.peerOnline } == true) sendCallRequest() else startCallFlow()
            }
        }
    }

    fun executeCallEffect(effect: CallEffect) {
        when (effect.kind) {
            CallEffectKind.PERSIST_ID -> setCallAttemptId(effect.id)
            CallEffectKind.CLEAR_ID -> {
                clearCallAttemptId(effect.id)
                if (callController.state.phase == CallPhase.IDLE) mediaController.end(effect.id)
            }
            CallEffectKind.NEW_CALL -> {
                appPresenter.dismissOutcome()
                mediaController.begin(effect.id, newCall = true)
            }
            CallEffectKind.RING -> audioRouter.playConnectChime()
            CallEffectKind.SEND_REQUEST -> sendSignedInvitation("call_request", "DirectVC-invite-v1", effect.id)
            CallEffectKind.SEND_ACCEPT -> sendSignedInvitation("call_accepted", "DirectVC-invite-accept-v1", effect.id)
            CallEffectKind.SEND_DECLINE -> sendSignedInvitation("call_declined", "DirectVC-invite-decline-v1", effect.id)
            CallEffectKind.SEND_CANCEL -> {
                sendSignedCallCancellation(effect.id)
                if (callController.state.phase == CallPhase.TERMINATING && callController.state.attemptId == effect.id) {
                    sessionRouter?.sendEndCall()
                    dataChannelController.sendEndCall()
                }
            }
            CallEffectKind.BEGIN_HANDSHAKE -> beginAcceptedCallHandshake()
            CallEffectKind.CLEANUP_REJOIN -> {
                startService(Intent(this, CallService::class.java).apply {
                    action = CallService.ACTION_TRANSFER_CALL
                    putExtra(CallService.EXTRA_PREVIOUS_CALL_ID, effect.id)
                    putExtra(CallService.EXTRA_CALL_ID, activeCallAttemptId)
                })
                terminateCallLocally(expectedId = effect.id, rejoining = true)
            }
            CallEffectKind.CLEANUP_END -> {
                terminateCallLocally(expectedId = effect.id)
                callController.dispatch(CallEvent.Released(effect.id))
            }
            CallEffectKind.START_TIMER, CallEffectKind.CANCEL_TIMER, CallEffectKind.START_HANDSHAKE_TIMER,
            CallEffectKind.START_CONNECTING_TIMER, CallEffectKind.START_RECOVERY_TIMER -> Unit // Owned by CallController.
        }
    }

    fun renderCallModel(model: CallModel) {
        if (model.phase in setOf(CallPhase.INCOMING, CallPhase.OUTGOING)) {
            model.attemptId?.let { mediaController.begin(it, newCall = true) }
        }
        when (model.phase) {
            CallPhase.OUTGOING -> setUiState(UiState.OutgoingCall(attemptId = model.attemptId!!))
            CallPhase.INCOMING -> setUiState(UiState.IncomingCall(attemptId = model.attemptId!!))
            CallPhase.SETUP -> setUiState(UiState.Connecting("Connecting with User…"))
            CallPhase.TERMINATING -> if (model.cleanupFailed) {
                showErrorState("Cleanup Failed", "Call resources could not be fully released.", "Retry cleanup", UiAction.RetryCleanup(model.attemptId))
            } else setUiState(UiState.Connecting("Ending call…"))
            CallPhase.IDLE -> if (model.outcome != null) setUiState(standbyState(
                isPeerOnline, model.outcome.title, model.outcome.message))
            CallPhase.ENDED -> setUiState(UiState.CallEnded(
                title = model.outcome?.title ?: "Call Ended", substatus = model.failureReason ?: model.outcome?.message ?: "The call has ended.",
                durationText = getFormattedCallDuration(), attemptId = model.attemptId))
            else -> Unit
        }
    }

    fun sendSignedInvitation(type: String, label: String, callId: String) {
        val kind = InvitationKind.entries.single { it.wireName == type && it.signatureLabel == label }
        val json = InvitationProtocol.message(kind, callId, System.currentTimeMillis(), identitySigner)
        signalingClient?.sendRelay(CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8)))
    }

    fun beginAcceptedCallHandshake() {
        if (!requireCallPermissions()) return
        check(!showPairingProblem()) { "C_PAIRING" }
        callStateMachine.transitionTo(CallState.HANDSHAKE)
        val pinnedKey = requireNotNull(storage.getPinnedPeerKey())
        setupSessionRouter(pinnedKey)
        recoveryCoordinator?.onPeerPresent()
    }

    fun handleIncomingCallRequest(json: JSONObject) = handleInvitation(json, InvitationKind.REQUEST)

    fun handleCallAccepted(json: JSONObject) = handleInvitation(json, InvitationKind.ACCEPT)

    fun handleCallDeclined(json: JSONObject) = handleInvitation(json, InvitationKind.DECLINE)

    fun handleCallCancelled(json: JSONObject) = handleInvitation(json, InvitationKind.CANCEL)

    fun handleInvitation(json: JSONObject, expected: InvitationKind) {
        val invitation = invitationProtocol.verify(json, System.currentTimeMillis()) ?: return
        if (invitation.kind != expected) return
        runOnUiThread {
            if (showPairingProblem()) return@runOnUiThread
            val event = when (invitation.kind) {
                InvitationKind.REQUEST -> {
                    if (!pairingManager.isPairedAndLocked() || signalingClient?.isAuthenticated != true ||
                        !requireCallPermissions()) return@runOnUiThread
                    if (callController.state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) beginCallOwners()
                    CallEvent.Incoming(invitation.callId, invitation.timestampMs)
                }
                InvitationKind.ACCEPT -> CallEvent.Accepted(invitation.callId)
                InvitationKind.DECLINE -> CallEvent.Declined(invitation.callId)
                InvitationKind.CANCEL -> CallEvent.Cancelled(invitation.callId)
            }
            callController.dispatch(event)
        }
    }

    // WebRtcEventListener implementation

    override fun onLocalDescriptionCreated(sdp: SessionDescription) {}

    override fun onLocalIceCandidateGathered(candidate: IceCandidate) {
        recordIceCandidate("LOCAL", candidate.sdp)
        sessionRouter?.sendIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
    }

    override fun onIceGatheringCompleted() {
        val generation = sessionRouter?.iceGeneration ?: 1
        com.directvc.log.DeviceLog.logIceCandidateSetComplete(
            "LOCAL", generation, iceCandidateCount(generation, "LOCAL")
        )
        sessionRouter?.sendEndOfCandidates()
    }

    fun recordIceCandidate(direction: String, sdp: String) {
        val generation = sessionRouter?.iceGeneration ?: 1
        val key = generation to direction
        val count = (iceCandidateCounts[key] ?: 0) + 1
        iceCandidateCounts[key] = count
        com.directvc.log.DeviceLog.logIceCandidate(direction, generation, IceDiagnostics.parseCandidate(sdp))
    }

    fun iceCandidateCount(generation: Int, direction: String): Int =
        iceCandidateCounts[generation to direction] ?: 0

    fun resetIceCandidateCounts() {
        iceCandidateCounts.clear()
    }

    override fun onDataChannel(dc: DataChannel) {
        dataChannelController.dataChannel = dc
    }

    override fun onCameraFacingChanged(isFrontCamera: Boolean) {
        activeCallAttemptId?.let { mediaController.cameraFacing(it, isFrontCamera) }
    }

    /** Another app took the camera (or it failed): show camera off and tell the other phone, as the camera button does. */
    override fun onCameraLost() {
        if (activeCallAttemptId != null && !isCameraOff) toggleCamera()
    }

    override fun onP2PMediaConnected() {
        runOnUiThread {
            refreshMediaPermissions()
            if (webRtcEngine?.isCipherVerified != true) return@runOnUiThread
            if (sessionRouter?.state != RouterState.ACTIVE) return@runOnUiThread
            if (callStateMachine.currentState !in setOf(
                    CallState.HANDSHAKE, CallState.CONNECTING, CallState.CONNECTED, CallState.RECONNECTING
                )) return@runOnUiThread
            // Keep the authenticated control socket for reliable hangup and recovery.
            // Media still travels exclusively over the direct WebRTC connection.
            if (callStateMachine.currentState == CallState.CONNECTED) return@runOnUiThread

            callStateMachine.transitionTo(CallState.CONNECTED)
            val id = activeCallAttemptId ?: return@runOnUiThread
            mediaController.focus(id, audioRouter.requestAudioFocus(id))
            mediaController.refreshEngine(id)
            audioRouter.routeAudioAutomatically()
            audioRouter.playConnectChime()
            networkMonitor.acquireWifiLock()
            networkMonitor.observeHandoverForDiagnostics()
            mediaWatchdog.start()
            thermalMonitor.start()

            // Start foreground call service
            val serviceIntent = Intent(this, CallService::class.java).apply {
                action = CallService.ACTION_START_CALL
                putExtra(CallService.EXTRA_CALL_ID, activeCallAttemptId)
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
            if (recoveryCoordinator != null && callController.state.phase == CallPhase.ACTIVE) {
                recoveryCoordinator?.triggerReconnect()
            }
        }
    }

    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) = onP2PMediaConnected()

    override fun onCipherNegotiationRejected(reason: String) {
        runOnUiThread {
            activeCallAttemptId?.let { callController.dispatch(CallEvent.Failed(it, CallOutcome.SECURITY_REJECTED, reason)) }
        }
    }

    // CodecErrorHandler implementation

    override fun onVideoEncoderFatalError(status: VideoCodecStatus) {
        runOnUiThread {
            mediaAction { activeCallAttemptId?.let(mediaController::videoUnavailable) }
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isVideo = false))
            }
        }
    }

    override fun onVideoDecoderFatalError(status: VideoCodecStatus) {
        runOnUiThread {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isVideo = false))
            }
        }
    }

    // DataChannelListener implementation

    override fun onEndCallReceived() {
        runOnUiThread {
            com.directvc.log.DeviceLog.logRecovery("REMOTE_CALL_ENDED")
            activeCallAttemptId?.let { callController.dispatch(CallEvent.End(it, notifyPeer = false)) }
        }
    }

    override fun onCameraStateChanged(isOn: Boolean) {
        peerCameraOn = isOn
        mediaWatchdog.updatePeerState(cameraOn = peerCameraOn, paused = peerAudioPaused, videoPaused = peerVideoPaused)
        runOnUiThread {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isRemoteCameraOff = !isOn))
            }
        }
    }

    override fun onRemoteMuteStateChanged(isMuted: Boolean) {
        isPeerMicMuted = isMuted
        runOnUiThread {
            val state = currentUiState as? UiState.InCall ?: return@runOnUiThread
            setUiState(state.copy(isRemoteMicMuted = isMuted))
        }
    }

    override fun onPausedStateChanged(isPaused: Boolean) {
        peerAudioPaused = isPaused
        mediaWatchdog.updatePeerState(cameraOn = peerCameraOn, paused = peerAudioPaused, videoPaused = peerVideoPaused)
        runOnUiThread {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isRemoteOnHold = isPaused))
            }
        }
    }

    override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {
        peerVideoPaused = isVideoPaused
        mediaWatchdog.updatePeerState(cameraOn = peerCameraOn, paused = peerAudioPaused, videoPaused = peerVideoPaused)
        runOnUiThread {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isRemoteVideoPaused = isVideoPaused))
            }
        }
    }

    override fun onReconnectRequested() {
        runOnUiThread {
            if (recoveryCoordinator != null && callController.state.phase == CallPhase.ACTIVE) {
                recoveryCoordinator?.handleIncomingReconnect()
            }
        }
    }

    override fun onEncryptedMessageReceived(encJson: JSONObject) {
        sessionRouter?.onRelayMessageReceived(encJson)
    }

    override fun onKeyframeRequested() {
        webRtcEngine?.requestKeyframe()
    }

    override fun onQualityPreferenceReceived(mode: VideoQualityMode) {
        runOnUiThread {
            callVideoQuality?.setRemoteMode(mode)
            applyCameraQuality()
        }
    }

    override fun onDataChannelOpen() {
        dataChannelController.sendQualityPreference(storage.getVideoQualityMode())
        dataChannelController.sendMuteState(isMicMuted)
        dataChannelController.sendCameraState(mediaController.state.sharing || !isCameraOff)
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

    override fun onBandwidthLowPauseVideo() = updateBandwidth(true)

    override fun onBandwidthRecoveredResumeVideo() = updateBandwidth(false)

    fun updateBandwidth(paused: Boolean) {
        val token = engineCallbackToken ?: return
        callCallbacks.post(token) {
            mediaController.bandwidth(token.attempt.id, paused)
            sendEffectiveVideoState()
        }
    }

    override fun onAudioFocusLost(attemptId: String) {
        mediaAction(attemptId) { mediaController.focus(attemptId, false) }
        if (activeCallAttemptId == attemptId) {
            dataChannelController.sendPausedState(true)
            sendEffectiveVideoState()
        }
    }

    override fun onAudioFocusGained(attemptId: String) {
        mediaAction(attemptId) { mediaController.focus(attemptId, true) }
        if (activeCallAttemptId == attemptId) {
            dataChannelController.sendPausedState(false)
            sendEffectiveVideoState()
        }
    }

    override fun onAudioRouteChanged(attemptId: String, actual: UiState.AudioDevice?, available: Set<UiState.AudioDevice>, failed: Boolean) {
        mediaController.route(attemptId, actual, available, failed)
    }

    fun sendEffectiveVideoState() {
        val media = mediaController.state
        val enabled = if (media.shareInProgress) media.screenEnabled else media.cameraEnabled
        dataChannelController.sendVideoPausedState(!enabled)
    }

    fun toggleMic() {
        mediaAction { activeCallAttemptId?.let { mediaController.mute(it, !isMicMuted) } }
        dataChannelController.sendMuteState(isMicMuted)
    }

    fun toggleCamera() {
        mediaAction { activeCallAttemptId?.let { mediaController.camera(it, !isCameraOff) } }
        dataChannelController.sendCameraState(mediaController.state.sharing || !isCameraOff)
        sendEffectiveVideoState()
    }

    fun switchCamera() { webRtcEngine?.switchCamera() }

    fun updateSharingService(request: ShareRequest, active: Boolean) {
        startService(Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_UPDATE_SHARING
            putExtra(CallService.EXTRA_CALL_ID, request.attemptId)
            putExtra(CallService.EXTRA_REQUEST_ID, request.requestId)
            putExtra(CallService.EXTRA_SHARING_ACTIVE, active)
        })
    }

    fun startScreenSharing(request: ShareRequest, permissionData: Intent, targetW: Int, targetH: Int) {
        if (!mediaController.consent(request, true)) return
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    if (mediaController.state.share == request) mediaAction(request.attemptId) {
                        mediaController.projectionStopped(request)
                        sendEffectiveVideoState()
                    }
                }
            }
        }
        sharingRequests.register(request) { ready ->
            mediaAction(request.attemptId) {
                mediaController.serviceResult(request, ready) { engine -> engine.startScreenShare(permissionData, targetW, targetH, callback) }
                sendEffectiveVideoState()
            }
        }
        try { updateSharingService(request, true) }
        catch (e: Exception) {
            mediaController.serviceResult(request, false) {}
            sendEffectiveVideoState()
        }
    }

    fun stopScreenSharing() {
        mediaAction { activeCallAttemptId?.let { mediaController.stopShare(it) } }
        sendEffectiveVideoState()
    }

    fun sendSignedCallCancellation(callId: String) {
        sendSignedInvitation("call_cancelled", "DirectVC-invite-cancel-v1", callId)
    }

    fun terminateCallLocally(expectedId: String? = callController.state.attemptId, rejoining: Boolean = false) {
        if (pendingCallCleanup == null && expectedId != resourceAttemptId) {
            expectedId?.let(mediaController::end)
            return
        }
        if (pendingCallCleanup == null) {
            val id = resourceAttemptId ?: return
            val router = sessionRouter
            val coordinator = recoveryCoordinator
            val engine = webRtcEngine
            val connection = signalingClient
            callCallbacks.invalidate()
            engineCallbackToken = null
            stopStatsLogging()
            CallDiagnosticsCollector.clearSnapshot()
            resourceAttemptId = null
            callVideoQuality = null
            sessionRouter = null
            recoveryCoordinator = null
            webRtcEngine = null

            pendingCallCleanup = CallCleanup(id, listOf(
                { router?.reset() },
                // Signaling is shared across attempts, so rejoin can send acceptance immediately.
                { coordinator?.stop(keepConnection = true) },
                { if (!foreground && !rejoining) connection?.disconnect() },
                { mediaController.end(id) },
                { thermalMonitor.stop() },
                { mediaWatchdog.stop(); mediaWatchdog.reset() },
                { networkMonitor.releaseAll() },
                { audioRouter.abandonAudioFocus() },
                { dataChannelController.close() },
                { engine?.close() },
                { if (!rejoining) startService(Intent(this, CallService::class.java).apply { action = CallService.ACTION_STOP_CALL; putExtra(CallService.EXTRA_CALL_ID, id) }) }
            ))
        }
        pendingCallCleanup?.run()
        pendingCallCleanup = null
        networkHealthEvaluator.reset()
        if (!rejoining) {
            stopCallTimer()
            callStateMachine.transitionTo(CallState.CALL_ENDED)
        }
    }

    fun startStatsLogging() {
        stopStatsLogging()
        val generation = statsGeneration
        mediaWatchdog.reset()
        networkHealthEvaluator.reset()
        CallDiagnosticsCollector.clearSnapshot()
        statsHandler.post { CallDiagnosticsCollector.resetCounters() }

        val runnable = object : Runnable {
            @Volatile private var requestedSample = 0
            private var completedSample = 0 // UI thread
            private var lastHandoverPath: IceDiagnostics.HandoverPath? = null
            private var lastParsedSample = 0 // Stats thread
            private var lastParsedEngine: CallCallbackScope.Engine? = null

            override fun run() {
                if (statsSummaryRunnable !== this || callStateMachine.currentState != CallState.CONNECTED) return
                val sample = ++requestedSample
                val previousAccepted = completedSample
                val sampleTime = android.os.SystemClock.elapsedRealtime()
                val cameraGeneration = cameraStatsGeneration
                val media = mediaController.state
                val cameraAtRequest = media.cameraEnabled && !media.shareInProgress
                val thermal = thermalMonitor.lastStatus

                if (BuildConfig.DEBUG) {
                    callVideoQuality?.let { quality ->
                        val controls = CameraQualityTestControls.read(filesDir)
                        if (controls != quality.testControls) {
                            quality.setTestControls(controls)
                            applyCameraQuality()
                        }
                    }
                }

                val token = engineCallbackToken
                if (token != null) webRtcEngine?.pollStatsReport { report ->
                    statsHandler.post worker@{
                        if (generation != statsGeneration || token !== engineCallbackToken ||
                            sample != requestedSample || sample <= lastParsedSample) return@worker

                        // A report can finish parsing just as its request expires. Its counters
                        // cannot become the baseline for the next sample unless the UI accepted it.
                        if (lastParsedEngine !== token || lastParsedSample != previousAccepted) {
                            CallDiagnosticsCollector.resetCounters()
                        }
                        val cameraCurrent = cameraAtRequest && cameraGeneration == cameraStatsGeneration
                        if (sample - previousAccepted > 1 || !cameraCurrent) CallDiagnosticsCollector.resetQpBaseline()
                        val snapshot = CallDiagnosticsCollector.parse(report, thermal, sampleTime)
                        if (!cameraCurrent) CallDiagnosticsCollector.resetQpBaseline()
                        lastParsedEngine = token
                        lastParsedSample = sample
                        val path = if (BuildConfig.DEBUG) IceDiagnostics.handoverPath(report) else null

                        callCallbacks.post(token) ui@{
                            if (statsSummaryRunnable !== this || sample != requestedSample || sample <= completedSample) return@ui
                            if (sample - completedSample > 1) callVideoQuality?.pause()
                            completedSample = sample
                            CallDiagnosticsCollector.applySample(snapshot, mediaWatchdog, sample)
                            if (statsSummaryRunnable !== this || token !== engineCallbackToken) return@ui
                            advisory.set(networkHealthEvaluator.update(snapshot.bweKbps, snapshot.rttMs, snapshot.videoLossPct, snapshot.videoJitterMs))
                            val cameraActive = cameraCurrent && cameraGeneration == cameraStatsGeneration
                            callVideoQuality?.sample(snapshot.availableOutgoingKbps, cameraActive, sampleTime)
                            applyCameraQuality()
                            if (path != null) {
                                com.directvc.log.DeviceLog.logCallQuality(CallDiagnosticsCollector.latestSnapshot)
                                if (path != lastHandoverPath) com.directvc.log.DeviceLog.logHandoverPath(path)
                                lastHandoverPath = path
                            }
                        }
                    }
                }
                networkMonitor.checkCurrentWifiSignal()
                if (statsSummaryRunnable === this) mainHandler.postDelayed(this, 1_000L)
            }
        }
        statsSummaryRunnable = runnable
        mainHandler.postDelayed(runnable, 1_000L)
    }

    fun stopStatsLogging() {
        statsGeneration++
        statsSummaryRunnable?.let { mainHandler.removeCallbacks(it) }
        statsSummaryRunnable = null
        callVideoQuality?.pause()
    }

    override fun onThermalLimitChanged(limited: Boolean) {
        runOnUiThread {
            callVideoQuality?.setThermalLimited(limited)
            applyCameraQuality()
        }
    }

    fun setLocalVideoQualityMode(mode: VideoQualityMode) {
        storage.setVideoQualityMode(mode)
        callVideoQuality?.setLocalMode(mode)
        applyCameraQuality()
        dataChannelController.sendQualityPreference(mode)
    }

    private fun applyCameraQuality(engine: IWebRtcEngine? = webRtcEngine) {
        val quality = callVideoQuality ?: return
        val controls = quality.testControls
        engine?.setCameraOutput(quality.effectiveMode, quality.outputRung, quality.thermalLimited, controls.capKbps)
        val decision = quality.decision
        val reason = when {
            controls.forcedRung != null -> "debug"
            decision.reason == QualityReason.NETWORK -> "net"
            else -> decision.reason.name.lowercase(java.util.Locale.ROOT)
        }
        CallDiagnosticsCollector.publishCameraQuality(CallDiagnosticsCollector.CameraQuality(
            quality.effectiveMode, quality.outputRung, reason, decision.climbWaitSeconds, controls.capKbps
        ))
    }
}
