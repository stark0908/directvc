package com.directvc.app

import com.directvc.call.*
import com.directvc.common.Observable
import com.directvc.common.SecurityException
import com.directvc.common.currentTimeMillis
import com.directvc.common.typeName
import com.directvc.crypto.*
import com.directvc.json.JSONObject
import com.directvc.log.*
import com.directvc.log.DeviceLog
import com.directvc.media.*
import com.directvc.net.ConnectionController
import com.directvc.net.ConnectionModel
import com.directvc.net.PeerPresence
import com.directvc.net.ServerAddress
import com.directvc.net.SignalingListener
import com.directvc.pairing.*
import com.directvc.session.*
import com.directvc.ui.*
import kotlin.concurrent.Volatile

/** What the screen must do that the shared logic cannot. */
enum class UiRequest { PERMISSIONS, RESET, SETTINGS, BATTERY, CLOSE }

/**
 * Owns the app's parts and passes events between them. It never touches the screen or the device
 * itself: windows observe its state, and the device is reached through [AppPlatform].
 */
open class AppCoordinator(private val platform: AppPlatform) : CallStateListener, SignalingListener, CallEngineEvents,
    DataChannelListener, MediaWatchdogListener, AudioFocusListener, ThermalListener {
    val screen = Observable<UiState>(UiState.ConnectingToServer(0, ""))
    val uiRequest = Observable<UiRequest?>(null)
    val debugStatus = Observable("")
    val presence = Observable(false to PeerPresence.OFFLINE)
    val advisory = Observable(NetworkAdvisoryState.GREEN)
    val foregroundUi = ForegroundLifetime(::setForeground)
    var foreground = false
        private set
    val storage: AppStorage = platform.storage
    val identitySigner: IdentitySigner = platform.identitySigner
    /** Timers of this class itself: approval check, call clock and statistics. */
    private val timers = platform.newScheduler()
    val pairingManager = PairingManager(identitySigner, storage)
    val pairingConnectionController = PairingConnectionController(pairingManager, storage)
    val pairingController = PairingController(pairingManager, { address, listener ->
        platform.newSignalingClient(address, "pair", listener)
    }, platform.debug)
    val appPresenter = AppPresenter()
    val callStateMachine = CallStateMachine(this, ownsTimeouts = false)
    private val idleCall by lazy { CallController(platform.newScheduler()) {} }
    private val idleMedia = MediaController()
    private val callOwners = CallOwnerStore(::createCallOwners)
    private fun createCallOwners(): CallOwners {
        lateinit var call: CallController
        call = CallController(platform.newScheduler(), platform::elapsedMs) { effect ->
            if (callOwners.current?.call === call) executeCallEffect(effect)
        }
        val media = MediaController(shareStopped = { request ->
            sharingRequests.cancel(request)
            platform.callService.sharing(request, false)
        }, permissionRemoved = { id -> call.dispatch(CallEvent.Failed(id, CallOutcome.PERMISSION_REMOVED)) })
        return CallOwners(call, media)
    }
    val callController: CallController get() = callOwners.current?.call ?: idleCall
    val mediaController: MediaController get() = callOwners.current?.media ?: idleMedia
    val mediaChanges = Observable(MediaModel())

    fun beginCallOwners() {
        val owners = callOwners.begin()
        val callSubscription = owners.call.observe(::renderCallModel)
        val mediaSubscription = owners.media.changes.observe { model ->
            val previous = mediaChanges.value
            if (previous.attemptId != model.attemptId || previous.cameraEnabled != model.cameraEnabled ||
                previous.shareInProgress != model.shareInProgress) {
                cameraStatsGeneration++
                callVideoQuality?.pause()
                if (statsRun != null) platform.runOnStatsThread { CallDiagnosticsCollector.resetQpBaseline() }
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
    val callCallbacks = CallCallbackScope({ platform.runOnMain(it) }, isAttemptActive = { id ->
        callController.state.attemptId == id && callController.state.phase in setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)
    }, failed = { id, error ->
        DeviceLog.logError("CallCallback", error.typeName)
        callController.dispatch(CallEvent.Failed(id))
    })
    val sharingRequests = ShareServiceRequests()
    val mediaWatchdog = MediaWatchdog(this, bandwidthVideoPauseEnabled = false)
    val dataChannelController = DataChannelController(this, platform::postToMain) { activeCallAttemptId }
    val networkHealthEvaluator = NetworkHealthEvaluator()
    var signalingClient: ConnectionController? = null
    /** The running call's engine. */
    var callEngine: CallEngine? = null
        set(value) {
            field = value
            platform.showVideoOf(value)
        }
    var sessionRouter: SessionRouter? = null
    private var recoveryCoordinator: RecoveryCoordinator? = null
    @Volatile var engineCallbackToken: CallCallbackScope.Engine? = null
    private var resourceAttemptId: String? = null
    private var pendingCallCleanup: CallCleanup? = null
    private val invitationProtocol = InvitationProtocol({ identitySigner.publicKeyDer }, storage::getCallAttempt)
    private val iceCandidateCounts = mutableMapOf<Pair<Int, String>, Int>()
    private var callVideoQuality: CallVideoQuality? = null
    @Volatile private var cameraStatsGeneration = 0L
    private var statsRun: StatsRun? = null
    /** Changes on every stats start/stop, so readings from an earlier run are dropped. */
    @Volatile private var statsGeneration = 0
    private val approvalCheck = Any()
    private val callClock = Any()
    private val statsTimer = Any()
    private val recoveryTimer = Any()
    private val showsPhones: Boolean get() = currentUiState.let { it is UiState.Standby || it is UiState.PhoneList }
    /** The phone whose idle screen is shown, or null on the list. Never used to route a running call. */
    private val viewedPeer: PeerRecord? get() = navigation.viewed
    val navigation = PhoneNavigation { pairingManager.book() }
    private val idleScreens = IdleScreens(pairingManager, pairingConnectionController, navigation, appPresenter, storage,
        { connection }, { callController.state })
    /** The phone of the running call, or null. */
    private val callPeer: PeerKey? get() = callController.state.takeIf { it.isLive }?.peer
    private val connection: ConnectionModel get() = signalingClient?.state ?: ConnectionModel()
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
        pairingController.observe { model ->
            when (model.phase) {
                PairingPhase.APPROVAL -> {
                    idleScreens.openPaired()
                    setUiState(idleState())
                    startCallFlow()
                }
                PairingPhase.IDLE -> if (currentUiState is UiState.Pairing) setUiState(idleState())
                else -> {
                    setUiState(model.screen())
                    // A pairing that ended here must not keep the other phones waiting.
                    if (!model.running && pairingConnectionController.hasApprovedPhone()) signalingClient?.connect()
                }
            }
        }
    }
    fun requestUi(request: UiRequest) { uiRequest.set(request) }
    fun consumeUiRequest(request: UiRequest): Boolean {
        if (uiRequest.value != request) return false
        uiRequest.set(null)
        return true
    }
    fun setUiState(state: UiState) {
        screen.set(if (state is UiState.InCall) mediaController.state.applyTo(state) else state)
    }
    private fun updatePresenceDots(serverConnected: Boolean) {
        val seen = connection.presence(callPeer ?: viewedPeer?.key)
        // The server also calls the other side busy when it is busy with this call. While we ring them it may be another one.
        val withUs = seen == PeerPresence.BUSY && callPeer != null &&
            callController.state.isLive && callController.state.phase != CallPhase.OUTGOING
        presence.set(serverConnected to if (withUs) PeerPresence.READY else seen)
    }
    fun onCallServiceStopped(expectedId: String?) {
        if (expectedId != null && activeCallAttemptId == expectedId && callController.state.phase in
            setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)) {
            callController.dispatch(CallEvent.Failed(expectedId))
        }
    }

    /** Looks at the permissions every second while a call runs: Android can take them away at any time. */
    fun startCallTimer() {
        timers.postDelayed(1000L, callClock) {
            startCallTimer()
            refreshMediaPermissions()
        }
    }
    fun stopCallTimer() = timers.cancel(callClock)
    fun setForeground(visible: Boolean, replacing: Boolean = false) {
        foreground = visible
        if (visible) {
            refreshMediaPermissions()
            if (pairingManager.isPairedAndLocked() && !pairingController.state.running) signalingClient?.connect()
        } else if (!replacing && callController.state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
            pairingController.cancel()
            signalingClient?.disconnect()
            cancelApprovalCheck()
        }
    }

    fun scheduleApprovalCheck() = timers.postDelayed(4000L, approvalCheck) {
        if (signalingClient?.mode == "call" && pairingConnectionController.hasWaitingPhone()) signalingClient?.connect()
    }

    fun cancelApprovalCheck() = timers.cancel(approvalCheck)

    fun getFormattedCallDuration(): String {
        val total = callController.durationMs() / 1000
        return "${(total / 60).toString().padStart(2, '0')}:${(total % 60).toString().padStart(2, '0')}"
    }

    /** The screen while no call is running, worked out from current facts each time. */
    fun idleState(title: String = "User is Online", message: String = "Ready for a new direct call."): UiState =
        idleScreens.current(title, message)

    /** Only idle and connecting screens follow the server; a call, an error or a pairing step stays. */
    private fun showIdle() { if (!idleScreens.mustStay(currentUiState)) setUiState(idleState()) }

    private fun refreshIdleScreen() {
        if (!callController.state.isLive && (idleScreens.isIdle(currentUiState) ||
                currentUiState is UiState.ConnectingToServer || currentUiState is UiState.Connecting)) {
            val next = idleState()
            // A list that changes nothing here must not wipe how the last call ended.
            val shown = currentUiState as? UiState.Standby
            if (shown == null || shown.presence != (next as? UiState.Standby)?.presence) setUiState(next)
        }
    }

    fun mediaAction(id: String? = activeCallAttemptId, action: () -> Unit) {
        if (id == null) return
        try { action() } catch (e: Exception) {
            DeviceLog.logError("MediaAction", e.typeName)
            callController.dispatch(CallEvent.Failed(id))
        }
    }

    fun refreshMediaPermissions() {
        mediaController.state.attemptId?.let { id -> mediaAction(id) { mediaController.permissions(id, platform.hasCapturePermissions()) } }
    }

    fun requireCallPermissions(): Boolean {
        val granted = platform.hasCallPermissions()
        if (!granted) {
            refreshMediaPermissions()
            requestUi(UiRequest.PERMISSIONS)
        }
        return granted
    }

    fun onPermissionsReady() {
        if (showPairingProblem()) return
        if (pairingController.state.running) return setUiState(pairingController.state.screen())
        if (!pairingManager.isPairedAndLocked()) return showPairingUi()

        val awaitingApproval = pairingConnectionController.pendingApproval()
        if (awaitingApproval != null) {
            setUiState(awaitingApproval)
            if (signalingClient == null) startCallFlow() else signalingClient?.connect()
            scheduleApprovalCheck()
            return
        }

        if (callController.state.phase != CallPhase.IDLE) return
        if (signalingClient != null) {
            if (currentUiState is UiState.PermissionRequired) setUiState(idleState())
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
            DeviceLog.logError("IdentityKey", t.typeName)
            showErrorState("Something went wrong", "The app couldn’t open its security key. Try again.", "Try again", UiAction.RetryIdentity)
            return false
        }

        if (!hasKey) {
            if (hasPinnedPeer) {
                storage.clearPinnedPeer()
                showErrorState(
                    "Pairing needs to be done again",
                    "This phone lost its security key, so everyone was removed. Pair again to make calls.",
                    "Pair again",
                    UiAction.ShowPairing
                )
                return false
            } else {
                try {
                    identitySigner.createKeyIfNeeded()
                } catch (se: SecurityException) {
                    DeviceLog.logError("IdentityKey", "SoftwareKeyRejected")
                    showErrorState("This phone can’t be used", "It can’t keep keys safely enough for private calls.", "Close", UiAction.Close)
                    return false
                } catch (t: Throwable) {
                    DeviceLog.logError("IdentityKey", t.typeName)
                    showErrorState("Something went wrong", "The app couldn’t make its security key. Try again.", "Try again", UiAction.RetryIdentity)
                    return false
                }
            }
        }
        return true
    }

    fun startPairingFlow() {
        if (!requireCallPermissions()) return
        if (showPairingProblem()) return
        if (callController.state.isLive) return
        val waiting = pairingManager.book()?.peers.orEmpty().filter { !it.approved }
        if (waiting.isNotEmpty() && pairingConnectionController.pendingApproval() == null) {
            navigation.open(waiting.first().key) // finish or remove that one first
            setUiState(idleState())
            return
        }
        cancelApprovalCheck()
        requestUi(UiRequest.BATTERY)
        if (!ensureIdentityKeyOrHandleMissing()) return

        if (waiting.isNotEmpty() && !pairingManager.resetPairing()) {
            showPairingProblem()
            return
        }

        val serverUrl = storage.getServerUrl()
        if (!ServerAddress.isValid(serverUrl)) {
            requestUi(UiRequest.SETTINGS)
            return
        }

        leaveEndedCall()
        signalingClient?.disconnect() // other phones see this one as offline until pairing is over
        pairingController.start(CryptoUtils.randomId(), serverUrl)
    }

    /** Back to the saved phones, or to the setup screen when none is approved. */
    fun leavePairing() {
        cancelApprovalCheck()
        pairingController.cancel()
        if (showPairingProblem()) return
        signalingClient?.disconnect()
        if (pairingConnectionController.hasApprovedPhone()) startCallFlow()
        else setUiState(UiState.Pairing.EnterAddress)
    }

    /** Back from one phone's screen. False when there is no list to go back to. */
    val canGoBack: Boolean get() = !callController.state.isLive && idleScreens.canGoBack(currentUiState)

    fun backToPhoneList(): Boolean = (!callController.state.isLive && idleScreens.back(currentUiState))
        .also { if (it) setUiState(idleState()) }

    private fun leaveEndedCall() {
        val ended = callController.state.takeIf { it.phase == CallPhase.ENDED } ?: return
        ended.attemptId?.let { callController.dispatch(CallEvent.Dismiss(it)) }
        releaseCallOwners()
    }

    private fun dropRemovedPhones() = connection.peers?.let { list ->
        pairingConnectionController.takeRemovedPhones(list.states.keys).forEach { signalingClient?.sendUnpair(it) }
    }

    fun removePhone(key: PeerKey) {
        if (callController.state.isLive) return
        if (!pairingConnectionController.removePhone(key) && showPairingProblem()) return
        appPresenter.dismissOutcome(key)
        dropRemovedPhones()
        if (!pairingConnectionController.hasWaitingPhone()) cancelApprovalCheck()
        leaveEndedCall()
        setUiState(idleState())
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
            is PairingWrite.Save -> {
                idleScreens.openPaired()
                setUiState(idleState())
                onPermissionsReady()
            }
            null -> showPairingProblem()
        }
    }

    fun finishIdentityReset() {
        cancelApprovalCheck()
        pairingController.cancel()
        signalingClient?.disconnect()
        platform.clearLogs()
        if (!ensureIdentityKeyOrHandleMissing()) return
        showPairingUi()
        DeviceLog.logStateChange("IDENTITY", "RESET", "Local identity and pairing reset. Peer must also reset.")
    }

    fun startCallFlow() {
        if (!requireCallPermissions()) return
        if (showPairingProblem()) return
        closeCallEngine()
        recoveryCoordinator?.pendingRecoveryPayloads?.clear()
        if (!ensureIdentityKeyOrHandleMissing()) return
        val serverUrl = storage.getServerUrl()
        if (!ServerAddress.isValid(serverUrl)) {
            showPairingUi()
            showErrorState(
                "Check the server address",
                "It should start with wss:// and can be changed in Settings.",
                "Back",
                UiAction.ShowPairing
            )
            return
        }
        if (!pairingManager.isPairedAndLocked()) {
            showPairingUi()
            return
        }

        if (pairingController.state.running) pairingController.cancel()
        if (currentUiState !is UiState.Pairing.AwaitingApproval && currentUiState !is UiState.NamePhone) {
            setUiState(UiState.Connecting("Connecting to server…"))
        }
        callStateMachine.transitionTo(CallState.WAITING_FOR_SERVER)

        signalingClient?.disconnect()
        if (signalingClient == null) signalingClient = ConnectionController({ listener ->
            platform.newSignalingClient(storage.getServerUrl(), "call", listener)
        }, this)
        signalingClient?.connect()
    }

    fun setupSessionRouter(peer: PeerKey) {
        sessionRouter?.reset()
        resetIceCandidateCounts()
        val attempt = callCallbacks.begin(requireNotNull(activeCallAttemptId))
        if (resourceAttemptId != attempt.id || callVideoQuality == null) {
            callVideoQuality = CallVideoQuality(storage.getVideoQualityMode(), platform::elapsedMs)
        }
        resourceAttemptId = attempt.id
        mediaController.begin(attempt.id, newCall = false)
        lateinit var coordinator: RecoveryCoordinator

        fun createEngine(isOfferer: Boolean): CallEngine {
            val token = callCallbacks.newEngine(attempt)
            engineCallbackToken = token
            val engine = platform.newEngine(ScopedEngineEvents(callCallbacks, token, this))
            callEngine = engine
            mediaController.attachEngine(attempt.id, engine)
            applyCameraQuality(engine)
            val startingBitrate = callVideoQuality?.takeStartHint(platform.network::getRecommendedStartingBitrateBps)
            engine.createPeerConnection(isOfferer, startingBitrate)
            dataChannelController.channel = engine.dataPipe
            return engine
        }

        val router = SessionRouter(
            scheduler = platform.newScheduler(),
            localSigner = identitySigner,
            pinnedPeerPublicKey = peer.bytes(),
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
                    val engine = callEngine ?: createEngine(true)
                    val token = requireNotNull(engineCallbackToken)
                    engine.createOffer(isIceRestart, scopedResult(token) { offer ->
                        engine.setLocalDescription(DescriptionType.OFFER, offer, scopedResult(token) { onOfferReady(offer) })
                    })
                }

                override fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (String) -> Unit) = callCallbacks.post(attempt) {
                    val engine = callEngine ?: createEngine(false)
                    val token = requireNotNull(engineCallbackToken)
                    val sanitized = AudioConfig.enforceAudioSdp(sdp)
                    engine.setRemoteDescription(DescriptionType.OFFER, sanitized, scopedResult(token) {
                        engine.createAnswer(scopedResult(token) { answer ->
                            engine.setLocalDescription(DescriptionType.ANSWER, answer, scopedResult(token) { onAnswerReady(answer) })
                        })
                    })
                }

                override fun onAnswerReceived(sdp: String, gen: Int) = callCallbacks.post(attempt) {
                    val token = engineCallbackToken ?: return@post
                    val sanitized = AudioConfig.enforceAudioSdp(sdp)
                    callEngine?.setRemoteDescription(DescriptionType.ANSWER, sanitized, scopedResult(token) {})
                }

                override fun onIceCandidateReceived(mid: String, mline: Int, cand: String) = callCallbacks.post(attempt) {
                    recordIceCandidate("REMOTE", cand)
                    callEngine?.addRemoteIceCandidate(mid, mline, cand)
                }

                override fun onEndOfCandidates() = callCallbacks.post(attempt) {
                    val generation = sessionRouter?.iceGeneration ?: 1
                    DeviceLog.logIceCandidateSetComplete("REMOTE", generation, iceCandidateCount(generation, "REMOTE"))
                }

                override fun onSessionActivated(isOfferer: Boolean) = callCallbacks.post(attempt) {
                    if (callController.state.phase == CallPhase.SETUP) {
                        callController.dispatch(CallEvent.Connecting(attempt.id))
                        callStateMachine.transitionTo(CallState.CONNECTING)
                        // Cipher verification can finish before the SDP completion callback.
                        if (callEngine?.isCipherVerified == true) onP2PMediaConnected()
                    }
                }

                override fun onSessionReplaced(isOfferer: Boolean) = callCallbacks.post(attempt) { closeCallEngine() }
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
                relayTo(peer, correlated) // captured: messages never follow the viewed phone
            },
            isDaemonAuthenticated = { signalingClient?.isAuthenticated == true },
            connectDaemon = { signalingClient?.connect() },
            disconnectDaemon = { signalingClient?.disconnect() },
            createEngine = { createEngine(it) },
            closeEngine = { if (resourceAttemptId == attempt.id) closeCallEngine() }
        )
        recoveryCoordinator = coordinator
    }

    private fun scopedResult(token: CallCallbackScope.Engine, done: (String) -> Unit) = DescriptionResult(
        done = { sdp -> callCallbacks.post(token) { done(sdp) } },
        failed = { callCallbacks.post(token) { callController.dispatch(CallEvent.Failed(token.attempt.id, CallOutcome.HANDSHAKE_FAILED)) } }
    )

    fun closeCallEngine() {
        callCallbacks.invalidateEngine()
        engineCallbackToken = null

        val engine = callEngine
        activeCallAttemptId?.let { mediaController.attachEngine(it, null) }
        callEngine = null
        engine?.close()
        dataChannelController.close()
        callVideoQuality?.pause()
        CallDiagnosticsCollector.clearSnapshot()
        if (statsRun != null) platform.runOnStatsThread { CallDiagnosticsCollector.resetCounters() }
    }

    // CallStateListener implementation

    override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
        val expectedId = activeCallAttemptId
        platform.runOnMain {
            if (expectedId != activeCallAttemptId) return@runOnMain
            activeCallAttemptId?.let { id ->
                when (newState) {
                    CallState.CONNECTED -> callController.dispatch(CallEvent.PhaseChanged(id, CallPhase.ACTIVE, platform.elapsedMs()))
                    CallState.RECONNECTING -> callController.dispatch(CallEvent.PhaseChanged(id, CallPhase.RECOVERING, platform.elapsedMs()))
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
                    if (currentUiState !is UiState.Pairing.AwaitingApproval && currentUiState !is UiState.NamePhone) {
                        setUiState(pairingConnectionController.pendingApproval() ?: UiState.ConnectingToServer(0, storage.getServerUrl()))
                    }
                }
                CallState.WAITING_FOR_PEER -> {
                    if (currentUiState !is UiState.OutgoingCall && currentUiState !is UiState.IncomingCall) showIdle()
                }
                CallState.HANDSHAKE -> {
                    setUiState(UiState.Connecting("Authenticating with User…"))
                }
                CallState.CONNECTING -> {
                    setUiState(UiState.Connecting("Establishing direct peer-to-peer path…"))
                }
                CallState.CONNECTED -> {
                    setUiState(peerMedia.applyTo(UiState.InCall(
                        isVideo = callEngine?.isVideoSupported != false,
                        isMicMuted = isMicMuted,
                        isCameraOff = isCameraOff,
                        isScreenSharing = isScreenSharing,
                        isRemoteCameraOff = !peerCameraOn,
                        isRemoteMicMuted = isPeerMicMuted,
                        audioDevice = platform.audio.currentRoute
                    )))
                }
                CallState.RECONNECTING -> {
                    mediaWatchdog.rearmAudioGrace()
                    RecoveryCheck().next()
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
        updatePresenceDots(serverConnected = true)
        if (showsPhones) setUiState(idleState())
    }

    override fun onServerUnreachable(error: String) {
        if (showPairingProblem()) return
        updatePresenceDots(serverConnected = false)
        if (showsPhones) return setUiState(idleState())
        if (pairingConnectionController.pendingApproval() != null) return scheduleApprovalCheck()
        if (currentUiState is UiState.Pairing || currentUiState is UiState.NamePhone) return
        // A ringing call keeps its buttons: the connection may be back in a moment.
        if (callController.state.phase in setOf(CallPhase.OUTGOING, CallPhase.INCOMING, CallPhase.ENDED, CallPhase.TERMINATING)) return
        if (recoveryCoordinator?.onServerUnreachable(error) != false) {
            setUiState(UiState.ConnectingToServer(retryCount = 10, serverUrl = storage.getServerUrl()))
        }
    }

    override fun onInvalidServerAddress(error: String) {
        platform.runOnMain {
            showErrorState(
                "Check the server address",
                error,
                "Back",
                UiAction.ShowPairing
            )
        }
    }

    override fun onAuthOk() {
        updatePresenceDots(serverConnected = true)
        platform.runOnMain {
            cancelApprovalCheck()
            val pairingState = pairingConnectionController.onAuthenticated(signalingClient?.mode ?: return@runOnMain)
            if (showPairingProblem()) return@runOnMain
            if (pairingState != null) {
                setUiState(pairingState)
                return@runOnMain
            }
            recoveryCoordinator?.flushPendingRecoveryPayloadsIfReady()
            if (callStateMachine.currentState in setOf(CallState.WAITING_FOR_SERVER, CallState.WAITING_FOR_PEER)) {
                callStateMachine.transitionTo(CallState.WAITING_FOR_PEER)
                if (callController.state.phase == CallPhase.IDLE) showIdle()
            }
        }
    }

    override fun onPeers(rev: Long, peers: Map<PeerKey, PeerPresence>) {
        platform.runOnMain {
            val waiting = pairingManager.book()?.peers?.firstOrNull { !it.approved }?.key
            pairingConnectionController.onPeersListed(peers.keys)
            // Also when saving the approval fails: a retry brings the next idle screen, which asks.
            if (waiting != null && waiting in peers) idleScreens.onApproved(waiting)
            if (showPairingProblem()) return@runOnMain
            updatePresenceDots(serverConnected = true)
            idleScreens.onPeers()
            dropRemovedPhones()
            val approved = waiting?.takeIf { pairingManager.book()?.find(it)?.approved == true }
            if (approved != null) platform.showNotice("Pairing approved")
            if (callPeer?.let { it in connection.peers?.left.orEmpty() } == true) onCallPeerLeft()
            refreshIdleScreen()
        }
    }

    /** The phone in this call left the server. A connected call no longer needs it there. */
    private fun onCallPeerLeft() {
        val id = activeCallAttemptId ?: return
        when (callController.state.phase) {
            CallPhase.OUTGOING, CallPhase.INCOMING -> callController.dispatch(CallEvent.PeerUnavailable(id))
            // It may leave signaling once the direct path is being established.
            CallPhase.SETUP -> if (callStateMachine.currentState != CallState.CONNECTING ||
                callEngine?.isIceConnectingOrConnected() != true) {
                callController.dispatch(CallEvent.Failed(id, CallOutcome.OFFLINE))
            }
            else -> Unit
        }
    }

    override fun onConnectionReplaced() {
        platform.runOnMain {
            showErrorState(
                "You were disconnected",
                "Reconnect to make and receive calls.",
                "Reconnect",
                UiAction.Reconnect
            )
        }
    }

    override fun onAuthFailed(code: Int, reason: String) {
        platform.runOnMain {
            if (code == 4409) {
                onConnectionReplaced()
                return@runOnMain
            }
            if (code == 4404) {
                showErrorState("The server is full", "Too many connections are open right now. Try again in a minute.", "Try again", UiAction.RetryConnection)
                return@runOnMain
            }
            if (code == 4403) {
                if (showPairingProblem()) return@runOnMain
                updatePresenceDots(serverConnected = false)
                if (pairingConnectionController.hasWaitingPhone()) scheduleApprovalCheck()
                val call = callController.state
                // Media of a running call does not need the server, so its screen stays.
                if (call.phase in setOf(CallPhase.OUTGOING, CallPhase.INCOMING)) {
                    call.attemptId?.let { callController.dispatch(CallEvent.PeerUnavailable(it)) }
                }
                if (callController.state.phase == CallPhase.IDLE) showIdle()
                return@runOnMain
            }
            DeviceLog.logError("Authentication", "code_$code")
            showErrorState("This phone wasn’t accepted", "Check the server, or pair again.", "Pair again", UiAction.PairAgain)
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

    override fun onRelayMessageReceived(dataBase64: String, from: PeerKey?) {
        try {
            val rawBytes = CryptoUtils.fromBase64Url(dataBase64)
            val json = JSONObject(rawBytes.decodeToString())

            if (from == null) return
            if (InvitationKind.of(json) != null) {
                handleInvitation(json, from)
                return
            }
            // Tier 2: Consent gating - drop unsolicited handshake/media packets in Standby
            if (callController.state.phase in setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING)) {
                if (from != callPeer || !CallAttemptCorrelation.matches(json, activeCallAttemptId)) {
                    DeviceLog.logError("CallAttempt", "StaleOrUncorrelatedRelayDropped")
                    return
                }
                json.remove(CallAttemptCorrelation.FIELD)
                sessionRouter?.onRelayMessageReceived(json)
            }
        } catch (_: Exception) {}
    }

    fun sendCallRequest() {
        if (!requireCallPermissions()) return
        if (showPairingProblem()) return
        val peer = viewedPeer ?: return
        val allowed = idleScreens.canCall(peer.key)
        if (allowed && callController.state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) beginCallOwners()
        callController.dispatch(CallEvent.Start(CryptoUtils.toBase64Url(CryptoUtils.generateRandomNonce(16)), peer.key, allowed))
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
                setUiState(approval.copy(checking = !connection.authorized))
                signalingClient?.connect()
            }
            UiAction.RetryPairingSave -> retryPairingSave()
            UiAction.ShowPairing -> showPairingUi()
            UiAction.LeavePairing -> leavePairing()
            UiAction.ShowIdle -> {
                if (currentUiState is UiState.NamePhone) idleScreens.onNamingSkipped()
                setUiState(idleState())
            }
            is UiAction.OpenPhone -> if (screen.value is UiState.PhoneList) {
                navigation.open(action.key)
                updatePresenceDots(presence.value.first)
                setUiState(idleState())
            }
            is UiAction.EditPhoneName -> pairingManager.book()?.find(action.key)?.takeIf { !callController.state.isLive }?.let {
                leaveEndedCall()
                setUiState(UiState.NamePhone(it.key, it.name))
            }
            is UiAction.RenamePhone -> {
                pairingManager.renamePhone(action.key, action.name)
                if (!showPairingProblem()) {
                    idleScreens.onNamed(currentUiState)
                    setUiState(idleState())
                }
            }
            is UiAction.RemovePhone -> Unit // the activity asks for the screen lock first
            UiAction.RetryIdentity -> if (ensureIdentityKeyOrHandleMissing()) onPermissionsReady()
            UiAction.Close -> requestUi(UiRequest.CLOSE)
            UiAction.Reconnect -> startCallFlow()
            UiAction.RetryConnection -> if (pairingManager.isPairedAndLocked()) startCallFlow() else startPairingFlow()
            UiAction.PairAgain -> pairAgainAfterAuthFailure()
            UiAction.DismissOutcome -> if (screen.value is UiState.Standby) {
                viewedPeer?.let { appPresenter.dismissOutcome(it.key) }
                setUiState(idleState())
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
                } else setUiState(if (idleScreens.isIdle(action.screen)) idleState() else action.screen)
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
                if (viewedPeer?.let { idleScreens.canCall(it.key) } == true) sendCallRequest() else startCallFlow()
            }
        }
    }

    fun executeCallEffect(effect: CallEffect) {
        when (effect.kind) {
            CallEffectKind.PERSIST_ID -> storage.setCallAttempt(CallAttempt(requireNotNull(effect.peer), effect.id))
            CallEffectKind.CLEAR_ID -> {
                if (storage.getCallAttempt()?.callId == effect.id) storage.setCallAttempt(null)
                if (callController.state.phase == CallPhase.IDLE) mediaController.end(effect.id)
            }
            CallEffectKind.NEW_CALL -> {
                effect.peer?.let(appPresenter::dismissOutcome)
                mediaController.begin(effect.id, newCall = true)
            }
            CallEffectKind.RING -> platform.audio.playConnectChime()
            CallEffectKind.SEND_REQUEST -> sendInvitation(InvitationKind.REQUEST, effect)
            CallEffectKind.SEND_ACCEPT -> sendInvitation(InvitationKind.ACCEPT, effect)
            CallEffectKind.SEND_DECLINE -> sendInvitation(InvitationKind.DECLINE, effect)
            CallEffectKind.SEND_BUSY -> sendInvitation(InvitationKind.BUSY, effect)
            CallEffectKind.SEND_CANCEL -> {
                sendInvitation(InvitationKind.CANCEL, effect)
                if (callController.state.phase == CallPhase.TERMINATING && callController.state.attemptId == effect.id) {
                    sessionRouter?.sendEndCall()
                    dataChannelController.sendEndCall()
                }
            }
            CallEffectKind.BEGIN_HANDSHAKE -> beginAcceptedCallHandshake()
            CallEffectKind.CLEANUP_REJOIN -> {
                platform.callService.transfer(effect.id, activeCallAttemptId)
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
        idleScreens.onCallChanged(model)
        signalingClient?.busy = model.isLive
        val outcome = model.outcome
        if (!model.isLive && outcome != null) model.peer?.let { peer ->
            navigation.open(peer) // after a call, its phone's screen
            if (model.phase == CallPhase.IDLE) appPresenter.recordOutcome(peer, outcome.title, outcome.message)
        }
        updatePresenceDots(serverConnected = presence.value.first) // the call phone may have changed
        if (model.phase in setOf(CallPhase.INCOMING, CallPhase.OUTGOING)) {
            model.attemptId?.let { mediaController.begin(it, newCall = true) }
        }
        when (model.phase) {
            CallPhase.OUTGOING -> setUiState(UiState.OutgoingCall(idleScreens.nameOf(model.peer), model.attemptId!!))
            CallPhase.INCOMING -> setUiState(UiState.IncomingCall(idleScreens.nameOf(model.peer), model.attemptId!!))
            CallPhase.SETUP -> setUiState(UiState.Connecting("Connecting with User…"))
            CallPhase.TERMINATING -> if (model.cleanupFailed) {
                showErrorState("Couldn’t close the call", "Your camera or microphone may still be on. Try again.", "Try again", UiAction.RetryCleanup(model.attemptId))
            } else setUiState(UiState.Connecting("Ending call…"))
            CallPhase.IDLE -> if (outcome != null) setUiState(idleState(outcome.title, outcome.message))
            CallPhase.ENDED -> setUiState(UiState.CallEnded(
                title = outcome?.title ?: "Call Ended", substatus = outcome?.message ?: "The call has ended.",
                durationText = getFormattedCallDuration(), attemptId = model.attemptId))
            else -> Unit
        }
    }

    private fun sendInvitation(kind: InvitationKind, effect: CallEffect) {
        val peer = requireNotNull(effect.peer)
        relayTo(peer, InvitationProtocol.message(kind, peer, effect.id, currentTimeMillis(), identitySigner))
    }

    private fun relayTo(peer: PeerKey, json: JSONObject) {
        signalingClient?.sendRelay(peer, CryptoUtils.toBase64Url(json.toString().encodeToByteArray()))
    }

    fun beginAcceptedCallHandshake() {
        if (!requireCallPermissions()) return
        check(!showPairingProblem()) { "C_PAIRING" }
        callStateMachine.transitionTo(CallState.HANDSHAKE)
        val peer = requireNotNull(callPeer)
        checkNotNull(pairingManager.book()?.find(peer)) { "C_PAIRING" }
        setupSessionRouter(peer)
        recoveryCoordinator?.onPeerPresent()
    }

    fun handleInvitation(json: JSONObject, from: PeerKey) {
        if (pairingManager.book()?.find(from)?.approved != true) return
        val invitation = invitationProtocol.verify(json, from, currentTimeMillis()) ?: return
        platform.runOnMain {
            if (showPairingProblem()) return@runOnMain
            val event = when (invitation.kind) {
                InvitationKind.REQUEST -> {
                    if (signalingClient?.isAuthenticated != true || !requireCallPermissions()) return@runOnMain
                    if (!callController.state.isLive) beginCallOwners()
                    CallEvent.Incoming(invitation.callId, invitation.peer, invitation.timestampMs)
                }
                InvitationKind.ACCEPT -> CallEvent.Accepted(invitation.callId, invitation.peer)
                InvitationKind.DECLINE -> CallEvent.Declined(invitation.callId, invitation.peer)
                InvitationKind.CANCEL -> CallEvent.Cancelled(invitation.callId, invitation.peer)
                InvitationKind.BUSY -> CallEvent.Busy(invitation.callId, invitation.peer)
            }
            callController.dispatch(event)
        }
    }

    // CallEngineEvents implementation

    override fun onLocalIceCandidateGathered(mid: String, mline: Int, candidate: String) {
        recordIceCandidate("LOCAL", candidate)
        sessionRouter?.sendIceCandidate(mid, mline, candidate)
    }

    override fun onIceGatheringCompleted() {
        val generation = sessionRouter?.iceGeneration ?: 1
        DeviceLog.logIceCandidateSetComplete(
            "LOCAL", generation, iceCandidateCount(generation, "LOCAL")
        )
        sessionRouter?.sendEndOfCandidates()
    }

    fun recordIceCandidate(direction: String, sdp: String) {
        val generation = sessionRouter?.iceGeneration ?: 1
        val key = generation to direction
        val count = (iceCandidateCounts[key] ?: 0) + 1
        iceCandidateCounts[key] = count
        DeviceLog.logIceCandidate(direction, generation, IceDiagnostics.parseCandidate(sdp))
    }

    fun iceCandidateCount(generation: Int, direction: String): Int =
        iceCandidateCounts[generation to direction] ?: 0

    fun resetIceCandidateCounts() {
        iceCandidateCounts.clear()
    }

    override fun onDataChannel(pipe: DataPipe) {
        dataChannelController.channel = pipe
    }

    override fun onCameraFacingChanged(isFrontCamera: Boolean) {
        activeCallAttemptId?.let { mediaController.cameraFacing(it, isFrontCamera) }
    }

    /** Another app took the camera (or it failed): show camera off and tell the other phone, as the camera button does. */
    override fun onCameraLost() {
        if (activeCallAttemptId != null && !isCameraOff) toggleCamera()
    }

    override fun onP2PMediaConnected() {
        platform.runOnMain {
            refreshMediaPermissions()
            if (callEngine?.isCipherVerified != true) return@runOnMain
            if (sessionRouter?.state != RouterState.ACTIVE) return@runOnMain
            if (callStateMachine.currentState !in setOf(
                    CallState.HANDSHAKE, CallState.CONNECTING, CallState.CONNECTED, CallState.RECONNECTING
                )) return@runOnMain
            // Keep the authenticated control socket for reliable hangup and recovery.
            // Media still travels exclusively over the direct WebRTC connection.
            if (callStateMachine.currentState == CallState.CONNECTED) return@runOnMain

            callStateMachine.transitionTo(CallState.CONNECTED)
            val id = activeCallAttemptId ?: return@runOnMain
            mediaController.focus(id, platform.audio.requestAudioFocus(id))
            mediaController.refreshEngine(id)
            platform.audio.routeAudioAutomatically()
            platform.audio.playConnectChime()
            platform.network.acquireWifiLock()
            platform.network.observeHandoverForDiagnostics()
            mediaWatchdog.start()
            platform.heat.start()

            platform.callService.start(id)
        }
    }

    /**
     * Ends the recovery once sound arrives again. WebRTC reports "connected" only if it had noticed
     * the loss itself; after a short gap it has not, and the call would stay in recovery.
     */
    private inner class RecoveryCheck {
        private var packets = -1L
        private var growing = 0

        fun next(): Unit = timers.postDelayed(1_000L, recoveryTimer) {
            if (callStateMachine.currentState != CallState.RECONNECTING) return@postDelayed
            val token = engineCallbackToken
            if (token != null) callEngine?.pollStats { readReport ->
                platform.runOnStatsThread {
                    val now = CallDiagnosticsCollector.audioPacketsReceived(readReport())
                    callCallbacks.post(token) { onPackets(now) }
                }
            }
            next()
        }

        private fun onPackets(now: Long) {
            if (callStateMachine.currentState != CallState.RECONNECTING) return
            growing = if (packets in 0 until now) growing + 1 else 0
            packets = now
            if (growing < 2) return
            recoveryCoordinator?.keepBothPaths = true
            onP2PMediaConnected()
        }
    }

    override fun onConnectionLostTriggerReconnect() {
        platform.runOnMain {
            if (recoveryCoordinator != null && callController.state.phase == CallPhase.ACTIVE) {
                recoveryCoordinator?.triggerReconnect()
            }
        }
    }

    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) = onP2PMediaConnected()

    override fun onCipherNegotiationRejected(reason: String) {
        DeviceLog.logError("MediaCiphers", reason)
        platform.runOnMain {
            activeCallAttemptId?.let { callController.dispatch(CallEvent.Failed(it, CallOutcome.SECURITY_REJECTED, reason)) }
        }
    }

    override fun onVideoEncoderFatalError() {
        platform.runOnMain {
            mediaAction { activeCallAttemptId?.let(mediaController::videoUnavailable) }
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isVideo = false))
            }
        }
    }

    override fun onVideoDecoderFatalError() {
        platform.runOnMain {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isVideo = false))
            }
        }
    }

    // DataChannelListener implementation

    override fun onEndCallReceived() {
        platform.runOnMain {
            DeviceLog.logRecovery("REMOTE_CALL_ENDED")
            activeCallAttemptId?.let { callController.dispatch(CallEvent.End(it, notifyPeer = false)) }
        }
    }

    override fun onCameraStateChanged(isOn: Boolean) {
        peerCameraOn = isOn
        mediaWatchdog.updatePeerState(cameraOn = peerCameraOn, paused = peerAudioPaused, videoPaused = peerVideoPaused)
        platform.runOnMain {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isRemoteCameraOff = !isOn))
            }
        }
    }

    override fun onRemoteMuteStateChanged(isMuted: Boolean) {
        isPeerMicMuted = isMuted
        platform.runOnMain {
            val state = currentUiState as? UiState.InCall ?: return@runOnMain
            setUiState(state.copy(isRemoteMicMuted = isMuted))
        }
    }

    override fun onPausedStateChanged(isPaused: Boolean) {
        peerAudioPaused = isPaused
        mediaWatchdog.updatePeerState(cameraOn = peerCameraOn, paused = peerAudioPaused, videoPaused = peerVideoPaused)
        platform.runOnMain {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isRemoteOnHold = isPaused))
            }
        }
    }

    override fun onVideoPausedStateChanged(isVideoPaused: Boolean) {
        peerVideoPaused = isVideoPaused
        mediaWatchdog.updatePeerState(cameraOn = peerCameraOn, paused = peerAudioPaused, videoPaused = peerVideoPaused)
        platform.runOnMain {
            if (currentUiState is UiState.InCall) {
                setUiState((currentUiState as UiState.InCall).copy(isRemoteVideoPaused = isVideoPaused))
            }
        }
    }

    override fun onReconnectRequested() {
        platform.runOnMain {
            if (recoveryCoordinator != null && callController.state.phase == CallPhase.ACTIVE) {
                recoveryCoordinator?.handleIncomingReconnect()
            }
        }
    }

    override fun onEncryptedMessageReceived(encJson: JSONObject) {
        sessionRouter?.onRelayMessageReceived(encJson)
    }

    override fun onKeyframeRequested() {
        callEngine?.requestKeyframe()
    }

    override fun onQualityPreferenceReceived(mode: VideoQualityMode) {
        platform.runOnMain {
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
        callEngine?.reinitializeDecoder()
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

    fun switchCamera() { callEngine?.switchCamera() }

    /** [start] begins the capture once the platform is ready for it. */
    fun startScreenSharing(request: ShareRequest, start: (MediaEngine) -> Unit) {
        if (!mediaController.consent(request, true)) return
        sharingRequests.register(request) { ready ->
            mediaAction(request.attemptId) {
                mediaController.serviceResult(request, ready, start)
                sendEffectiveVideoState()
            }
        }
        try { platform.callService.sharing(request, true) }
        catch (e: Exception) {
            mediaController.serviceResult(request, false) {}
            sendEffectiveVideoState()
        }
    }

    /** The system or the user ended the capture from outside the app. */
    fun onScreenCaptureStopped(request: ShareRequest) {
        if (mediaController.state.share == request) mediaAction(request.attemptId) {
            mediaController.projectionStopped(request)
            sendEffectiveVideoState()
        }
    }

    fun stopScreenSharing() {
        mediaAction { activeCallAttemptId?.let { mediaController.stopShare(it) } }
        sendEffectiveVideoState()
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
            val engine = callEngine
            val connection = signalingClient
            callCallbacks.invalidate()
            engineCallbackToken = null
            stopStatsLogging()
            CallDiagnosticsCollector.clearSnapshot()
            resourceAttemptId = null
            callVideoQuality = null
            sessionRouter = null
            recoveryCoordinator = null
            callEngine = null

            pendingCallCleanup = CallCleanup(id, listOf(
                { router?.reset() },
                // Signaling is shared across attempts, so rejoin can send acceptance immediately.
                { coordinator?.stop(keepConnection = true) },
                { if (!foreground && !rejoining) connection?.disconnect() },
                { mediaController.end(id) },
                { platform.heat.stop() },
                { mediaWatchdog.stop(); mediaWatchdog.reset() },
                { platform.network.releaseAll() },
                { platform.audio.abandonAudioFocus() },
                { dataChannelController.close() },
                { engine?.close() },
                { if (!rejoining) platform.callService.stop(id) }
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
        platform.runOnStatsThread { CallDiagnosticsCollector.resetCounters() }

        statsRun = StatsRun(generation).also(::nextReading)
    }

    private fun nextReading(run: StatsRun) = timers.postDelayed(1_000L, statsTimer) { run.read() }

    fun stopStatsLogging() {
        statsGeneration++
        timers.cancel(statsTimer)
        statsRun = null
        callVideoQuality?.pause()
    }

    /** One uninterrupted series of readings, one per second. Late answers of an earlier series are ignored. */
    private inner class StatsRun(private val generation: Int) {
        @Volatile private var requestedSample = 0
        private var completedSample = 0 // UI thread
        private var lastHandoverPath: IceDiagnostics.HandoverPath? = null
        private var lastParsedSample = 0 // Stats thread
        private var lastParsedEngine: CallCallbackScope.Engine? = null

        fun read() {
            if (statsRun !== this || callStateMachine.currentState != CallState.CONNECTED) return
            val sample = ++requestedSample
            val previousAccepted = completedSample
            val sampleTime = platform.elapsedMs()
            val cameraGeneration = cameraStatsGeneration
            val media = mediaController.state
            val cameraAtRequest = media.cameraEnabled && !media.shareInProgress
            val thermal = platform.heat.lastStatus

            if (platform.debug) {
                callVideoQuality?.let { quality ->
                    val controls = platform.qualityTestControls()
                    if (controls != quality.testControls) {
                        quality.setTestControls(controls)
                        applyCameraQuality()
                    }
                }
            }

            val token = engineCallbackToken
            if (token != null) callEngine?.pollStats { readReport ->
                platform.runOnStatsThread worker@{
                    if (generation != statsGeneration || token !== engineCallbackToken ||
                        sample != requestedSample || sample <= lastParsedSample) return@worker

                    val report = readReport()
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
                    val path = if (platform.debug) IceDiagnostics.handoverPath(report) else null

                    callCallbacks.post(token) ui@{
                        if (statsRun !== this || sample != requestedSample || sample <= completedSample) return@ui
                        if (sample - completedSample > 1) callVideoQuality?.pause()
                        completedSample = sample
                        CallDiagnosticsCollector.applySample(snapshot, mediaWatchdog, sample)
                        if (statsRun !== this || token !== engineCallbackToken) return@ui
                        advisory.set(networkHealthEvaluator.update(snapshot.bweKbps, snapshot.rttMs, snapshot.videoLossPct, snapshot.videoJitterMs))
                        val cameraActive = cameraCurrent && cameraGeneration == cameraStatsGeneration
                        callVideoQuality?.sample(snapshot.availableOutgoingKbps, cameraActive, sampleTime)
                        applyCameraQuality()
                        if (path != null) {
                            DeviceLog.logCallQuality(CallDiagnosticsCollector.latestSnapshot)
                            if (path != lastHandoverPath) DeviceLog.logHandoverPath(path)
                            lastHandoverPath = path
                        }
                    }
                }
            }
            platform.network.checkCurrentWifiSignal()
            if (statsRun === this) nextReading(this)
        }
    }

    override fun onThermalLimitChanged(limited: Boolean) {
        platform.runOnMain {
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

    private fun applyCameraQuality(engine: CallEngine? = callEngine) {
        val quality = callVideoQuality ?: return
        val controls = quality.testControls
        engine?.setCameraOutput(quality.effectiveMode, quality.outputRung, quality.thermalLimited, controls.capKbps)
        val decision = quality.decision
        val reason = when {
            controls.forcedRung != null -> "debug"
            decision.reason == QualityReason.NETWORK -> "net"
            else -> decision.reason.name.lowercase()
        }
        CallDiagnosticsCollector.publishCameraQuality(CallDiagnosticsCollector.CameraQuality(
            quality.effectiveMode, quality.outputRung, reason, decision.climbWaitSeconds, controls.capKbps
        ))
    }
}
