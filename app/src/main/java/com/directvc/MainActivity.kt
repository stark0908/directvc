package com.directvc

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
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
import android.view.Surface
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.directvc.call.*
import com.directvc.crypto.*
import com.directvc.media.*
import com.directvc.net.NetworkMonitor
import com.directvc.net.ServerAddress
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.pairing.*
import com.directvc.session.*
import com.directvc.thermal.*
import com.directvc.ui.*
import org.json.JSONObject
import org.webrtc.*

class MainActivity : AppCompatActivity(), CallStateListener, SignalingListener,
    WebRtcEventListener, CodecErrorHandler, DataChannelListener,
    MediaWatchdogListener, AudioFocusListener, ThermalListener {

    // 1. Views - Video Surfaces & Overlays
    private lateinit var rootContainer: FrameLayout
    private lateinit var remoteVideoView: SurfaceViewRenderer
    private lateinit var pbNetworkDrop: ProgressBar
    private lateinit var remoteVideoPausedOverlay: LinearLayout
    private lateinit var tvPausedAvatarInitial: TextView
    private lateinit var tvRemotePausedTitle: TextView
    private lateinit var tvRemotePausedSubtext: TextView
    private lateinit var localVideoView: SurfaceViewRenderer
    private var previewDragStartX = 0f
    private var previewDragStartY = 0f
    private var previewStartLeft = 0
    private var previewStartTop = 0
    private var previewDidDrag = false
    private var previewStashedSide = 0
    private var previewTopAnchored = true
    private var previewBottomAnchored = false
    private var previewPositionAnimator: ValueAnimator? = null
    private var previewPositionTargetTop: Int? = null

    // 2. Top-Left Ambient Reachability Dots & Call Info
    private lateinit var llStatusIndicators: LinearLayout
    private lateinit var viewDotServer: View
    private lateinit var viewDotPeer: View
    private lateinit var tvCallTimer: TextView
    private lateinit var ivRemoteMuteIndicator: ImageView
    private lateinit var tvScreenShareIndicator: TextView
    private lateinit var tvReconnectingBanner: TextView
    private lateinit var btnServerSettings: ImageButton

    // 3. Central Card Layout & Peer Avatar
    private lateinit var waitingLayout: LinearLayout
    private lateinit var peerAvatarContainer: FrameLayout
    private lateinit var peerPresenceRing: View
    private lateinit var tvPeerAvatarInitial: TextView
    private lateinit var ivStatusIcon: ImageView
    private lateinit var pbConnecting: ProgressBar
    private lateinit var tvWaitingText: TextView
    private lateinit var tvWaitingSubtext: TextView
    private lateinit var tvCallEndedDuration: TextView

    // Aliases for compatibility
    private lateinit var tvStatus: TextView
    private lateinit var tvSubstatus: TextView

    // Pairing Container
    private lateinit var pairingContainer: LinearLayout
    private lateinit var btnStartPairing: Button
    private lateinit var tvPairingCode: TextView
    private lateinit var tvPairingInstructions: TextView
    private lateinit var pairingActions: LinearLayout
    private lateinit var btnMatchCode: Button
    private lateinit var btnRejectCode: Button
    private lateinit var terminalApprovalCard: LinearLayout
    private lateinit var tvApprovalCommand: TextView
    private lateinit var btnCopyApproval: Button
    private lateinit var tvAwaitingApproval: TextView

    // Card Action Buttons
    private lateinit var btnStateAction: Button
    private lateinit var btnStartCall: Button
    private lateinit var btnCancelOutgoingCall: ImageButton
    private lateinit var incomingCallActions: LinearLayout
    private lateinit var btnAcceptCall: ImageButton
    private lateinit var btnDeclineCall: ImageButton

    // Anchors for compatibility / tests
    private lateinit var btnResetPairing: Button
    private lateinit var btnShareLogs: Button
    private lateinit var tvDebugStatus: TextView

    // 4. In-Call Bottom Controls Dock (5 Floating Buttons)
    private lateinit var controlsLayout: LinearLayout
    private lateinit var btnMute: ImageButton
    private lateinit var btnCameraToggle: ImageButton
    private lateinit var btnScreenShare: ImageButton
    private lateinit var btnSwitchCamera: ImageButton
    private lateinit var btnEndCall: ImageButton

    // 5. Developer Diagnostics Overlay
    private lateinit var diagnosticsContainer: FrameLayout
    private lateinit var btnDiagCopy: Button
    private lateinit var btnDiagShare: Button
    private lateinit var btnDiagClose: Button
    private lateinit var tvDiagText: TextView

    // 6. Settings Bottom Sheet (Screen 8)
    private lateinit var settingsModalBackdrop: FrameLayout
    private lateinit var settingsModalSheet: LinearLayout
    private lateinit var btnCloseSettings: TextView
    private lateinit var settingsInCallSection: LinearLayout
    private lateinit var btnSheetAudioSpeaker: Button
    private lateinit var btnSheetAudioEarpiece: Button
    private lateinit var btnSheetAudioBluetooth: Button
    private lateinit var settingsStandbySection: LinearLayout
    private lateinit var tvSheetAvatarInitial: TextView
    private lateinit var tvSheetPairedTitle: TextView
    private lateinit var tvSheetPairedKey: TextView
    private lateinit var inputSheetServerUrl: EditText
    private lateinit var btnSheetSaveServer: Button
    private lateinit var dividerSheetDanger: View
    private lateinit var btnSheetResetPairing: Button
    private lateinit var btnSheetDiagnostics: Button
    private lateinit var rowSheetVideoQuality: LinearLayout
    private lateinit var drawerSheetVideoQuality: LinearLayout
    private lateinit var viewNetworkAdvisoryDot: View
    private lateinit var tvSheetQualityCurrent: TextView
    private lateinit var btnBoxQualityHd: Button
    private lateinit var btnBoxQualityFhd: Button

    // HD Quality & Network Advisory State
    private val networkHealthEvaluator = com.directvc.media.NetworkHealthEvaluator()
    private var remoteHdEnabled: Boolean = false
    private var currentEffective1080p: Boolean = false

    // UI State & Infrastructure
    private var currentUiState: UiState = UiState.ConnectingToServer(0, "")
    private var currentSettingsDialog: androidx.appcompat.app.AlertDialog? = null
    private var diagTicker: Runnable? = null

    // In-call timer and controls visibility
    private var callStartTimeMs = 0L
    private var callTimerRunnable: Runnable? = null
    private var controlsAutoHideRunnable: Runnable? = null
    private var controlsAnimationGeneration = 0
    private var areInCallControlsVisible = true
    private var isLocalVideoExpanded = false
    private var isPeerMicMuted = false
    private var isPeerOnline = false
    private val iceCandidateCounts = mutableMapOf<Pair<Int, String>, Int>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var statsSummaryRunnable: Runnable? = null
    private var callInvitationTimeoutRunnable: Runnable? = null
    private var approvalCheckRunnable: Runnable? = null
    private val INVITATION_TIMEOUT_MS = 45_000L

    // Managers
    private lateinit var storage: SharedPreferencesAppStorage
    private lateinit var identitySigner: IdentitySigner
    private lateinit var pairingManager: PairingManager
    private lateinit var pairingConnectionController: PairingConnectionController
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

    private val localMediaPolicy = LocalMediaPolicy()
    private var isMicMuted: Boolean
        get() = localMediaPolicy.isMicMuted
        set(value) { localMediaPolicy.isMicMuted = value }
    private var isCameraOff: Boolean
        get() = localMediaPolicy.isCameraOff
        set(value) { localMediaPolicy.isCameraOff = value }
    private var isScreenSharing = false
    private var peerCameraOn = true
    private var peerAudioPaused = false
    private var peerVideoPaused = false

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
        activeCallAttemptId = storage.getCallAttemptId()
        identitySigner = AndroidKeystoreIdentitySigner(context = this)
        pairingManager = PairingManager(identitySigner, storage)
        pairingConnectionController = PairingConnectionController(pairingManager, storage)
        callStateMachine = CallStateMachine(this, mainHandler)
        audioRouter = AudioRouter(this, this)
        networkMonitor = NetworkMonitor(this)
        // Let WebRTC adapt the video bitrate. A hard camera pause can become permanent
        // when the bandwidth estimate stays below the recovery threshold.
        mediaWatchdog = MediaWatchdog(
            this,
            mainHandler,
            bandwidthVideoPauseEnabled = false
        )
        dataChannelController = DataChannelController(this) { activeCallAttemptId }
        thermalMonitor = ThermalMonitor(this, this, mainHandler)

        bindViews()
        initVideoRenderers()
        logDeviceCapabilities()
        setupBackPressAndPip()
        setupDiagnosticsControls()
        checkPermissionsAndStart()
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.root_container)
        remoteVideoView = findViewById(R.id.remote_video_view)
        remoteVideoView.setOnClickListener {
            if (isLocalVideoExpanded) toggleVideoFocus() else toggleInCallControls()
        }
        pbNetworkDrop = findViewById(R.id.pb_network_drop)
        remoteVideoPausedOverlay = findViewById(R.id.remote_video_paused_overlay)
        tvPausedAvatarInitial = findViewById(R.id.tv_paused_avatar_initial)
        tvRemotePausedTitle = findViewById(R.id.tv_remote_paused_title)
        tvRemotePausedSubtext = findViewById(R.id.tv_remote_paused_subtext)
        localVideoView = findViewById(R.id.local_video_view)
        localVideoView.setOnClickListener { toggleVideoFocus() }
        localVideoView.setOnTouchListener { view, event -> handleLocalPreviewTouch(view, event) }

        llStatusIndicators = findViewById(R.id.ll_status_indicators)
        viewDotServer = findViewById(R.id.view_dot_server)
        viewDotPeer = findViewById(R.id.view_dot_peer)

        tvCallTimer = findViewById(R.id.tv_call_timer)
        ivRemoteMuteIndicator = findViewById(R.id.iv_remote_mute_indicator)
        tvScreenShareIndicator = findViewById(R.id.tv_screen_share_indicator)
        tvReconnectingBanner = findViewById(R.id.tv_reconnecting_banner)
        btnServerSettings = findViewById(R.id.btn_server_settings)
        btnServerSettings.setOnClickListener { showServerSettingsDialog() }

        waitingLayout = findViewById(R.id.waiting_layout)
        peerAvatarContainer = findViewById(R.id.peer_avatar_container)
        peerPresenceRing = findViewById(R.id.peer_presence_ring)
        tvPeerAvatarInitial = findViewById(R.id.tv_peer_avatar_initial)
        ivStatusIcon = findViewById(R.id.iv_status_icon)
        pbConnecting = findViewById(R.id.pb_connecting)
        tvWaitingText = findViewById(R.id.tv_waiting_text)
        tvWaitingSubtext = findViewById(R.id.tv_waiting_subtext)
        tvCallEndedDuration = findViewById(R.id.tv_call_ended_duration)
        tvStatus = tvWaitingText
        tvSubstatus = tvWaitingSubtext

        pairingContainer = findViewById(R.id.pairing_container)
        btnStartPairing = findViewById(R.id.btn_start_pairing)
        tvPairingCode = findViewById(R.id.tv_pairing_code)
        tvPairingInstructions = findViewById(R.id.tv_pairing_instructions)
        pairingActions = findViewById(R.id.pairing_actions)
        btnMatchCode = findViewById(R.id.btn_match_code)
        btnRejectCode = findViewById(R.id.btn_reject_code)
        terminalApprovalCard = findViewById(R.id.terminal_approval_card)
        tvApprovalCommand = findViewById(R.id.tv_approval_command)
        btnCopyApproval = findViewById(R.id.btn_copy_approval)
        tvAwaitingApproval = findViewById(R.id.tv_awaiting_approval)

        btnStateAction = findViewById(R.id.btn_state_action)
        btnStartCall = findViewById(R.id.btn_start_call)
        btnCancelOutgoingCall = findViewById(R.id.btn_cancel_outgoing_call)
        incomingCallActions = findViewById(R.id.incoming_call_actions)
        btnAcceptCall = findViewById(R.id.btn_accept_call)
        btnDeclineCall = findViewById(R.id.btn_decline_call)

        // Compatibility anchors
        btnResetPairing = findViewById(R.id.btn_reset_pairing)
        btnShareLogs = findViewById(R.id.btn_share_logs)
        tvDebugStatus = findViewById(R.id.tv_debug_status)

        // In-call bottom dock (5 floating buttons)
        controlsLayout = findViewById(R.id.controls_layout)
        btnMute = findViewById(R.id.btn_mute)
        btnCameraToggle = findViewById(R.id.btn_camera_toggle)
        btnScreenShare = findViewById(R.id.btn_screen_share)
        btnSwitchCamera = findViewById(R.id.btn_switch_camera)
        btnEndCall = findViewById(R.id.btn_end_call)

        // Developer Diagnostics Overlay
        diagnosticsContainer = findViewById(R.id.diagnostics_container)
        btnDiagCopy = findViewById(R.id.btn_diag_copy)
        btnDiagShare = findViewById(R.id.btn_diag_share)
        btnDiagClose = findViewById(R.id.btn_diag_close)
        tvDiagText = findViewById(R.id.tv_diag_text)

        // Settings Bottom Sheet (Screen 8)
        settingsModalBackdrop = findViewById(R.id.settings_modal_backdrop)
        settingsModalSheet = findViewById(R.id.settings_modal_sheet)
        btnCloseSettings = findViewById(R.id.btn_close_settings)
        settingsInCallSection = findViewById(R.id.settings_in_call_section)
        btnSheetAudioSpeaker = findViewById(R.id.btn_sheet_audio_speaker)
        btnSheetAudioEarpiece = findViewById(R.id.btn_sheet_audio_earpiece)
        btnSheetAudioBluetooth = findViewById(R.id.btn_sheet_audio_bluetooth)
        settingsStandbySection = findViewById(R.id.settings_standby_section)
        tvSheetAvatarInitial = findViewById(R.id.tv_sheet_avatar_initial)
        tvSheetPairedTitle = findViewById(R.id.tv_sheet_paired_title)
        tvSheetPairedKey = findViewById(R.id.tv_sheet_paired_key)
        inputSheetServerUrl = findViewById(R.id.input_sheet_server_url)
        btnSheetSaveServer = findViewById(R.id.btn_sheet_save_server)
        dividerSheetDanger = findViewById(R.id.divider_sheet_danger)
        btnSheetResetPairing = findViewById(R.id.btn_sheet_reset_pairing)
        btnSheetDiagnostics = findViewById(R.id.btn_sheet_diagnostics)
        rowSheetVideoQuality = findViewById(R.id.row_sheet_video_quality)
        drawerSheetVideoQuality = findViewById(R.id.drawer_sheet_video_quality)
        viewNetworkAdvisoryDot = findViewById(R.id.view_network_advisory_dot)
        tvSheetQualityCurrent = findViewById(R.id.tv_sheet_quality_current)
        btnBoxQualityHd = findViewById(R.id.btn_box_quality_hd)
        btnBoxQualityFhd = findViewById(R.id.btn_box_quality_fhd)

        rowSheetVideoQuality.setOnClickListener {
            val isExpanded = drawerSheetVideoQuality.visibility == View.VISIBLE
            drawerSheetVideoQuality.visibility = if (isExpanded) View.GONE else View.VISIBLE
        }

        btnBoxQualityHd.setOnClickListener {
            setVideoQualityFromSheet(false)
        }

        btnBoxQualityFhd.setOnClickListener {
            setVideoQualityFromSheet(true)
        }

        settingsModalBackdrop.setOnClickListener { hideSettingsBottomSheet() }
        settingsModalSheet.setOnClickListener { /* prevent dismissal on sheet tap */ }
        btnCloseSettings.setOnClickListener { hideSettingsBottomSheet() }
        btnSheetAudioSpeaker.setOnClickListener { setAudioRouteFromSheet(UiState.AudioDevice.SPEAKER) }
        btnSheetAudioEarpiece.setOnClickListener { setAudioRouteFromSheet(UiState.AudioDevice.EARPIECE) }
        btnSheetAudioBluetooth.setOnClickListener { setAudioRouteFromSheet(UiState.AudioDevice.BLUETOOTH) }
        btnSheetSaveServer.setOnClickListener { saveServerUrlFromSheet() }
        btnSheetResetPairing.setOnClickListener {
            hideSettingsBottomSheet()
            requestResetWithScreenLock()
        }
        btnSheetDiagnostics.setOnClickListener {
            hideSettingsBottomSheet()
            toggleDiagnosticsOverlay(show = true)
        }

        // Listeners
        btnStartPairing.setOnClickListener { startPairingFlow() }
        btnMatchCode.setOnClickListener { onMatchClicked() }
        btnRejectCode.setOnClickListener {
            setUiState(UiState.Pairing.Failed("Pairing code mismatch rejected by user."))
        }
        btnCopyApproval.setOnClickListener {
            val cmd = tvApprovalCommand.text.toString()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText("Approval Command", cmd)
            clipboard?.setPrimaryClip(clip)
            Toast.makeText(this, "Copied approval command to clipboard", Toast.LENGTH_SHORT).show()
        }
        btnResetPairing.setOnClickListener { requestResetWithScreenLock() }

        btnEndCall.setOnClickListener {
            scheduleControlsAutoHide()
            endActiveCallAttempt()
        }
        btnCancelOutgoingCall.setOnClickListener { endActiveCallAttempt() }
        btnMute.setOnClickListener {
            scheduleControlsAutoHide()
            toggleMic()
        }
        btnCameraToggle.setOnClickListener {
            scheduleControlsAutoHide()
            toggleCamera()
        }
        btnSwitchCamera.setOnClickListener {
            scheduleControlsAutoHide()
            switchCamera()
        }
        btnScreenShare.setOnClickListener {
            scheduleControlsAutoHide()
            toggleScreenShare()
        }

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

    private fun startCallTimer() {
        stopCallTimer()
        callStartTimeMs = System.currentTimeMillis()
        tvCallTimer.visibility = View.VISIBLE
        tvCallTimer.text = "00:00"
        val runnable = object : Runnable {
            override fun run() {
                val elapsedSec = (System.currentTimeMillis() - callStartTimeMs) / 1000
                val mins = elapsedSec / 60
                val secs = elapsedSec % 60
                tvCallTimer.text = String.format("%02d:%02d", mins, secs)
                mainHandler.postDelayed(this, 1000L)
            }
        }
        callTimerRunnable = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    private fun stopCallTimer() {
        callTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        callTimerRunnable = null
        tvCallTimer.visibility = View.GONE
    }

    private fun getFormattedCallDuration(): String {
        if (callStartTimeMs == 0L) return "00:00"
        val elapsedSec = (System.currentTimeMillis() - callStartTimeMs) / 1000
        val mins = elapsedSec / 60
        val secs = elapsedSec % 60
        return String.format("%02d:%02d", mins, secs)
    }

    private fun scheduleControlsAutoHide() {
        cancelControlsAutoHide()
        controlsAutoHideRunnable = Runnable {
            if (currentUiState is UiState.InCall) {
                areInCallControlsVisible = false
                renderInCallChromeVisibility()
                animateControlsDock(show = false)
                btnServerSettings.animate().alpha(0f).setDuration(250).withEndAction {
                    btnServerSettings.visibility = View.GONE
                }.start()
            }
        }
        mainHandler.postDelayed(controlsAutoHideRunnable!!, 5000L)
    }

    private fun cancelControlsAutoHide() {
        controlsAutoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        controlsAutoHideRunnable = null
    }

    private fun scheduleApprovalCheck() {
        cancelApprovalCheck()
        val runnable = Runnable {
            if (signalingClient?.mode == "call" && pairingConnectionController.pendingApproval() != null) {
                signalingClient?.connect()
            }
        }
        approvalCheckRunnable = runnable
        mainHandler.postDelayed(runnable, 4000L)
    }

    private fun cancelApprovalCheck() {
        approvalCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        approvalCheckRunnable = null
    }

    private fun toggleInCallControls() {
        if (currentUiState !is UiState.InCall) return
        areInCallControlsVisible = !areInCallControlsVisible
        if (areInCallControlsVisible) {
            animateControlsDock(show = true)
            btnServerSettings.visibility = View.VISIBLE
            btnServerSettings.alpha = 0f
            btnServerSettings.animate().alpha(1f).setDuration(200).start()
            scheduleControlsAutoHide()
        } else {
            cancelControlsAutoHide()
            animateControlsDock(show = false)
            btnServerSettings.animate().alpha(0f).setDuration(200).withEndAction {
                btnServerSettings.visibility = View.GONE
            }.start()
        }
        renderInCallChromeVisibility()
    }

    private fun animateControlsDock(show: Boolean) {
        val generation = ++controlsAnimationGeneration
        controlsLayout.animate().cancel()
        val offset = (10 * resources.displayMetrics.density).toFloat()
        if (show) {
            controlsLayout.visibility = View.VISIBLE
            controlsLayout.alpha = 0f
            controlsLayout.translationY = offset
        }
        controlsLayout.animate()
            .alpha(if (show) 1f else 0f)
            .translationY(if (show) 0f else offset)
            .setDuration(220L)
            .withEndAction {
                if (generation != controlsAnimationGeneration) return@withEndAction
                if (show) {
                    controlsLayout.alpha = 1f
                    controlsLayout.translationY = 0f
                } else {
                    controlsLayout.visibility = View.GONE
                    controlsLayout.alpha = 1f
                    controlsLayout.translationY = 0f
                }
            }
            .start()
    }

    private fun renderInCallChromeVisibility() {
        val state = currentUiState as? UiState.InCall
        val metadataVisible = state != null && !state.isInPictureInPicture && areInCallControlsVisible
        val metadataVisibility = if (metadataVisible) View.VISIBLE else View.GONE
        llStatusIndicators.visibility = metadataVisibility
        tvCallTimer.visibility = metadataVisibility
        ivRemoteMuteIndicator.visibility = if (state != null && state.isRemoteMicMuted && !state.isInPictureInPicture) {
            View.VISIBLE
        } else {
            View.GONE
        }
        renderActiveCallEndButton()
        updateAnchoredPreviewPosition()
    }

    private fun renderActiveCallEndButton() {
        if (!::btnCancelOutgoingCall.isInitialized) return
        val state = currentUiState
        val active = state is UiState.OutgoingCall ||
            (state is UiState.Connecting && activeCallAttemptId != null && callStateMachine.currentState != CallState.CONNECTED)
        btnCancelOutgoingCall.visibility = if (active) View.VISIBLE else View.GONE
        btnCancelOutgoingCall.setOnClickListener { endActiveCallAttempt() }
        if (active) btnCancelOutgoingCall.contentDescription = "End Call"
    }

    private fun handleLocalPreviewTouch(view: View, event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                previewPositionAnimator?.cancel()
                previewPositionAnimator = null
                previewPositionTargetTop = null
                previewDragStartX = event.rawX
                previewDragStartY = event.rawY
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val rootLoc = IntArray(2)
                rootContainer.getLocationOnScreen(rootLoc)
                previewStartLeft = loc[0] - rootLoc[0]
                previewStartTop = loc[1] - rootLoc[1]
                previewDidDrag = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - previewDragStartX).toInt()
                val dy = (event.rawY - previewDragStartY).toInt()
                if (previewDidDrag || kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) {
                    previewDidDrag = true
                    previewStashedSide = 0
                    previewTopAnchored = false
                    previewBottomAnchored = false
                    moveLocalPreview(previewStartLeft + dx, previewStartTop + dy)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (previewDidDrag) snapLocalPreview() else if (previewStashedSide != 0) restoreLocalPreview() else view.performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return false
    }

    private fun moveLocalPreview(left: Int, top: Int) {
        val params = localVideoView.layoutParams as? FrameLayout.LayoutParams ?: return
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.leftMargin = left.coerceIn(-localVideoView.width * 4 / 5, (rootContainer.width - localVideoView.width / 5).coerceAtLeast(0))
        params.topMargin = top.coerceIn(0, (rootContainer.height - localVideoView.height).coerceAtLeast(0))
        localVideoView.layoutParams = params
    }

    private fun snapLocalPreview() {
        if (rootContainer.width == 0 || localVideoView.width == 0) return
        val density = resources.displayMetrics.density
        val x = (localVideoView.layoutParams as FrameLayout.LayoutParams).leftMargin
        val y = (localVideoView.layoutParams as FrameLayout.LayoutParams).topMargin
        val maxX = (rootContainer.width - localVideoView.width - 16 * density).toInt().coerceAtLeast(0)
        val maxY = localPreviewBottomY()
        val topY = localPreviewTopY()
        if (x <= -localVideoView.width / 2) {
            previewStashedSide = -1
            setPreviewVerticalAnchor(y, topY, maxY)
            moveLocalPreview(-localVideoView.width * 4 / 5, y.coerceIn(topY, maxY))
            return
        }
        if (x > rootContainer.width - localVideoView.width / 2) {
            previewStashedSide = 1
            setPreviewVerticalAnchor(y, topY, maxY)
            moveLocalPreview(rootContainer.width - localVideoView.width / 5, y.coerceIn(topY, maxY))
            return
        }
        val left = (16 * density).toInt()
        val corners = listOf(left to topY, maxX to topY, left to maxY, maxX to maxY)
        val nearest = corners.minByOrNull { (cx, cy) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) } ?: return
        previewBottomAnchored = nearest.second == maxY
        previewTopAnchored = nearest.second == topY && !previewBottomAnchored
        moveLocalPreview(nearest.first, nearest.second)
    }

    private fun setPreviewVerticalAnchor(y: Int, topY: Int, bottomY: Int) {
        previewBottomAnchored = y - topY >= bottomY - y
        previewTopAnchored = !previewBottomAnchored
    }

    private fun areInCallOverlaysVisible(): Boolean =
        (currentUiState as? UiState.InCall)?.let { !it.isInPictureInPicture && areInCallControlsVisible } == true

    private fun localPreviewTopY(): Int {
        val density = resources.displayMetrics.density
        return ((if (areInCallOverlaysVisible()) 96 else 44) * density).toInt()
    }

    private fun localPreviewBottomY(): Int {
        if (rootContainer.height == 0 || localVideoView.height == 0) return 0
        val density = resources.displayMetrics.density
        val safeTop = localPreviewTopY()
        val dockVisible = areInCallOverlaysVisible()
        val bottomClearance = if (dockVisible) {
            val dockParams = controlsLayout.layoutParams as? FrameLayout.LayoutParams
            val dockHeight = controlsLayout.height.takeIf { it > 0 } ?: (50 * density).toInt()
            val dockBottomMargin = dockParams?.bottomMargin ?: (36 * density).toInt()
            dockBottomMargin + dockHeight + (12 * density).toInt()
        } else {
            (16 * density).toInt()
        }
        return (rootContainer.height - localVideoView.height - bottomClearance).coerceAtLeast(safeTop)
    }

    private fun updateAnchoredPreviewPosition() {
        if ((!previewTopAnchored && !previewBottomAnchored) || !::localVideoView.isInitialized || rootContainer.width == 0) return
        val params = localVideoView.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetTop = if (previewBottomAnchored) localPreviewBottomY() else localPreviewTopY()
        animateLocalPreviewTop(params.topMargin, targetTop)
    }

    private fun animateLocalPreviewTop(currentTop: Int, targetTop: Int) {
        val runningAnimator = previewPositionAnimator
        if (currentTop == targetTop) {
            if (runningAnimator != null) {
                previewPositionAnimator = null
                previewPositionTargetTop = null
                runningAnimator.cancel()
            }
            return
        }
        if (previewPositionTargetTop == targetTop && runningAnimator?.isRunning == true) return
        if (runningAnimator != null) {
            previewPositionAnimator = null
            previewPositionTargetTop = null
            runningAnimator.cancel()
        }
        val animator = ValueAnimator.ofInt(currentTop, targetTop)
        animator.duration = 320L
        animator.interpolator = DecelerateInterpolator(1.5f)
        animator.addUpdateListener { animation ->
            val params = localVideoView.layoutParams as? FrameLayout.LayoutParams ?: return@addUpdateListener
            params.topMargin = animation.animatedValue as Int
            localVideoView.layoutParams = params
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (previewPositionAnimator === animator) {
                    previewPositionAnimator = null
                    previewPositionTargetTop = null
                }
            }

            override fun onAnimationCancel(animation: Animator) {
                if (previewPositionAnimator === animator) {
                    previewPositionAnimator = null
                    previewPositionTargetTop = null
                }
            }
        })
        previewPositionAnimator = animator
        previewPositionTargetTop = targetTop
        animator.start()
    }

    private fun restoreLocalPreview() {
        val density = resources.displayMetrics.density
        val maxX = (rootContainer.width - localVideoView.width - 16 * density).toInt().coerceAtLeast(0)
        moveLocalPreview(if (previewStashedSide < 0) (16 * density).toInt() else maxX, localPreviewTopY())
        previewStashedSide = 0
        previewTopAnchored = true
        previewBottomAnchored = false
    }

    private fun toggleVideoFocus() {
        val state = currentUiState as? UiState.InCall ?: return
        if (!state.isVideo || state.isCameraOff) return
        isLocalVideoExpanded = !isLocalVideoExpanded
        applyVideoFocusLayout()
    }

    private fun applyVideoFocusLayout() {
        if (!::remoteVideoView.isInitialized || !::localVideoView.isInitialized) return
        // Keep both SurfaceView surfaces at their original sizes and stack order.
        // Resizing SurfaceViewRenderer while also changing media-overlay z-order can
        // leave stale/black compositor regions on some devices. Swap which track each
        // fixed surface renders instead.
        val engine = webRtcEngine
        if (isLocalVideoExpanded) {
            engine?.attachLocalSink(remoteVideoView)
            engine?.attachRemoteSink(localVideoView)
        } else {
            engine?.attachLocalSink(localVideoView)
            engine?.attachRemoteSink(remoteVideoView)
        }
        if (::remoteVideoPausedOverlay.isInitialized && remoteVideoPausedOverlay.visibility == View.VISIBLE) {
            applyRemoteOverlayLayout(isLocalVideoExpanded)
            remoteVideoPausedOverlay.bringToFront()
        }
        llStatusIndicators.bringToFront()
        tvCallTimer.bringToFront()
        ivRemoteMuteIndicator.bringToFront()
        controlsLayout.bringToFront()
        btnServerSettings.bringToFront()
    }

    private fun attachVideoSinks(engine: IWebRtcEngine) {
        if (isLocalVideoExpanded) {
            engine.attachLocalSink(remoteVideoView)
            engine.attachRemoteSink(localVideoView)
        } else {
            engine.attachLocalSink(localVideoView)
            engine.attachRemoteSink(remoteVideoView)
        }
    }

    private fun applyRemoteOverlayLayout(isMini: Boolean) {
        val params = remoteVideoPausedOverlay.layoutParams as FrameLayout.LayoutParams
        val density = resources.displayMetrics.density
        if (isMini) {
            params.width = (110 * density).toInt()
            params.height = (165 * density).toInt()
            params.gravity = Gravity.TOP or Gravity.END
            params.setMargins(0, (84 * density).toInt(), (16 * density).toInt(), 0)
            remoteVideoPausedOverlay.setPadding(0, 0, 0, 0)
        } else {
            params.width = FrameLayout.LayoutParams.MATCH_PARENT
            params.height = FrameLayout.LayoutParams.MATCH_PARENT
            params.gravity = Gravity.CENTER
            params.setMargins(0, 0, 0, 0)
            val padding = (32 * density).toInt()
            remoteVideoPausedOverlay.setPadding(padding, padding, padding, padding)
        }
        remoteVideoPausedOverlay.layoutParams = params
    }

    private fun initVideoRenderers() {
        val base = CallService.activeEglBase ?: EglBase.create()
        eglBase = base
        localVideoView.init(base.eglBaseContext, null)
        remoteVideoView.init(base.eglBaseContext, null)
        // The local preview is the small top-right tile in the normal layout.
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
            val isPermanent = needed.any { !ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
            setUiState(UiState.PermissionRequired(needed, isPermanentlyDenied = isPermanent))
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            onPermissionsReady()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val denied = permissions.filterIndexed { index, _ -> grantResults.getOrNull(index) != PackageManager.PERMISSION_GRANTED }
        if (denied.isNotEmpty()) {
            val isPermanent = denied.any { !ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
            setUiState(UiState.PermissionRequired(denied, isPermanentlyDenied = isPermanent))
        } else {
            onPermissionsReady()
        }
    }

    private fun onPermissionsReady() {
        if (!pairingManager.isPairedAndLocked()) {
            showPairingUi()
            return
        }

        if (!storage.isServerApproved()) {
            val pendingCode = storage.getPendingApprovalCode() ?: ""
            setUiState(UiState.Pairing.AwaitingApproval(pendingCode))
            tvAwaitingApproval.text = "Waiting for terminal approval (directvc approve $pendingCode)… Retrying in 4s"
            startCallFlow()
            scheduleApprovalCheck()
            return
        }

        // Section 3.1 & Phase 15.1 Gap 1: Reattach to existing active call rather than destroying it
        val existingEngine = CallService.activeEngine
        if (existingEngine != null && !existingEngine.isClosed) {
            webRtcEngine = existingEngine
            attachVideoSinks(existingEngine)
            sessionRouter = CallService.activeSessionRouter as? SessionRouter
            signalingClient = CallService.activeSignalingClient as? SignalingClient
            callStateMachine.transitionTo(CallState.CONNECTED)
            setUiState(UiState.InCall(
                isVideo = existingEngine.isVideoSupported,
                isMicMuted = isMicMuted,
                isCameraOff = isCameraOff,
                isScreenSharing = isScreenSharing,
                isRemoteCameraOff = !peerCameraOn,
                isRemoteMicMuted = isPeerMicMuted,
                audioDevice = audioRouter.currentRoute
            ))
            startStatsLogging()
            return
        }

        startCallFlow()
    }

    private fun setUiState(newState: UiState) {
        runOnUiThread {
            // Call-scoped proximity sensor: Active ONLY during InCall
            val wasInCall = currentUiState is UiState.InCall
            val isInCall = newState is UiState.InCall
            if (isInCall && !wasInCall) {
                audioRouter.startProximitySensor()
            } else if (!isInCall && wasInCall) {
                audioRouter.stopProximitySensor()
            }

            currentUiState = newState
            render(newState)
        }
    }

    private fun standbyState(
        isPeerOnline: Boolean,
        peerLabel: String = if (isPeerOnline) "User is Online" else "Waiting for User…",
        substatus: String = if (isPeerOnline) "Ready for a new direct call." else "DirectVC will notify when User opens the app."
    ) = UiState.Standby(
        peerLabel = peerLabel,
        substatus = if (isPeerOnline && storage.getCallAttemptId() != null) {
            "Previous call was interrupted. Rejoin to start a fresh secure session."
        } else substatus,
        isPeerOnline = isPeerOnline,
        actionText = if (storage.getCallAttemptId() != null) "Rejoin" else "Start Call",
        onStartCall = { sendCallRequest() }
    )

    private fun updatePresenceDots(serverConnected: Boolean, peerOnline: Boolean) {
        runOnUiThread {
            isPeerOnline = peerOnline
            viewDotServer.setBackgroundResource(
                if (serverConnected) R.drawable.bg_dot_green else R.drawable.bg_dot_red
            )
            viewDotPeer.setBackgroundResource(
                if (peerOnline) R.drawable.bg_dot_green else R.drawable.bg_dot_red
            )
        }
    }

    private fun formatEightDigitCode(raw: String): String {
        val clean = raw.filter { it.isDigit() }
        return if (clean.length == 8) "${clean.take(4)}  ${clean.drop(4)}" else raw
    }

    private fun renderRemoteVideoOverlay(state: UiState.InCall) {
        val message = when {
            state.isRemoteOnHold -> "Call on Hold"
            state.isRemoteCameraOff -> "Camera Off"
            state.isRemoteVideoPaused -> "Peer's Video Paused"
            else -> null
        }
        if (message == null) {
            remoteVideoPausedOverlay.visibility = View.GONE
            tvRemotePausedTitle.visibility = View.GONE
            tvRemotePausedSubtext.visibility = View.GONE
            return
        }

        remoteVideoPausedOverlay.visibility = View.VISIBLE
        tvPausedAvatarInitial.text = "U"
        tvRemotePausedTitle.text = message
        tvRemotePausedTitle.visibility = View.VISIBLE
        tvRemotePausedSubtext.visibility = View.GONE
        applyRemoteOverlayLayout(isLocalVideoExpanded)
    }

    private fun render(state: UiState) {
        val isInCall = state is UiState.InCall
        val isPip = isInCall && (state as UiState.InCall).isInPictureInPicture

        // 1. Canvas background & Settings icon tint
        if (isInCall) {
            rootContainer.setBackgroundColor(0xFF000000.toInt())
            btnServerSettings.setColorFilter(0xFFFFFFFF.toInt())
        } else {
            rootContainer.setBackgroundResource(R.color.bg_canvas)
            btnServerSettings.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
        }

        // 2. Persistent Top Bars
        llStatusIndicators.visibility = if (isPip) View.GONE else View.VISIBLE
        tvScreenShareIndicator.visibility = if (isInCall && (state as UiState.InCall).isScreenSharing && !isPip) View.VISIBLE else View.GONE

        // 3. Reset In-Call Controls when leaving active call
        if (!isInCall) {
            cancelControlsAutoHide()
            areInCallControlsVisible = true
            controlsLayout.alpha = 1f
            controlsLayout.visibility = View.GONE
            btnServerSettings.alpha = 1f
            tvCallTimer.visibility = View.GONE
            ivRemoteMuteIndicator.visibility = View.GONE
            pbNetworkDrop.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            isLocalVideoExpanded = false
            applyRemoteOverlayLayout(false)
            tvReconnectingBanner.visibility = View.GONE
            tvCallEndedDuration.visibility = View.GONE
        }

        when (state) {
            is UiState.PermissionRequired -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.GONE
                peerAvatarContainer.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE

                ivStatusIcon.visibility = View.VISIBLE
                ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
                tvWaitingText.text = "Permissions Required"
                tvWaitingSubtext.text = if (state.isPermanentlyDenied) {
                    "Camera and Microphone permissions were permanently denied. Please grant them in System Settings to make calls."
                } else {
                    "DirectVC requires camera and microphone permissions for direct hardware-accelerated video calls."
                }

                btnStateAction.visibility = View.VISIBLE
                btnStateAction.text = if (state.isPermanentlyDenied) "Open Settings" else "Grant Permissions"
                btnStateAction.setOnClickListener {
                    if (state.isPermanentlyDenied) {
                        try {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", packageName, null)
                            }
                            startActivity(intent)
                        } catch (_: Throwable) {}
                    } else {
                        checkPermissionsAndStart()
                    }
                }
            }

            is UiState.Pairing.EnterAddress -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_red)
                tvPeerAvatarInitial.text = "U"

                tvWaitingText.text = "DirectVC Setup"
                tvWaitingSubtext.text = "Connect with User using hardware-accelerated encrypted P2P."

                pairingContainer.visibility = View.VISIBLE
                btnStartPairing.visibility = View.VISIBLE
                tvPairingCode.visibility = View.GONE
                tvPairingInstructions.visibility = View.GONE
                pairingActions.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                tvAwaitingApproval.visibility = View.GONE
            }

            UiState.Pairing.Connecting,
            UiState.Pairing.WaitingForPeer,
            UiState.Pairing.ExchangingCodes,
            UiState.Pairing.Confirming,
            UiState.Pairing.WindowClosed,
            UiState.Pairing.ServerUnreachable -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)
                tvPeerAvatarInitial.text = "U"

                pbConnecting.visibility = if (state == UiState.Pairing.WindowClosed) View.GONE else View.VISIBLE
                val (title, message) = when (state) {
                    UiState.Pairing.WaitingForPeer -> "Waiting for the Other Phone…" to
                        "Connected to server. Open the app on the other phone and start pairing."
                    UiState.Pairing.ExchangingCodes -> "Verifying Peer…" to
                        "Exchanging verification codes with the other phone."
                    UiState.Pairing.Confirming -> "Waiting for Peer Confirmation…" to
                        "You confirmed the code. The other phone must also tap Match."
                    UiState.Pairing.WindowClosed -> "Pairing Is Closed" to
                        "Run directvc pair on the server, then tap Try Pairing Again."
                    UiState.Pairing.ServerUnreachable -> "Unable to Connect to Server" to
                        "Check the server address and your connection. Retrying…"
                    else -> "Connecting to Server…" to "Joining the pairing room…"
                }
                tvWaitingText.text = title
                tvWaitingSubtext.text = message
                if (state == UiState.Pairing.WindowClosed) {
                    btnStateAction.visibility = View.VISIBLE
                    btnStateAction.text = "Try Pairing Again"
                    btnStateAction.setOnClickListener { startPairingFlow() }
                }

                pairingContainer.visibility = View.VISIBLE
                btnStartPairing.visibility = View.GONE
                tvPairingCode.visibility = View.GONE
                tvPairingInstructions.visibility = View.GONE
                pairingActions.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                tvAwaitingApproval.visibility = View.GONE
            }

            is UiState.Pairing.CompareCode -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)
                tvPeerAvatarInitial.text = "U"

                tvWaitingText.text = "Verify Security Code"
                tvWaitingSubtext.text = "Ensure this 8-digit code matches the code on User's phone."

                pairingContainer.visibility = View.VISIBLE
                btnStartPairing.visibility = View.GONE
                tvPairingCode.visibility = View.VISIBLE
                tvPairingCode.text = formatEightDigitCode(state.code)
                tvPairingInstructions.visibility = View.VISIBLE
                pairingActions.visibility = View.VISIBLE
                terminalApprovalCard.visibility = View.GONE
                tvAwaitingApproval.visibility = View.GONE
            }

            is UiState.Pairing.AwaitingApproval -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.VISIBLE
                btnStateAction.text = "Check Server Approval"
                btnStateAction.setOnClickListener {
                    cancelApprovalCheck()
                    tvAwaitingApproval.text = "Checking server approval…"
                    signalingClient?.connect()
                }
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)
                tvPeerAvatarInitial.text = "U"

                val hasCode = state.code.matches(Regex("[0-9]{8}"))
                tvWaitingText.text = if (hasCode) "Codes Matched!" else "Awaiting Server Approval"
                tvWaitingSubtext.text = if (hasCode) "Both phones confirmed. Run the approval command on your server."
                    else "This device has a pinned peer. Check pending pairing on the server with directvc pending."

                pairingContainer.visibility = View.VISIBLE
                btnStartPairing.visibility = View.GONE
                tvPairingCode.visibility = View.GONE
                tvPairingInstructions.visibility = View.GONE
                pairingActions.visibility = View.GONE

                terminalApprovalCard.visibility = if (hasCode) View.VISIBLE else View.GONE
                tvApprovalCommand.text = if (hasCode) "directvc approve ${state.code}" else ""
                tvAwaitingApproval.visibility = View.VISIBLE
                tvAwaitingApproval.text = "Awaiting Server Confirmation (directvc approve)…"
            }

            is UiState.Pairing.Failed -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                peerAvatarContainer.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE

                ivStatusIcon.visibility = View.VISIBLE
                ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
                tvWaitingText.text = "Pairing Failed"
                tvWaitingSubtext.text = state.reason

                btnStateAction.visibility = View.VISIBLE
                btnStateAction.text = "Try Pairing Again"
                btnStateAction.setOnClickListener {
                    setUiState(UiState.Pairing.EnterAddress)
                }
            }

            is UiState.ConnectingToServer -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)
                tvPeerAvatarInitial.text = "U"

                pbConnecting.visibility = View.VISIBLE
                tvWaitingText.text = "Connecting to Server…"
                tvWaitingSubtext.text = if (state.retryCount > 0) {
                    "Server unreachable. Retrying in ${state.retryCount}s…"
                } else {
                    "Authenticating with Azure signaling server…"
                }
            }

            is UiState.Standby -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(
                    if (state.isPeerOnline) R.drawable.bg_presence_badge_green else R.drawable.bg_presence_badge_red
                )
                tvPeerAvatarInitial.text = state.peerLabel.firstOrNull()?.uppercase() ?: "U"

                tvWaitingText.text = if (state.isPeerOnline) "User is Online" else state.peerLabel
                tvWaitingSubtext.text = if (state.isPeerOnline) {
                    state.substatus
                } else {
                    state.substatus
                }

                btnStartCall.visibility = if (state.isPeerOnline) View.VISIBLE else View.GONE
                btnStartCall.text = state.actionText
                btnStartCall.setOnClickListener { state.onStartCall() }
                incomingCallActions.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
            }

            is UiState.OutgoingCall -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_green)
                tvPeerAvatarInitial.text = state.peerName.firstOrNull()?.uppercase() ?: "U"

                tvWaitingText.text = "Calling ${state.peerName}…"
                tvWaitingSubtext.text = "Waiting for ${state.peerName} to accept…"

                btnStartCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                renderActiveCallEndButton()
            }

            is UiState.IncomingCall -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_green)
                tvPeerAvatarInitial.text = state.peerName.firstOrNull()?.uppercase() ?: "U"

                tvWaitingText.text = "${state.peerName} is Calling"
                tvWaitingSubtext.text = "Incoming encrypted 1080p video call"

                btnStartCall.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                incomingCallActions.visibility = View.VISIBLE
                btnAcceptCall.setOnClickListener { state.onAccept() }
                btnDeclineCall.setOnClickListener { state.onDecline() }
            }

            is UiState.Connecting -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                btnStateAction.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                renderActiveCallEndButton()
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)
                tvPeerAvatarInitial.text = "U"

                pbConnecting.visibility = View.VISIBLE
                tvWaitingText.text = "Connecting to Peer…"
                tvWaitingSubtext.text = state.stepMessage
            }

            is UiState.InCall -> {
                waitingLayout.visibility = View.GONE

                if (state.isInPictureInPicture) {
                    isLocalVideoExpanded = false
                    applyVideoFocusLayout()
                    cancelControlsAutoHide()
                    controlsLayout.visibility = View.GONE
                    renderActiveCallEndButton()
                    localVideoView.visibility = View.GONE
                    tvReconnectingBanner.visibility = View.GONE
                    pbNetworkDrop.visibility = View.GONE
                    tvCallTimer.visibility = View.GONE
                    llStatusIndicators.visibility = View.GONE
                    btnServerSettings.visibility = View.GONE
                    remoteVideoView.visibility = View.VISIBLE
                    renderRemoteVideoOverlay(state)
                    renderInCallChromeVisibility()
                    return
                }

                renderInCallChromeVisibility()
                pbNetworkDrop.visibility = if (state.isReconnecting) View.VISIBLE else View.GONE
                tvReconnectingBanner.visibility = if (state.isReconnecting) View.VISIBLE else View.GONE

                remoteVideoView.visibility = if (state.isVideo) View.VISIBLE else View.GONE
                localVideoView.visibility = if (state.isVideo && !state.isCameraOff) View.VISIBLE else View.GONE
                applyVideoFocusLayout()

                renderRemoteVideoOverlay(state)

                if (!areInCallControlsVisible) {
                    controlsLayout.visibility = View.GONE
                    btnServerSettings.visibility = View.GONE
                } else {
                    controlsLayout.visibility = View.VISIBLE
                    controlsLayout.alpha = 1f
                    btnServerSettings.visibility = View.VISIBLE
                    btnServerSettings.alpha = 1f
                    scheduleControlsAutoHide()
                }
                renderActiveCallEndButton()

                if (state.isMicMuted) {
                    btnMute.setImageResource(R.drawable.ic_mic_off)
                    btnMute.setBackgroundResource(R.drawable.bg_segmented_active)
                    btnMute.setColorFilter(0xFFFFFFFF.toInt())
                } else {
                    btnMute.setImageResource(R.drawable.ic_mic_on)
                    btnMute.setBackgroundResource(R.drawable.bg_call_button)
                    btnMute.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
                }

                if (state.isCameraOff) {
                    btnCameraToggle.setImageResource(R.drawable.ic_camera_off)
                    btnCameraToggle.setBackgroundResource(R.drawable.bg_segmented_active)
                    btnCameraToggle.setColorFilter(0xFFFFFFFF.toInt())
                } else {
                    btnCameraToggle.setImageResource(R.drawable.ic_camera_on)
                    btnCameraToggle.setBackgroundResource(R.drawable.bg_call_button)
                    btnCameraToggle.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
                }

                if (state.isScreenSharing) {
                    btnScreenShare.setImageResource(R.drawable.ic_screen_share)
                    btnScreenShare.setBackgroundResource(R.drawable.bg_start_call_green)
                    btnScreenShare.setColorFilter(0xFFFFFFFF.toInt())
                } else {
                    btnScreenShare.setImageResource(R.drawable.ic_screen_share)
                    btnScreenShare.setBackgroundResource(R.drawable.bg_call_button)
                    btnScreenShare.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
                }
            }

            is UiState.CallEnded -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE
                ivStatusIcon.visibility = View.GONE

                peerAvatarContainer.visibility = View.VISIBLE
                peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_red)
                tvPeerAvatarInitial.text = "U"

                tvWaitingText.text = state.title
                tvWaitingSubtext.text = state.substatus

                if (state.durationText != null) {
                    tvCallEndedDuration.visibility = View.VISIBLE
                    tvCallEndedDuration.text = "Duration: ${state.durationText} • User"
                } else {
                    tvCallEndedDuration.visibility = View.GONE
                }

                btnStateAction.visibility = View.VISIBLE
                btnStateAction.text = "Return to Standby"
                btnStateAction.setOnClickListener { state.onRejoin() }
            }

            is UiState.Error -> {
                waitingLayout.visibility = View.VISIBLE
                btnServerSettings.visibility = View.VISIBLE
                peerAvatarContainer.visibility = View.GONE
                pairingContainer.visibility = View.GONE
                terminalApprovalCard.visibility = View.GONE
                pbConnecting.visibility = View.GONE
                btnStartCall.visibility = View.GONE
                incomingCallActions.visibility = View.GONE
                btnCancelOutgoingCall.visibility = View.GONE

                ivStatusIcon.visibility = View.VISIBLE
                ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
                tvWaitingText.text = state.title
                tvWaitingSubtext.text = state.message

                btnStateAction.visibility = View.VISIBLE
                btnStateAction.text = state.actionText
                btnStateAction.setOnClickListener { state.onAction() }
            }
        }
    }

    private fun setupBackPressAndPip() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Priority 1: Close Developer Diagnostics Overlay
                if (diagnosticsContainer.visibility == View.VISIBLE) {
                    toggleDiagnosticsOverlay(show = false)
                    return
                }

                // Priority 2: Dismiss Settings Bottom Sheet
                if (settingsModalBackdrop.visibility == View.VISIBLE) {
                    hideSettingsBottomSheet()
                    return
                }

                // Priority 3: Dismiss Legacy Settings Dialog (if any)
                if (currentSettingsDialog?.isShowing == true) {
                    currentSettingsDialog?.dismiss()
                    return
                }

                // Priority 3: Active Call -> Enter Picture-in-Picture
                if (currentUiState is UiState.InCall) {
                    val inCall = currentUiState as UiState.InCall
                    if (!inCall.isScreenSharing) {
                        enterCallPictureInPicture()
                    } else {
                        moveTaskToBack(true)
                    }
                    return
                }

                // Priority 4: Outgoing Call Ringing -> Cancel Call
                if (currentUiState is UiState.OutgoingCall) {
                    (currentUiState as UiState.OutgoingCall).onCancel()
                    return
                }

                // Priority 5: Incoming Call Ringing -> Decline Call
                if (currentUiState is UiState.IncomingCall) {
                    (currentUiState as UiState.IncomingCall).onDecline()
                    return
                }

                // Priority 6: Pairing Steps in Progress -> Return to Step 1
                if (currentUiState is UiState.Pairing && currentUiState != UiState.Pairing.EnterAddress) {
                    cancelApprovalCheck()
                    signalingClient?.disconnect()
                    setUiState(UiState.Pairing.EnterAddress)
                    return
                }

                // Priority 7: Standby, Permissions, or Idle -> Minimize to Home
                moveTaskToBack(true)
            }
        })
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (currentUiState is UiState.InCall) {
            val inCall = currentUiState as UiState.InCall
            if (!inCall.isScreenSharing) {
                enterCallPictureInPicture()
            }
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
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            localMediaPolicy.cameraForegroundAllowed = pm?.isInteractive != false
            applyLocalMediaPolicy()
        }
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(isInPictureInPicture = isInPictureInPictureMode))
        }
    }

    private fun setupDiagnosticsControls() {
        btnDiagCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("DirectVC Diagnostics", tvDiagText.text)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        btnDiagShare.setOnClickListener {
            val logFile = com.directvc.log.DeviceLog.exportLogsForSharing(this)
            if (logFile != null) {
                val contentUri = androidx.core.content.FileProvider.getUriForFile(
                    this,
                    "${packageName}.fileprovider",
                    logFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Share DirectVC Diagnostics"))
            }
        }

        btnDiagClose.setOnClickListener {
            toggleDiagnosticsOverlay(show = false)
        }
    }

    private fun toggleDiagnosticsOverlay(show: Boolean) {
        diagnosticsContainer.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            diagTicker = object : Runnable {
                override fun run() {
                    if (diagnosticsContainer.visibility == View.VISIBLE) {
                        tvDiagText.text = CallDiagnosticsCollector.formatTelemetryText(CallDiagnosticsCollector.latestSnapshot)
                        mainHandler.postDelayed(this, 1000L)
                    }
                }
            }
            mainHandler.post(diagTicker!!)
        } else {
            diagTicker?.let { mainHandler.removeCallbacks(it) }
            diagTicker = null
        }
    }

    private fun showServerSettingsDialog() {
        val isInCall = currentUiState is UiState.InCall
        if (isInCall) {
            settingsInCallSection.visibility = View.VISIBLE
            settingsStandbySection.visibility = View.GONE
            updateSheetAudioRoutingUI()
            updateNetworkAdvisoryUI(networkHealthEvaluator.currentState)
        } else {
            settingsInCallSection.visibility = View.GONE
            settingsStandbySection.visibility = View.VISIBLE

            val isPaired = pairingManager.isPairedAndLocked()
            val pinnedKey = storage.getPinnedPeerKey()
            val fingerprint = if (pinnedKey != null) {
                CryptoUtils.toBase64Url(pinnedKey).take(12) + "…"
            } else "None"

            tvSheetPairedTitle.text = if (isPaired) "Paired with User" else "Unpaired"
            tvSheetPairedKey.text = if (isPaired) "Key: $fingerprint" else "No peer key pinned"
            tvSheetAvatarInitial.text = if (isPaired) "U" else "○"

            inputSheetServerUrl.setText(storage.getServerUrl())
            dividerSheetDanger.visibility = if (isPaired) View.VISIBLE else View.GONE
            btnSheetResetPairing.visibility = if (isPaired) View.VISIBLE else View.GONE

            val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
            val standbyState = if (startingBitrate >= 2_500_000) {
                com.directvc.media.NetworkAdvisoryState.GREEN
            } else {
                com.directvc.media.NetworkAdvisoryState.YELLOW
            }
            updateNetworkAdvisoryUI(standbyState)
        }

        updateSheetVideoQualityUI()
        drawerSheetVideoQuality.visibility = View.GONE

        settingsModalBackdrop.visibility = View.VISIBLE
        settingsModalSheet.translationY = 600f
        settingsModalSheet.animate().translationY(0f).setDuration(250).start()
    }

    private fun setVideoQualityFromSheet(is1080p: Boolean) {
        storage.setHdVideoEnabled(is1080p)
        updateSheetVideoQualityUI()
        if (dataChannelController.isDataChannelOpen()) {
            dataChannelController.sendQualityPreference(is1080p)
        }
        evaluateVideoQualityMode()
    }

    private fun updateSheetVideoQualityUI() {
        val is1080p = storage.isHdVideoEnabled()
        tvSheetQualityCurrent.text = if (is1080p) "FHD" else "HD"

        if (is1080p) {
            btnBoxQualityFhd.setBackgroundResource(R.drawable.bg_quality_box_active)
            btnBoxQualityFhd.setTextColor(ContextCompat.getColor(this, R.color.white))
            btnBoxQualityHd.setBackgroundResource(R.drawable.bg_quality_box_inactive)
            btnBoxQualityHd.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            btnBoxQualityHd.setBackgroundResource(R.drawable.bg_quality_box_active)
            btnBoxQualityHd.setTextColor(ContextCompat.getColor(this, R.color.white))
            btnBoxQualityFhd.setBackgroundResource(R.drawable.bg_quality_box_inactive)
            btnBoxQualityFhd.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun evaluateVideoQualityMode() {
        val localHd = storage.isHdVideoEnabled()
        val effective1080p = localHd && remoteHdEnabled
        if (effective1080p != currentEffective1080p) {
            currentEffective1080p = effective1080p
            webRtcEngine?.setVideoQualityMode(effective1080p)
        }
    }

    private fun updateNetworkAdvisoryUI(state: com.directvc.media.NetworkAdvisoryState) {
        val dotRes = when (state) {
            com.directvc.media.NetworkAdvisoryState.RED -> R.drawable.bg_dot_advisory_red
            com.directvc.media.NetworkAdvisoryState.YELLOW -> R.drawable.bg_dot_advisory_yellow
            com.directvc.media.NetworkAdvisoryState.GREEN -> R.drawable.bg_dot_advisory_green
            com.directvc.media.NetworkAdvisoryState.DARK_GREEN -> R.drawable.bg_dot_advisory_dark_green
        }
        viewNetworkAdvisoryDot.setBackgroundResource(dotRes)
    }

    private fun hideSettingsBottomSheet() {
        if (settingsModalBackdrop.visibility != View.VISIBLE) return
        drawerSheetVideoQuality.visibility = View.GONE
        settingsModalSheet.animate().translationY(settingsModalSheet.height.toFloat().coerceAtLeast(600f))
            .setDuration(200)
            .withEndAction {
                settingsModalBackdrop.visibility = View.GONE
            }.start()
    }

    private fun setAudioRouteFromSheet(device: UiState.AudioDevice) {
        if (device == UiState.AudioDevice.BLUETOOTH && !audioRouter.isBluetoothConnected()) {
            return
        }
        audioRouter.setAudioDevice(device)
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(audioDevice = device))
        }
        updateSheetAudioRoutingUI()
    }

    private fun updateSheetAudioRoutingUI() {
        val current = audioRouter.currentRoute
        val btAvailable = audioRouter.isBluetoothConnected()

        fun applyStyle(btn: Button, active: Boolean, enabled: Boolean = true) {
            btn.isEnabled = enabled
            if (active) {
                btn.setBackgroundResource(R.drawable.bg_segmented_active)
                btn.setTextColor(0xFFFFFFFF.toInt())
            } else {
                btn.setBackgroundResource(R.drawable.bg_segmented_inactive)
                btn.setTextColor(if (enabled) ContextCompat.getColor(this, R.color.text_secondary) else 0x6671717A)
            }
        }

        applyStyle(btnSheetAudioSpeaker, current == UiState.AudioDevice.SPEAKER)
        applyStyle(btnSheetAudioEarpiece, current == UiState.AudioDevice.EARPIECE)
        applyStyle(btnSheetAudioBluetooth, current == UiState.AudioDevice.BLUETOOTH, btAvailable)
    }

    private fun saveServerUrlFromSheet() {
        val newUrl = inputSheetServerUrl.text.toString().trim()
        if (ServerAddress.isValid(newUrl)) {
            storage.setServerUrl(newUrl)
            signalingClient?.disconnect()
            hideSettingsBottomSheet()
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
                setUiState(standbyState(isPeerOnline = false))
            }
        }
    }

    private fun selectNextAudioDevice() {
        val next = audioRouter.selectNextAudioDevice()
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(audioDevice = next))
        }
    }

    private fun showErrorState(title: String, subtitle: String, actionText: String, onAction: () -> Unit) {
        setUiState(UiState.Error(title, subtitle, actionText, onAction))
    }

    private fun showPairingUi() {
        cancelApprovalCheck()
        setUiState(UiState.Pairing.EnterAddress)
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
        cancelApprovalCheck()
        requestBatteryOptimizationExemptionIfNeeded()
        if (!ensureIdentityKeyOrHandleMissing()) return

        if (pairingManager.isPairedAndLocked()) {
            if (!storage.isServerApproved()) {
                pairingManager.resetPairing()
            } else {
                requestResetWithScreenLock()
                return
            }
        }

        val serverUrl = storage.getServerUrl()
        if (!ServerAddress.isValid(serverUrl)) {
            showServerSettingsDialog()
            return
        }

        setUiState(UiState.Pairing.Connecting)
        signalingClient?.disconnect()
        signalingClient = SignalingClient(
            serverUrl,
            identitySigner,
            mode = "pair",
            listener = this
        )
        signalingClient?.connect()
    }

    private fun onMatchClicked() {
        val confirmPayload = pairingManager.userConfirmedMatch()
        signalingClient?.sendPairConfirm(
            confirmPayload.keys,
            confirmPayload.nonces,
            confirmPayload.sig
        )
        setUiState(pairingConnectionController.onLocalMatchConfirmed())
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
            "Confirm screen lock to reset. Both phones must reset their pairing to pair again."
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
        cancelApprovalCheck()
        com.directvc.log.DeviceLog.reset()
        pairingManager.resetIdentityAndPairing()
        identitySigner.createKeyIfNeeded()
        showPairingUi()
        com.directvc.log.DeviceLog.logStateChange("IDENTITY", "RESET", "Local identity and pairing reset. Peer must also reset.")
    }

    private fun startCallFlow() {
        closeWebRtcEngine()
        if (::recoveryCoordinator.isInitialized) {
            recoveryCoordinator.pendingRecoveryPayloads.clear()
        }
        if (!ensureIdentityKeyOrHandleMissing()) return
        val serverUrl = storage.getServerUrl()
        if (!ServerAddress.isValid(serverUrl)) {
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

        if (currentUiState !is UiState.Pairing.AwaitingApproval) {
            setUiState(UiState.Connecting("Connecting to server…"))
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
        sessionRouter?.reset()
        resetIceCandidateCounts()
        localMediaPolicy.bandwidthPaused = false
        val sdpErrorHandler: (String) -> Unit = { errorMsg ->
            runOnUiThread {
                com.directvc.log.DeviceLog.logError("SDP", errorMsg)
                if (callStateMachine.currentState == CallState.HANDSHAKE ||
                    callStateMachine.currentState == CallState.CONNECTING) {
                    terminateCallLocally(showEnded = false)
                    showErrorState("Call Setup Failed", errorMsg, "Try Again") {
                        startCallFlow()
                    }
                }
            }
        }

        val router = SessionRouter(
            localSigner = identitySigner,
            pinnedPeerPublicKey = pinnedKey,
            listener = object : SessionRouterListener {
                override fun sendRelayMessage(json: JSONObject) {
                    recoveryCoordinator.sendRelayOrRecoveryPayload(json)
                }

                override fun sendTerminalMessage(json: JSONObject) {
                    recoveryCoordinator.sendTerminalPayload(json)
                }

                override fun onEndCallReceived() {
                    this@MainActivity.onEndCallReceived()
                }

                override fun onCreateOffer(gen: Int, isIceRestart: Boolean, onSdpReady: (String) -> Unit) {
                    val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
                    val engine = webRtcEngine ?: run {
                        val newEngine = webRtcEngineFactory(this@MainActivity, eglBase!!, this@MainActivity, this@MainActivity)
                        webRtcEngine = newEngine
                        attachVideoSinks(newEngine)
                        localMediaPolicy.applyTo(newEngine)
                        newEngine.createPeerConnection(true, startingBitrate)
                        dataChannelController.dataChannel = newEngine.dataChannel
                        newEngine
                    }
                    engine.createOffer(object : SdpObserverAdapter("CreateOffer", sdpErrorHandler) {
                        override fun onCreateSuccess(desc: SessionDescription) {
                            engine.setLocalDescription(desc, object : SdpObserverAdapter("SetLocalOffer", sdpErrorHandler) {
                                override fun onSetSuccess() {
                                    onSdpReady(desc.description)
                                }
                            })
                        }
                    }, isIceRestart)
                }

                override fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (String) -> Unit) {
                    val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
                    val engine = webRtcEngine ?: run {
                        val newEngine = webRtcEngineFactory(this@MainActivity, eglBase!!, this@MainActivity, this@MainActivity)
                        webRtcEngine = newEngine
                        attachVideoSinks(newEngine)
                        localMediaPolicy.applyTo(newEngine)
                        newEngine.createPeerConnection(false, startingBitrate)
                        dataChannelController.dataChannel = newEngine.dataChannel
                        newEngine
                    }
                    val sanitized = AudioConfig.enforceAudioSdp(sdp)
                    engine.setRemoteDescription(SessionDescription(SessionDescription.Type.OFFER, sanitized), object : SdpObserverAdapter("SetRemoteOffer", sdpErrorHandler) {
                        override fun onSetSuccess() {
                            engine.createAnswer(object : SdpObserverAdapter("CreateAnswer", sdpErrorHandler) {
                                override fun onCreateSuccess(desc: SessionDescription) {
                                    engine.setLocalDescription(desc, object : SdpObserverAdapter("SetLocalAnswer", sdpErrorHandler) {
                                        override fun onSetSuccess() {
                                            onAnswerReady(desc.description)
                                        }
                                    })
                                }
                            })
                        }
                    })
                }

                override fun onAnswerReceived(sdp: String, gen: Int) {
                    val sanitized = AudioConfig.enforceAudioSdp(sdp)
                    webRtcEngine?.setRemoteDescription(SessionDescription(SessionDescription.Type.ANSWER, sanitized), object : SdpObserverAdapter("SetRemoteAnswer", sdpErrorHandler) {})
                }

                override fun onIceCandidateReceived(mid: String, mline: Int, sdp: String) {
                    recordIceCandidate("REMOTE", sdp)
                    webRtcEngine?.addRemoteIceCandidate(IceCandidate(mid, mline, sdp))
                }

                override fun onEndOfCandidates() {
                    val generation = sessionRouter?.iceGeneration ?: 1
                    com.directvc.log.DeviceLog.logIceCandidateSetComplete(
                        "REMOTE", generation, iceCandidateCount(generation, "REMOTE")
                    )
                }

                override fun onSessionActivated(isOfferer: Boolean) {
                    runOnUiThread {
                        callStateMachine.transitionTo(CallState.CONNECTING)
                    }
                }

                override fun onSessionReplaced(isOfferer: Boolean) {
                    runOnUiThread {
                        closeWebRtcEngine()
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
                        terminateCallLocally(showEnded = false)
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
            }
        )

        sessionRouter = router

        recoveryCoordinator = RecoveryCoordinator(
            callStateMachine = callStateMachine,
            sessionRouter = router,
            dataChannelController = dataChannelController,
            sendDaemonRelay = { json ->
                val correlated = CallAttemptCorrelation.tag(json, activeCallAttemptId)
                val dataB64 = CryptoUtils.toBase64Url(correlated.toString().toByteArray(Charsets.UTF_8))
                signalingClient?.sendRelay(dataB64)
            },
            isDaemonAuthenticated = { signalingClient?.isAuthenticated == true },
            connectDaemon = { signalingClient?.connect() },
            disconnectDaemon = { signalingClient?.disconnect() },
            createEngine = { isOfferer ->
                val engine = webRtcEngineFactory(this@MainActivity, eglBase!!, this@MainActivity, this@MainActivity)
                webRtcEngine = engine
                attachVideoSinks(engine)
                val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
                localMediaPolicy.applyTo(engine)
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
        CallService.activeEglBase = null
        webRtcEngine?.close()
        webRtcEngine = null
        dataChannelController.close()
        remoteHdEnabled = false
        currentEffective1080p = false
    }

    // CallStateListener implementation
    override fun onStateChanged(oldState: CallState, newState: CallState, reason: String?) {
        runOnUiThread {
            if (oldState == CallState.CONNECTED && newState != CallState.CONNECTED) {
                stopStatsLogging()
                stopCallTimer()
            }
            if (newState == CallState.CONNECTED) {
                startStatsLogging()
                startCallTimer()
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
                    if (oldState == CallState.RECOVERY_FAILED) {
                        mediaWatchdog.stop()
                        thermalMonitor.stop()
                        networkMonitor.releaseAll()
                        audioRouter.abandonAudioFocus()
                        isPeerMicMuted = false
                        peerCameraOn = true
                        peerAudioPaused = false
                        peerVideoPaused = false
                        startService(Intent(this@MainActivity, CallService::class.java).apply {
                            action = CallService.ACTION_STOP_CALL
                        })
                    }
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
                    setUiState(UiState.InCall(
                        isVideo = webRtcEngine?.isVideoSupported != false,
                        isMicMuted = isMicMuted,
                        isCameraOff = isCameraOff,
                        isScreenSharing = isScreenSharing,
                        isRemoteCameraOff = !peerCameraOn,
                        isRemoteMicMuted = isPeerMicMuted,
                        audioDevice = audioRouter.currentRoute
                    ))
                }
                CallState.RECONNECTING -> {
                    mediaWatchdog.rearmAudioGrace()
                    if (currentUiState is UiState.InCall) {
                        setUiState((currentUiState as UiState.InCall).copy(isReconnecting = true))
                    }
                }
                CallState.NO_DIRECT_PATH -> {
                    terminateCallLocally(showEnded = false)
                    showErrorState("No Direct Path", "Try changing Wi-Fi / mobile network", "Try Again") {
                        startCallFlow()
                    }
                }
                CallState.TIMED_OUT -> {
                    terminateCallLocally(showEnded = false)
                    showErrorState("Timed Out", "Peer did not appear within timeout", "Try Again") {
                        startCallFlow()
                    }
                }
                CallState.CALL_ENDED -> {
                    val duration = getFormattedCallDuration()
                    stopCallTimer()
                    if (currentUiState is UiState.InCall || currentUiState is UiState.Connecting || currentUiState is UiState.OutgoingCall || currentUiState is UiState.IncomingCall) {
                        setUiState(UiState.CallEnded(durationText = duration, onRejoin = { startCallFlow() }))
                    }
                }
                else -> {}
            }
        }
    }

    // SignalingListener implementation
    override fun onConnectedToServer() {
        updatePresenceDots(serverConnected = true, peerOnline = false)
    }

    override fun onServerUnreachable(error: String) {
        updatePresenceDots(serverConnected = false, peerOnline = false)
        if (signalingClient?.mode == "pair") {
            setUiState(UiState.Pairing.ServerUnreachable)
            return // SignalingClient owns transport retries; this is not approval polling.
        }
        if (pairingConnectionController.pendingApproval() != null) {
            scheduleApprovalCheck()
            return
        }
        if (::recoveryCoordinator.isInitialized && recoveryCoordinator.onServerUnreachable(error)) {
            setUiState(UiState.ConnectingToServer(retryCount = 10, serverUrl = storage.getServerUrl()))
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
        updatePresenceDots(serverConnected = true, peerOnline = false)
        runOnUiThread {
            cancelApprovalCheck()
            val mode = signalingClient?.mode ?: return@runOnUiThread
            val pairingState = pairingConnectionController.onAuthenticated(mode)
            if (pairingState != null) {
                setUiState(pairingState)
                return@runOnUiThread
            }
            if (currentUiState is UiState.Pairing.AwaitingApproval) {
                Toast.makeText(this, "Pairing approved by server!", Toast.LENGTH_SHORT).show()
            }
            if (::recoveryCoordinator.isInitialized) {
                recoveryCoordinator.flushPendingRecoveryPayloadsIfReady()
            }
            if (signalingClient?.mode == "call" && callStateMachine.currentState in setOf(
                    CallState.WAITING_FOR_SERVER, CallState.WAITING_FOR_PEER
                )) {
                callStateMachine.transitionTo(CallState.WAITING_FOR_PEER)
                if (currentUiState !is UiState.InCall) {
                    setUiState(standbyState(isPeerOnline = false))
                }
            }
        }
    }

    override fun onPeerPresent() {
        updatePresenceDots(serverConnected = true, peerOnline = true)
        runOnUiThread {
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
            activeInvitationCallId = null
            activeIncomingCallId = null
            if (currentUiState is UiState.OutgoingCall || currentUiState is UiState.IncomingCall) {
                cancelCallInvitationTimeout()
                setUiState(standbyState(
                    isPeerOnline = false,
                    peerLabel = "User went offline",
                    substatus = "DirectVC will notify when User opens the app."
                ))
            } else if (callStateMachine.currentState == CallState.CONNECTING &&
                       webRtcEngine?.isIceConnectingOrConnected() == true) {
                // The peer may have disconnected signaling after establishing ICE.
            } else if (callStateMachine.currentState == CallState.HANDSHAKE ||
                       callStateMachine.currentState == CallState.CONNECTING) {
                sessionRouter?.reset()
                terminateCallLocally(showEnded = false)
                callStateMachine.transitionTo(CallState.WAITING_FOR_PEER, "Peer left before direct connection")
                setUiState(standbyState(
                    isPeerOnline = false,
                    peerLabel = "User went offline",
                    substatus = "DirectVC will notify when User opens the app."
                ))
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
            if (code == 4404) {
                showErrorState("Room Full", "Another active session is currently occupying the server.", "Retry") {
                    if (pairingManager.isPairedAndLocked()) startCallFlow() else startPairingFlow()
                }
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
                showErrorState("Key Not Approved", "This device is not approved by server.", "Pair Again") {
                    pairingManager.resetPairing()
                    showPairingUi()
                }
                return@runOnUiThread
            }
            showErrorState("Authentication Failed", reason, "Pair Again") {
                pairingManager.resetPairing()
                showPairingUi()
            }
        }
    }

    override fun onPairReady() {
        runOnUiThread {
            try {
                if (pairingManager.isPairedAndLocked()) {
                    pairingManager.resetPairing()
                }
                val commitBytes = pairingManager.startPairing()
                setUiState(UiState.Pairing.ExchangingCodes)
                val commitJson = JSONObject().apply {
                    put("t", "commit")
                    put("c", CryptoUtils.toBase64Url(commitBytes))
                }
                val dataB64 = CryptoUtils.toBase64Url(commitJson.toString().toByteArray(Charsets.UTF_8))
                signalingClient?.sendRelay(dataB64)
            } catch (e: Exception) {
                com.directvc.log.DeviceLog.logError("MainActivity", "PairReady: ${e.message}")
                setUiState(UiState.Pairing.Failed(e.message ?: "Pairing initialization failed"))
            }
        }
    }

    override fun onPairDone() {
        runOnUiThread {
            setUiState(pairingConnectionController.onPairingDone())
            startCallFlow()
        }
    }

    override fun onPairFailed(reason: String) {
        runOnUiThread {
            cancelApprovalCheck()
            pairingManager.abortPairing(reason)
            signalingClient?.disconnect()
            setUiState(UiState.Pairing.Failed(reason))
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

            // In-app call invitations
            when (json.optString("t")) {
                "call_request" -> handleIncomingCallRequest(json)
                "call_accepted" -> handleCallAccepted(json)
                "call_declined" -> handleCallDeclined(json)
                "call_cancelled" -> handleCallCancelled(json)
                else -> {
                    // Tier 2: Consent gating - drop unsolicited handshake/media packets in Standby
                    if (callStateMachine.currentState == CallState.HANDSHAKE ||
                        callStateMachine.currentState == CallState.CONNECTING ||
                        callStateMachine.currentState == CallState.CONNECTED ||
                        callStateMachine.currentState == CallState.RECONNECTING) {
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

    private var activeInvitationCallId: String? = null
    private var activeIncomingCallId: String? = null
    @Volatile private var activeCallAttemptId: String? = null
    private val seenInvitationIds = LinkedHashSet<String>()
    private val INVITATION_MAX_AGE_MS = 600_000L

    private fun startCallInvitationTimeout() {
        cancelCallInvitationTimeout()
        val r = Runnable {
            runOnUiThread {
                if (currentUiState is UiState.OutgoingCall) {
                    cancelOutgoingCall()
                    setUiState(standbyState(
                        peerLabel = "No Answer",
                        substatus = "Call was not answered.",
                        isPeerOnline = true
                    ))
                } else if (currentUiState is UiState.IncomingCall) {
                    activeIncomingCallId = null
                    setUiState(standbyState(
                        peerLabel = "Missed Call",
                        substatus = "Incoming call timed out.",
                        isPeerOnline = true
                    ))
                }
            }
        }
        callInvitationTimeoutRunnable = r
        mainHandler.postDelayed(r, INVITATION_TIMEOUT_MS)
    }

    private fun cancelCallInvitationTimeout() {
        callInvitationTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        callInvitationTimeoutRunnable = null
    }

    private fun setCallAttemptId(callId: String) {
        activeCallAttemptId = callId
        storage.setCallAttemptId(callId)
    }

    private fun clearCallAttemptId(expectedCallId: String? = null) {
        if (expectedCallId != null && activeCallAttemptId != expectedCallId) return
        activeCallAttemptId = null
        storage.setCallAttemptId(null)
    }

    private fun sendCallRequest() {
        startCallInvitationTimeout()
        val callId = CryptoUtils.toBase64Url(CryptoUtils.generateRandomNonce(16))
        activeInvitationCallId = callId
        setCallAttemptId(callId)
        val timestamp = System.currentTimeMillis()
        val signBytes = "DirectVC-invite-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + timestamp.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.toBase64Url(identitySigner.sign(signBytes))

        val json = JSONObject().apply {
            put("t", "call_request")
            put("call_id", callId)
            put("ts", timestamp)
            put("sig", sig)
        }
        val dataB64 = CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)
        setUiState(UiState.OutgoingCall("User", onCancel = { cancelOutgoingCall() }))
    }

    private fun cancelOutgoingCall() {
        cancelCallInvitationTimeout()
        val callId = activeInvitationCallId
        activeInvitationCallId = null
        if (callId != null) {
            clearCallAttemptId(callId)
            val timestamp = System.currentTimeMillis()
            val signBytes = "DirectVC-invite-cancel-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + timestamp.toString().toByteArray(Charsets.UTF_8)
            val sig = CryptoUtils.toBase64Url(identitySigner.sign(signBytes))

            val json = JSONObject().apply {
                put("t", "call_cancelled")
                put("call_id", callId)
                put("ts", timestamp)
                put("sig", sig)
            }
            val dataB64 = CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8))
            signalingClient?.sendRelay(dataB64)
        }
        setUiState(standbyState(isPeerOnline = true))
    }

    private fun beginAcceptedCallHandshake() {
        runOnUiThread {
            cancelCallInvitationTimeout()
            setUiState(UiState.Connecting("Connecting with User…"))
            callStateMachine.transitionTo(CallState.HANDSHAKE)
            val pinnedKey = storage.getPinnedPeerKey() ?: return@runOnUiThread
            setupSessionRouter(pinnedKey)
            recoveryCoordinator.onPeerPresent()
        }
    }

    private fun acceptIncomingCall(callId: String) {
        cancelCallInvitationTimeout()
        activeIncomingCallId = null
        setCallAttemptId(callId)
        val timestamp = System.currentTimeMillis()
        val signBytes = "DirectVC-invite-accept-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + timestamp.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.toBase64Url(identitySigner.sign(signBytes))

        val json = JSONObject().apply {
            put("t", "call_accepted")
            put("call_id", callId)
            put("ts", timestamp)
            put("sig", sig)
        }
        val dataB64 = CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)
        beginAcceptedCallHandshake()
    }

    private fun declineIncomingCall(callId: String) {
        cancelCallInvitationTimeout()
        activeIncomingCallId = null
        sendCallDeclined(callId)
        setUiState(standbyState(isPeerOnline = true))
    }

    private fun sendCallDeclined(callId: String) {
        val timestamp = System.currentTimeMillis()
        val signBytes = "DirectVC-invite-decline-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + timestamp.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.toBase64Url(identitySigner.sign(signBytes))

        val json = JSONObject().apply {
            put("t", "call_declined")
            put("call_id", callId)
            put("ts", timestamp)
            put("sig", sig)
        }
        val dataB64 = CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8))
        signalingClient?.sendRelay(dataB64)
    }

    private fun handleIncomingCallRequest(json: JSONObject) {
        val callId = json.optString("call_id", "")
        val ts = json.optLong("ts", 0L)
        val sigB64 = json.optString("sig", "")
        if (callId.isEmpty() || ts <= 0L || sigB64.isEmpty()) return

        // Freshness check
        val now = System.currentTimeMillis()
        if (Math.abs(now - ts) > INVITATION_MAX_AGE_MS) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "StaleInvitationDropped")
            return
        }

        val pinnedPeerKey = storage.getPinnedPeerKey() ?: return
        val signBytes = "DirectVC-invite-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + ts.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.fromBase64Url(sigB64)

        if (!CryptoUtils.verifyEcdsaSignature(pinnedPeerKey, signBytes, sig)) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "SignatureVerificationFailed")
            return
        }

        if (callId == storage.getCallAttemptId()) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "PreviouslyUsedCallAttemptDropped")
            return
        }

        // Anti-Replay check AFTER signature verification
        synchronized(seenInvitationIds) {
            if (!seenInvitationIds.add(callId)) {
                com.directvc.log.DeviceLog.logError("InvitationSecurity", "ReplayedInvitationDropped")
                return
            }
            if (seenInvitationIds.size > 50) {
                val iter = seenInvitationIds.iterator()
                iter.next()
                iter.remove()
            }
        }

        runOnUiThread {
            if (currentUiState is UiState.OutgoingCall) {
                val ownCallId = activeInvitationCallId ?: return@runOnUiThread
                if (CallAttemptCorrelation.acceptIncomingOnGlare(ownCallId, callId)) {
                    // Both peers called at once: the smaller invitation ID wins.
                    cancelCallInvitationTimeout()
                    activeInvitationCallId = null
                    acceptIncomingCall(callId)
                } else {
                    sendCallDeclined(callId)
                }
            } else if (callStateMachine.currentState in setOf(CallState.CONNECTED, CallState.RECONNECTING) &&
                currentUiState is UiState.InCall) {
                // Replace the stale in-memory session with a fresh authenticated attempt.
                acceptIncomingCall(callId)
            } else if (currentUiState is UiState.Standby) {
                activeIncomingCallId = callId
                startCallInvitationTimeout()
                audioRouter.playConnectChime()
                setUiState(UiState.IncomingCall(
                    peerName = "User",
                    onAccept = { acceptIncomingCall(callId) },
                    onDecline = { declineIncomingCall(callId) }
                ))
            } else if (currentUiState is UiState.IncomingCall && activeIncomingCallId != callId) {
                // A restarted caller can replace an invitation that was left pending
                // by its previous process.
                activeIncomingCallId = callId
                startCallInvitationTimeout()
                setUiState(UiState.IncomingCall(
                    peerName = "User",
                    onAccept = { acceptIncomingCall(callId) },
                    onDecline = { declineIncomingCall(callId) }
                ))
            }
        }
    }

    private fun handleCallAccepted(json: JSONObject) {
        val callId = json.optString("call_id", "")
        val ts = json.optLong("ts", 0L)
        val sigB64 = json.optString("sig", "")
        if (callId.isEmpty() || ts <= 0L || sigB64.isEmpty()) return

        val now = System.currentTimeMillis()
        if (Math.abs(now - ts) > INVITATION_MAX_AGE_MS) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "StaleAcceptDropped")
            return
        }

        // Must verify local state is currently waiting for this specific outgoing call!
        if (currentUiState !is UiState.OutgoingCall || callId != activeInvitationCallId) {
            return
        }

        val pinnedPeerKey = storage.getPinnedPeerKey() ?: return
        val signBytes = "DirectVC-invite-accept-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + ts.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.fromBase64Url(sigB64)

        if (!CryptoUtils.verifyEcdsaSignature(pinnedPeerKey, signBytes, sig)) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "AcceptSignatureVerificationFailed")
            return
        }

        activeInvitationCallId = null
        beginAcceptedCallHandshake()
    }

    private fun handleCallDeclined(json: JSONObject) {
        val callId = json.optString("call_id", "")
        val ts = json.optLong("ts", 0L)
        val sigB64 = json.optString("sig", "")
        if (callId.isEmpty() || ts <= 0L || sigB64.isEmpty()) return

        // Must match current outgoing call invitation
        if (currentUiState !is UiState.OutgoingCall || callId != activeInvitationCallId) {
            return
        }

        val pinnedPeerKey = storage.getPinnedPeerKey() ?: return
        val signBytes = "DirectVC-invite-decline-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + ts.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.fromBase64Url(sigB64)
        if (!CryptoUtils.verifyEcdsaSignature(pinnedPeerKey, signBytes, sig)) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "DeclineSignatureVerificationFailed")
            return
        }

        runOnUiThread {
            if (currentUiState !is UiState.OutgoingCall) return@runOnUiThread
            activeInvitationCallId = null
            clearCallAttemptId(callId)
            cancelCallInvitationTimeout()
            setUiState(standbyState(
                peerLabel = "Call Declined",
                substatus = "User is unable to talk right now.",
                isPeerOnline = true
            ))
        }
    }

    private fun handleCallCancelled(json: JSONObject) {
        val callId = json.optString("call_id", "")
        val ts = json.optLong("ts", 0L)
        val sigB64 = json.optString("sig", "")
        if (callId.isEmpty() || ts <= 0L || sigB64.isEmpty()) return

        val pendingInvite = currentUiState is UiState.IncomingCall && callId == activeIncomingCallId
        val activeAttempt = currentUiState.let { it is UiState.Connecting || it is UiState.InCall } &&
            callId == activeCallAttemptId && callStateMachine.currentState in setOf(
                CallState.HANDSHAKE, CallState.CONNECTING, CallState.CONNECTED, CallState.RECONNECTING
            )
        if (!pendingInvite && !activeAttempt) return

        val now = System.currentTimeMillis()
        if (kotlin.math.abs(now - ts) > INVITATION_MAX_AGE_MS) return

        val pinnedPeerKey = storage.getPinnedPeerKey() ?: return
        val signBytes = "DirectVC-invite-cancel-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + ts.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.fromBase64Url(sigB64)
        if (!CryptoUtils.verifyEcdsaSignature(pinnedPeerKey, signBytes, sig)) {
            com.directvc.log.DeviceLog.logError("InvitationSecurity", "CancelSignatureVerificationFailed")
            return
        }

        runOnUiThread {
            if (pendingInvite && (currentUiState !is UiState.IncomingCall || callId != activeIncomingCallId)) return@runOnUiThread
            if (activeAttempt && (callId != activeCallAttemptId || currentUiState !is UiState.Connecting && currentUiState !is UiState.InCall)) return@runOnUiThread
            cancelCallInvitationTimeout()
            if (pendingInvite) {
                activeIncomingCallId = null
                setUiState(standbyState(peerLabel = "Call Cancelled", substatus = "User cancelled the call invitation.", isPeerOnline = true))
            } else {
                com.directvc.log.DeviceLog.logRecovery("REMOTE_CALL_ENDED")
                terminateCallLocally(showEnded = true)
            }
        }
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
                    setUiState(UiState.Pairing.CompareCode(code))
                }
            }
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

    @Synchronized
    private fun recordIceCandidate(direction: String, sdp: String) {
        val generation = sessionRouter?.iceGeneration ?: 1
        val key = generation to direction
        val count = (iceCandidateCounts[key] ?: 0) + 1
        iceCandidateCounts[key] = count
        com.directvc.log.DeviceLog.logIceCandidate(direction, generation, IceDiagnostics.parseCandidate(sdp))
    }

    @Synchronized
    private fun iceCandidateCount(generation: Int, direction: String): Int =
        iceCandidateCounts[generation to direction] ?: 0

    @Synchronized
    private fun resetIceCandidateCounts() {
        iceCandidateCounts.clear()
    }

    override fun onDataChannel(dc: DataChannel) {
        dataChannelController.dataChannel = dc
    }

    override fun onP2PMediaConnected() {
        runOnUiThread {
            if (callStateMachine.currentState !in setOf(
                    CallState.HANDSHAKE, CallState.CONNECTING, CallState.CONNECTED, CallState.RECONNECTING
                )) return@runOnUiThread
            // Keep the authenticated control socket for reliable hangup and recovery.
            // Media still travels exclusively over the direct WebRTC connection.
            if (callStateMachine.currentState == CallState.CONNECTED) return@runOnUiThread

            CallService.activeEngine = webRtcEngine
            CallService.activeSessionRouter = sessionRouter
            CallService.activeSignalingClient = signalingClient
            CallService.activeEglBase = eglBase

            callStateMachine.transitionTo(CallState.CONNECTED)
            localMediaPolicy.hasAudioFocus = audioRouter.requestAudioFocus()
            applyLocalMediaPolicy()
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

    override fun onMediaCiphersVerified(srtpCipher: String, dtlsCipher: String) {}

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
            terminateCallLocally(showEnded = true)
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

    override fun onQualityPreferenceReceived(is1080p: Boolean) {
        remoteHdEnabled = is1080p
        runOnUiThread {
            evaluateVideoQualityMode()
        }
    }

    override fun onDataChannelOpen() {
        dataChannelController.sendQualityPreference(storage.isHdVideoEnabled())
        dataChannelController.sendMuteState(isMicMuted)
        dataChannelController.sendCameraState(!isCameraOff)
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

    private fun applyLocalMediaPolicy() {
        localMediaPolicy.applyTo(webRtcEngine, isScreenSharing)
    }

    override fun onBandwidthLowPauseVideo() {
        runOnUiThread {
            localMediaPolicy.bandwidthPaused = true
            applyLocalMediaPolicy()
            dataChannelController.sendVideoPausedState(true)
        }
    }

    override fun onBandwidthRecoveredResumeVideo() {
        runOnUiThread {
            localMediaPolicy.bandwidthPaused = false
            applyLocalMediaPolicy()
            val videoEnabled = if (isScreenSharing) localMediaPolicy.screenEnabled else localMediaPolicy.cameraEnabled
            dataChannelController.sendVideoPausedState(!videoEnabled)
        }
    }

    override fun onAudioFocusLost() {
        localMediaPolicy.hasAudioFocus = false
        applyLocalMediaPolicy()
        dataChannelController.sendPausedState(true)
    }

    override fun onAudioFocusGained() {
        localMediaPolicy.hasAudioFocus = true
        applyLocalMediaPolicy()
        dataChannelController.sendPausedState(false)
    }

    private fun toggleMic() {
        isMicMuted = !isMicMuted
        applyLocalMediaPolicy()
        dataChannelController.sendMuteState(isMicMuted)
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(isMicMuted = isMicMuted))
        }
    }

    private fun toggleCamera() {
        isCameraOff = !isCameraOff
        if (isCameraOff) isLocalVideoExpanded = false
        applyLocalMediaPolicy()
        dataChannelController.sendCameraState(!isCameraOff)
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(isCameraOff = isCameraOff))
        }
    }

    private fun switchCamera() {
        webRtcEngine?.switchCamera()
    }

    private fun toggleScreenShare() {
        if (callStateMachine.currentState != CallState.CONNECTED) return
        if (isScreenSharing) {
            stopScreenSharing()
        } else {
            screenShareLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
        }
    }

    private fun startScreenSharing(permissionData: Intent) {
        val bounds = windowManager.maximumWindowMetrics.bounds
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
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

        // Section 3.4 & Phase 15.3: Ensure CallService enables FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION before capture starts
        CallService.onSharingUpdatedListener = { active ->
            if (active) {
                CallService.onSharingUpdatedListener = null
                runOnUiThread {
                    try {
                        webRtcEngine?.startScreenShare(permissionData, targetW, targetH, callback)
                        isScreenSharing = true
                        applyLocalMediaPolicy()
                        updateScreenShareUi()
                        clampDisplayRefreshRate(60f)
                        if (currentUiState is UiState.InCall) {
                            setUiState((currentUiState as UiState.InCall).copy(isScreenSharing = true))
                        }
                    } catch (t: Throwable) {
                        isScreenSharing = false
                        updateScreenShareUi()
                        clampDisplayRefreshRate(30f)
                        val revertServiceIntent = Intent(this@MainActivity, CallService::class.java).apply {
                            action = CallService.ACTION_UPDATE_SHARING
                            putExtra(CallService.EXTRA_SHARING_ACTIVE, false)
                        }
                        startService(revertServiceIntent)
                    }
                }
            }
        }

        val serviceIntent = Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_UPDATE_SHARING
            putExtra(CallService.EXTRA_SHARING_ACTIVE, true)
        }
        startService(serviceIntent)
    }

    private fun stopScreenSharing() {
        if (!isScreenSharing) return
        isScreenSharing = false
        updateScreenShareUi()
        clampDisplayRefreshRate(30f)

        val serviceIntent = Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_UPDATE_SHARING
            putExtra(CallService.EXTRA_SHARING_ACTIVE, false)
        }
        startService(serviceIntent)

        webRtcEngine?.stopScreenShare()
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(isScreenSharing = false))
        }
    }

    private fun updateScreenShareUi() {
        tvScreenShareIndicator.visibility = if (isScreenSharing) View.VISIBLE else View.GONE
    }

    private fun terminateCallAndExit() {
        com.directvc.log.DeviceLog.logRecovery("LOCAL_CALL_ENDED")
        activeCallAttemptId?.let { sendSignedCallCancellation(it) }
        sessionRouter?.sendEndCall()
        dataChannelController.sendEndCall()
        terminateCallLocally(showEnded = true)
    }

    private fun endActiveCallAttempt() {
        when (val state = currentUiState) {
            is UiState.OutgoingCall -> state.onCancel()
            is UiState.InCall -> terminateCallAndExit()
            is UiState.Connecting -> {
                val callId = activeCallAttemptId ?: return
                sendSignedCallCancellation(callId)
                terminateCallLocally(showEnded = true)
            }
            else -> Unit
        }
    }

    private fun sendSignedCallCancellation(callId: String) {
        val timestamp = System.currentTimeMillis()
        val signBytes = "DirectVC-invite-cancel-v1".toByteArray(Charsets.UTF_8) + callId.toByteArray(Charsets.UTF_8) + timestamp.toString().toByteArray(Charsets.UTF_8)
        val sig = CryptoUtils.toBase64Url(identitySigner.sign(signBytes))
        val json = JSONObject().apply {
            put("t", "call_cancelled")
            put("call_id", callId)
            put("ts", timestamp)
            put("sig", sig)
        }
        signalingClient?.sendRelay(CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun terminateCallLocally(showEnded: Boolean) {
        sessionRouter?.reset()
        if (::recoveryCoordinator.isInitialized) recoveryCoordinator.stop()
        signalingClient?.disconnect()
        CallService.activeEngine = null
        CallService.activeSessionRouter = null
        CallService.activeSignalingClient = null
        CallService.activeEglBase = null
        if (isScreenSharing) {
            stopScreenSharing()
        }
        isScreenSharing = false
        tvScreenShareIndicator.visibility = View.GONE
        thermalMonitor.stop()
        mediaWatchdog.stop()
        mediaWatchdog.reset()
        networkHealthEvaluator.reset()
        remoteHdEnabled = false
        currentEffective1080p = false
        peerCameraOn = true
        peerAudioPaused = false
        peerVideoPaused = false
        networkMonitor.releaseAll()
        audioRouter.abandonAudioFocus()

        val serviceIntent = Intent(this, CallService::class.java).apply {
            action = CallService.ACTION_STOP_CALL
        }
        startService(serviceIntent)

        val duration = getFormattedCallDuration()
        stopCallTimer()

        closeWebRtcEngine()
        if (showEnded) clearCallAttemptId()
        if (callStateMachine.currentState != CallState.CALL_ENDED &&
            callStateMachine.currentState != CallState.NO_DIRECT_PATH &&
            callStateMachine.currentState != CallState.TIMED_OUT) {
            callStateMachine.transitionTo(CallState.CALL_ENDED)
        }

        if (showEnded) {
            setUiState(UiState.CallEnded(durationText = duration, onRejoin = { startCallFlow() }))
        }
    }

    override fun onPause() {
        super.onPause()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isInteractive = pm?.isInteractive ?: true

        localMediaPolicy.cameraForegroundAllowed = isInteractive && isInPictureInPictureMode
        applyLocalMediaPolicy()
        if (callStateMachine.currentState == CallState.CONNECTED) {
            if (!isScreenSharing) {
                dataChannelController.sendVideoPausedState(!localMediaPolicy.cameraEnabled)
            }
        } else if (callStateMachine.currentState == CallState.WAITING_FOR_PEER ||
                   callStateMachine.currentState == CallState.WAITING_FOR_SERVER) {
            signalingClient?.disconnect()
        }
    }

    override fun onResume() {
        super.onResume()
        com.directvc.log.DeviceLog.deleteExportedDiagnostics(this)
        localMediaPolicy.cameraForegroundAllowed = true
        applyLocalMediaPolicy()
        if (callStateMachine.currentState == CallState.CONNECTED) {
            if (!isScreenSharing && webRtcEngine?.isCipherVerified == true) {
                dataChannelController.sendVideoPausedState(!localMediaPolicy.cameraEnabled)
            }
        } else if (callStateMachine.currentState == CallState.WAITING_FOR_PEER ||
                   callStateMachine.currentState == CallState.WAITING_FOR_SERVER) {
            signalingClient?.connect()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        remoteVideoView.setScalingType(
            if (isLandscape) RendererCommon.ScalingType.SCALE_ASPECT_FIT
            else RendererCommon.ScalingType.SCALE_ASPECT_FILL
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

            val codecs = CodecUtils.getDeviceSupportedCodecs()
            com.directvc.log.DeviceLog.logDeviceCodecs(
                codecs.h265EncoderName,
                codecs.h265DecoderName,
                codecs.h264EncoderName,
                codecs.h264DecoderName
            )

            val bounds = windowManager.maximumWindowMetrics.bounds
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val (targetW, targetH) = ScreenShareConfig.calculateDimensions(
                bounds.width(),
                bounds.height(),
                isLandscape
            )
            com.directvc.log.DeviceLog.logDeviceSizes(
                VideoConfig.CAMERA_WIDTH,
                VideoConfig.CAMERA_HEIGHT,
                targetW,
                targetH,
                ScreenShareConfig.FPS_MOTION
            )
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("MainActivity", t.javaClass.simpleName)
        }
    }

    private fun startStatsLogging() {
        stopStatsLogging()
        var secondsCount = 0
        mediaWatchdog.reset()
        networkHealthEvaluator.reset()
        CallDiagnosticsCollector.reset()
        val runnable = object : Runnable {
            override fun run() {
                if (callStateMachine.currentState == CallState.CONNECTED) {
                    secondsCount++
                    webRtcEngine?.pollStatsReport { report ->
                        val snapshot = CallDiagnosticsCollector.processStatsReport(
                            report,
                            this@MainActivity,
                            mediaWatchdog,
                            secondsCount
                        )
                        val advisoryState = networkHealthEvaluator.update(
                            bweKbps = snapshot.bweKbps,
                            rttMs = snapshot.rttMs,
                            lossPct = snapshot.videoLossPct,
                            jitterMs = snapshot.videoJitterMs
                        )
                        if (diagnosticsContainer.visibility == View.VISIBLE) {
                            runOnUiThread {
                                tvDiagText.text = CallDiagnosticsCollector.formatTelemetryText(snapshot)
                            }
                        }
                        if (settingsModalBackdrop.visibility == View.VISIBLE) {
                            runOnUiThread {
                                updateNetworkAdvisoryUI(advisoryState)
                            }
                        }
                    }

                    // 1-second weak Wi-Fi check for cellular standby backup
                    networkMonitor.checkCurrentWifiSignal()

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
        cancelApprovalCheck()
        stopStatsLogging()
        stopCallTimer()
        cancelControlsAutoHide()
        cancelCallInvitationTimeout()
        if (isFinishing) {
            terminateCallLocally(showEnded = false)
        }
        webRtcEngine?.detachSinks()
        localVideoView.release()
        remoteVideoView.release()
        if (isFinishing || CallService.activeEngine == null) {
            eglBase?.release()
            eglBase = null
        }
        com.directvc.log.DeviceLog.flush()
    }
}

open class SdpObserverAdapter(
    private val tag: String = "WebRTC_SDP",
    private val onFailureCallback: ((String) -> Unit)? = null
) : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {
        val msg = error ?: "Unknown SDP create error"
        com.directvc.log.DeviceLog.logError(tag, "onCreateFailure: $msg")
        onFailureCallback?.invoke("SDP creation failed: $msg")
    }
    override fun onSetFailure(error: String?) {
        val msg = error ?: "Unknown SDP set error"
        com.directvc.log.DeviceLog.logError(tag, "onSetFailure: $msg")
        onFailureCallback?.invoke("SDP set failed: $msg")
    }
}
