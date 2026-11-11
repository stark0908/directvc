package com.directvc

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
import android.graphics.PixelFormat
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.view.WindowManager
import android.widget.Button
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
import com.directvc.net.ServerAddress
import com.directvc.pairing.*
import com.directvc.ui.*
import com.directvc.ui.screens.*
import org.webrtc.*

class MainActivity : AppCompatActivity() {

    private val local = com.directvc.app.UiLocalState()
    private lateinit var views: ScreenViews
    private lateinit var chrome: CallChromeRenderer
    private lateinit var screenRenderer: ScreenRenderer

    private val graph get() = (application as com.directvc.app.DirectVcApplication).graph
    private val appPresenter get() = graph.appPresenter
    private val isPeerOnline get() = graph.presence.value.second
    private val storage get() = graph.storage
    private val pairingManager get() = graph.pairingManager
    private val pairingConnectionController get() = graph.pairingConnectionController
    private val callController get() = graph.callController
    private val mediaController get() = graph.mediaController
    private val audioRouter get() = graph.audioRouter
    private val networkMonitor get() = graph.networkMonitor
    private val networkHealthEvaluator get() = graph.networkHealthEvaluator
    private val dataChannelController get() = graph.dataChannelController
    private val signalingClient get() = graph.signalingClient
    private val webRtcEngine get() = graph.webRtcEngine
    private val isScreenSharing get() = mediaController.state.sharing
    private val activeCallAttemptId get() = callController.state.attemptId
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentUiState: UiState = UiState.ConnectingToServer(0, "")
    private var diagTicker: Runnable? = null
    private var callTimerRunnable: Runnable? = null
    private var stopObservingGraph: (() -> Unit)? = null
    private var detachVideo: (() -> Unit)? = null
    private var detachForeground: ((Boolean) -> Unit)? = null

    private fun onPermissionsReady() = graph.onPermissionsReady()
    private fun getFormattedCallDuration() = graph.getFormattedCallDuration()
    private fun startPairingFlow() = graph.startPairingFlow()
    private fun cancelPairing() = graph.cancelPairing()
    private fun showPairingProblem() = graph.showPairingProblem()
    private fun finishIdentityReset() = graph.finishIdentityReset()
    private fun startCallFlow() = graph.startCallFlow()
    private fun toggleMic() = graph.toggleMic()
    private fun toggleCamera() {
        if (!mediaController.state.cameraOff && local.isLocalVideoExpanded) toggleVideoFocus()
        graph.toggleCamera()
    }
    private fun switchCamera() = graph.switchCamera()
    private fun stopScreenSharing() = graph.stopScreenSharing()
    private fun sendEffectiveVideoState() = graph.sendEffectiveVideoState()
    private fun standbyState(isPeerOnline: Boolean) = graph.standbyState(isPeerOnline)
    private fun evaluateVideoQualityMode() = graph.evaluateVideoQualityMode()
    private fun screenModel() = appPresenter.screen(currentUiState, callController.state)

    private fun dispatchUiAction(action: UiAction) {
        when (action) {
            is UiAction.RequestPermissions -> if (action.openSettings) {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                    })
                } catch (_: Exception) {}
            } else checkPermissionsAndStart()
            UiAction.ResetPairing -> requestResetWithScreenLock()
            else -> graph.dispatchUiAction(action)
        }
    }

    private fun toggleVideoFocus() {
        chrome.toggleVideoFocus()
        attachCurrentVideoSinks()
    }

    private fun attachCurrentVideoSinks() {
        if (stopObservingGraph == null) return
        val old = detachVideo
        detachVideo = graph.video.attach(if (local.isLocalVideoExpanded)
            com.directvc.app.VideoSinks(views.remoteVideoView, views.localVideoView)
        else com.directvc.app.VideoSinks(views.localVideoView, views.remoteVideoView))
        old?.invoke()
    }

    private fun refreshMediaPermissions() = graph.refreshMediaPermissions()
    private fun mediaAction(action: () -> Unit) = graph.mediaAction(action = action)
    private fun showErrorState(title: String, subtitle: String, actionText: String, action: UiAction) {
        setUiState(UiState.Error(title, subtitle, actionText, action))
    }
    private val mediaProjectionManager by lazy {
        getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    private val screenShareLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = graph.pendingShareConsent ?: return@registerForActivityResult
        graph.pendingShareConsent = null
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            val (width, height) = ScreenShareConfig.calculateDimensions(bounds.width(), bounds.height(),
                resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            graph.startScreenSharing(request, result.data!!, width, height)
        } else mediaController.consent(request, false)
    }

    private val resetLockLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            executeReset()
        } else {
            pairingConnectionController.completeReset(confirmed = false)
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

        // Section 3.4: FLAG_SECURE
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        // Section 2.4: Keep screen on
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_VOICE_CALL

        setContentView(R.layout.activity_main)

        views = ScreenViews(findViewById(R.id.root_container))
        setupEdgeToEdge()
        chrome = CallChromeRenderer(views, local, mainHandler, ::dispatchUiAction)
        screenRenderer = ScreenRenderer(views, local, chrome, ::dispatchUiAction)
        bindViews()
        initVideoRenderers()
        logDeviceCapabilities()
        setupBackPressAndPip()
        setupDiagnosticsControls()
        checkPermissionsAndStart()
    }

    private fun bindViews() {
        views.remoteVideoView.setOnClickListener {
            if (local.isLocalVideoExpanded) toggleVideoFocus() else chrome.toggleInCallControls()
        }
        views.localVideoView.setOnClickListener { toggleVideoFocus() }
        views.localVideoView.setOnTouchListener { view, event -> chrome.handleLocalPreviewTouch(view, event) }

        views.btnServerSettings.setOnClickListener { showServerSettingsDialog() }

        views.rowSheetVideoQuality.setOnClickListener {
            local.qualityExpanded = !local.qualityExpanded
            views.drawerSheetVideoQuality.visibility = if (local.qualityExpanded) View.VISIBLE else View.GONE
        }

        views.btnBoxQualityHd.setOnClickListener {
            setVideoQualityFromSheet(false)
        }

        views.btnBoxQualityFhd.setOnClickListener {
            setVideoQualityFromSheet(true)
        }

        views.settingsModalBackdrop.setOnClickListener { hideSettingsBottomSheet() }
        views.settingsModalSheet.setOnClickListener { /* prevent dismissal on sheet tap */ }
        chrome.bindSettingsSheetSwipe(::hideSettingsBottomSheet)
        views.btnCloseSettings.setOnClickListener { hideSettingsBottomSheet() }
        views.btnSheetAudioSpeaker.setOnClickListener { setAudioRouteFromSheet(UiState.AudioDevice.SPEAKER) }
        views.btnSheetAudioEarpiece.setOnClickListener { setAudioRouteFromSheet(UiState.AudioDevice.EARPIECE) }
        views.btnSheetAudioBluetooth.setOnClickListener { setAudioRouteFromSheet(UiState.AudioDevice.BLUETOOTH) }
        views.btnSheetSaveServer.setOnClickListener { saveServerUrlFromSheet() }
        views.btnSheetResetPairing.setOnClickListener {
            hideSettingsBottomSheet()
            requestResetWithScreenLock()
        }
        views.btnSheetDiagnostics.setOnClickListener {
            hideSettingsBottomSheet()
            toggleDiagnosticsOverlay(show = true)
        }

        // Listeners
        views.btnStartPairing.setOnClickListener { startPairingFlow() }
        views.btnCopyApproval.setOnClickListener {
            val cmd = views.tvApprovalCommand.text.toString()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText("Approval Command", cmd)
            clipboard?.setPrimaryClip(clip)
            Toast.makeText(this, "Copied approval command to clipboard", Toast.LENGTH_SHORT).show()
        }
        views.btnResetPairing.setOnClickListener { requestResetWithScreenLock() }

        views.btnMute.setOnClickListener {
            chrome.scheduleControlsAutoHide()
            toggleMic()
        }
        views.btnCameraToggle.setOnClickListener {
            chrome.scheduleControlsAutoHide()
            toggleCamera()
        }
        views.btnSwitchCamera.setOnClickListener {
            chrome.scheduleControlsAutoHide()
            switchCamera()
        }
        views.btnScreenShare.setOnClickListener {
            chrome.scheduleControlsAutoHide()
            toggleScreenShare()
        }

        views.btnShareLogs.setOnClickListener {
            val exportFile = com.directvc.log.DeviceLog.exportLogsForSharing(this) ?: return@setOnClickListener
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "${packageName}.fileprovider", exportFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            shareLauncher.launch(Intent.createChooser(shareIntent, "Share Logs"))
        }

        views.tvDebugStatus.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE

    }

    private fun startCallTimer() {
        stopCallTimer()
        chrome.renderInCallChromeVisibility()
        views.tvCallTimer.text = getFormattedCallDuration()
        val runnable = object : Runnable {
            override fun run() {
                if (callTimerRunnable !== this) return
                views.tvCallTimer.text = getFormattedCallDuration()
                mainHandler.postDelayed(this, 1000L)
            }
        }
        callTimerRunnable = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    private fun stopCallTimer() {
        callTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        callTimerRunnable = null
        views.tvCallTimer.visibility = View.GONE
    }

    /** Draw behind system bars; content stays in the safe area and only the remote video bleeds to the edges. */
    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.isNavigationBarContrastEnforced = false
        ViewCompat.setOnApplyWindowInsetsListener(views.rootContainer) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            root.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            views.callBleed.set(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            views.remoteVideoView.layoutParams = (views.remoteVideoView.layoutParams as FrameLayout.LayoutParams).apply {
                setMargins(-views.callBleed.left, -views.callBleed.top, -views.callBleed.right, -views.callBleed.bottom)
            }
            if (views.remoteVideoPausedOverlay.visibility == View.VISIBLE) chrome.applyRemoteOverlayLayout(local.isLocalVideoExpanded)
            insets
        }
    }

    private fun initVideoRenderers() {
        val base = graph.eglBase
        // Rounded preview: transparent corners drawn by the shader, composited over the remote video.
        views.localVideoView.holder.setFormat(PixelFormat.TRANSLUCENT)
        views.localVideoView.init(base.eglBaseContext, null, EglBase.CONFIG_RGBA,
            org.webrtc.roundedVideoDrawer(16 * resources.displayMetrics.density))
        views.remoteVideoView.init(base.eglBaseContext, null)
        // The local preview is the small top-right tile in the normal layout.
        views.localVideoView.setZOrderMediaOverlay(true)
        views.localVideoView.setEnableHardwareScaler(true)
        views.remoteVideoView.setEnableHardwareScaler(true)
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

    private fun setUiState(newState: UiState) {
        runOnUiThread {
            val wasInCall = currentUiState is UiState.InCall
            val isInCall = newState is UiState.InCall
            if (newState !is UiState.InCall && graph.screen.value != newState) {
                graph.setUiState(newState)
            }
            val screen = if (newState is UiState.InCall) mediaController.state.applyTo(newState)
                .copy(isInPictureInPicture = isInPictureInPictureMode) else newState
            currentUiState = screen
            syncProximitySensor()
            screenRenderer.render(screenModel())
            if (local.settingsOpen && isInCall != wasInCall) renderSettingsContents()
            if (isInCall) {
                attachCurrentVideoSinks()
                if (local.areInCallControlsVisible && !isInPictureInPictureMode) chrome.scheduleControlsAutoHide()
            }
            if (isInCall && !wasInCall) startCallTimer()
            else if (!isInCall && wasInCall) stopCallTimer()
        }
    }

    /** Call-scoped proximity sensor: held only in a call while every video (local, screen, peer) is off. */
    private fun syncProximitySensor() {
        val call = currentUiState as? UiState.InCall
        if (call != null && mediaController.state.applyTo(call).usesProximitySensor) audioRouter.startProximitySensor()
        else audioRouter.stopProximitySensor()
    }

    private fun updatePresenceDots(serverConnected: Boolean, peerOnline: Boolean) {
        views.viewDotServer.setBackgroundResource(if (serverConnected) R.drawable.bg_dot_green else R.drawable.bg_dot_red)
        views.viewDotPeer.setBackgroundResource(if (peerOnline) R.drawable.bg_dot_green else R.drawable.bg_dot_red)
    }

    private fun setupBackPressAndPip() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Priority 1: Close Developer Diagnostics Overlay
                if (local.diagnosticsOpen) {
                    toggleDiagnosticsOverlay(show = false)
                    return
                }

                // Priority 2: Dismiss Settings Bottom Sheet
                if (local.settingsOpen) {
                    hideSettingsBottomSheet()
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
                    dispatchUiAction(UiAction.CancelCall((currentUiState as UiState.OutgoingCall).attemptId))
                    return
                }

                // Priority 5: Incoming Call Ringing -> Decline Call
                if (currentUiState is UiState.IncomingCall) {
                    dispatchUiAction(UiAction.DeclineCall((currentUiState as UiState.IncomingCall).attemptId))
                    return
                }

                // Priority 6: Pairing Steps in Progress -> Return to Step 1
                if (currentUiState is UiState.Pairing && currentUiState != UiState.Pairing.EnterAddress) {
                    cancelPairing()
                    if (showPairingProblem()) return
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
            mediaAction { activeCallAttemptId?.let { mediaController.foreground(it, pm?.isInteractive != false) } }
        }
        if (currentUiState is UiState.InCall) {
            setUiState((currentUiState as UiState.InCall).copy(isInPictureInPicture = isInPictureInPictureMode))
        }
    }

    private fun setupDiagnosticsControls() {
        views.btnDiagCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("DirectVC Diagnostics",
                CallDiagnosticsCollector.formatTelemetryText(CallDiagnosticsCollector.latestSnapshot))
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        views.btnDiagShare.setOnClickListener {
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

        views.btnDiagClose.setOnClickListener {
            toggleDiagnosticsOverlay(show = false)
        }
    }

    private fun toggleDiagnosticsOverlay(show: Boolean) {
        local.diagnosticsOpen = show
        diagTicker?.let(mainHandler::removeCallbacks)
        views.diagnosticsContainer.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            val white = getColor(R.color.on_color)
            val palette = CallDiagnosticsCollector.Palette(
                label = androidx.core.graphics.ColorUtils.setAlphaComponent(white, 0x9E),
                value = white,
                heading = androidx.core.graphics.ColorUtils.setAlphaComponent(white, 0x80),
                good = getColor(R.color.dot_green), warn = getColor(R.color.diag_warn), bad = getColor(R.color.dot_red),
                column = (104 * resources.displayMetrics.density).toInt())
            diagTicker = object : Runnable {
                override fun run() {
                    if (local.diagnosticsOpen) {
                        views.tvDiagText.text = CallDiagnosticsCollector.formatStyled(CallDiagnosticsCollector.latestSnapshot, palette)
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
        local.settingsOpen = true
        views.settingsModalSheet.animate().cancel()
        renderSettingsContents()
        local.qualityExpanded = false
        views.drawerSheetVideoQuality.visibility = View.GONE
        chrome.animateSettingsSheet(show = true)
    }

    private fun renderSettingsContents() {
        val isInCall = currentUiState is UiState.InCall
        if (isInCall) {
            views.settingsInCallSection.visibility = View.VISIBLE
            views.settingsStandbySection.visibility = View.GONE
            updateSheetAudioRoutingUI()
            updateNetworkAdvisoryUI(networkHealthEvaluator.currentState)
        } else {
            views.settingsInCallSection.visibility = View.GONE
            views.settingsStandbySection.visibility = View.VISIBLE

            val isPaired = pairingManager.isPairedAndLocked()
            val pinnedKey = storage.getPairingRecord().pinnedPeerKey
            val fingerprint = if (pinnedKey != null) {
                CryptoUtils.toBase64Url(pinnedKey).take(12) + "…"
            } else "None"

            val damaged = pairingManager.recordStatus() == PairingRecordStatus.DAMAGED
            views.tvSheetPairedTitle.text = if (damaged) getString(R.string.pairing_data_is_damaged) else if (isPaired) getString(R.string.paired_with_user) else getString(R.string.unpaired)
            views.tvSheetPairedKey.text = if (isPaired) getString(R.string.paired_key, fingerprint) else getString(R.string.no_pinned_key)

            views.inputSheetServerUrl.setText(storage.getServerUrl())
            views.dividerSheetDanger.visibility = if (isPaired || damaged) View.VISIBLE else View.GONE
            views.btnSheetResetPairing.visibility = if (isPaired || damaged) View.VISIBLE else View.GONE

            val startingBitrate = networkMonitor.getRecommendedStartingBitrateBps()
            val standbyState = if (startingBitrate >= 2_500_000) {
                com.directvc.media.NetworkAdvisoryState.GREEN
            } else {
                com.directvc.media.NetworkAdvisoryState.YELLOW
            }
            updateNetworkAdvisoryUI(standbyState)
        }

        updateSheetVideoQualityUI()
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
        views.tvSheetQualityCurrent.text = if (is1080p) getString(R.string.fhd) else getString(R.string.hd)

        if (is1080p) {
            views.btnBoxQualityFhd.setBackgroundResource(R.drawable.bg_success_button)
            views.btnBoxQualityFhd.setTextColor(ContextCompat.getColor(this, R.color.on_color))
            views.btnBoxQualityHd.setBackgroundResource(R.drawable.bg_secondary_button)
            views.btnBoxQualityHd.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            views.btnBoxQualityHd.setBackgroundResource(R.drawable.bg_success_button)
            views.btnBoxQualityHd.setTextColor(ContextCompat.getColor(this, R.color.on_color))
            views.btnBoxQualityFhd.setBackgroundResource(R.drawable.bg_secondary_button)
            views.btnBoxQualityFhd.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun updateNetworkAdvisoryUI(state: com.directvc.media.NetworkAdvisoryState) {
        val dotRes = when (state) {
            com.directvc.media.NetworkAdvisoryState.RED -> R.drawable.bg_dot_advisory_red
            com.directvc.media.NetworkAdvisoryState.YELLOW -> R.drawable.bg_dot_advisory_yellow
            com.directvc.media.NetworkAdvisoryState.GREEN -> R.drawable.bg_dot_advisory_green
            com.directvc.media.NetworkAdvisoryState.DARK_GREEN -> R.drawable.bg_dot_advisory_dark_green
        }
        views.viewNetworkAdvisoryDot.setBackgroundResource(dotRes)
    }

    private fun hideSettingsBottomSheet() {
        if (!local.settingsOpen) return
        local.settingsOpen = false
        local.qualityExpanded = false
        views.drawerSheetVideoQuality.visibility = View.GONE
        chrome.animateSettingsSheet(show = false)
    }

    private fun setAudioRouteFromSheet(device: UiState.AudioDevice) {
        audioRouter.setAudioDevice(device)
    }

    private fun updateSheetAudioRoutingUI() {
        val current = mediaController.state.route
        val available = mediaController.state.availableRoutes
        findViewById<TextView>(R.id.tv_sheet_audio_route).text = getString(R.string.audio_output_current, when (current) {
            UiState.AudioDevice.SPEAKER -> getString(R.string.speaker)
            UiState.AudioDevice.EARPIECE -> getString(R.string.earpiece)
            UiState.AudioDevice.BLUETOOTH -> getString(R.string.bluetooth)
            UiState.AudioDevice.WIRED -> getString(R.string.wired_headset)
            null -> getString(R.string.unavailable)
        })

        fun applyStyle(btn: Button, active: Boolean, enabled: Boolean = true) {
            btn.isEnabled = enabled
            if (active) {
                btn.setBackgroundResource(R.drawable.bg_segmented_active)
                btn.setTextColor(ContextCompat.getColor(this, R.color.on_color))
            } else {
                btn.setBackgroundResource(R.drawable.bg_segmented_inactive)
                btn.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }

        applyStyle(views.btnSheetAudioSpeaker, current == UiState.AudioDevice.SPEAKER, UiState.AudioDevice.SPEAKER in available)
        applyStyle(views.btnSheetAudioEarpiece, current == UiState.AudioDevice.EARPIECE, UiState.AudioDevice.EARPIECE in available)
        applyStyle(views.btnSheetAudioBluetooth, current == UiState.AudioDevice.BLUETOOTH, UiState.AudioDevice.BLUETOOTH in available)
    }

    private fun saveServerUrlFromSheet() {
        val newUrl = views.inputSheetServerUrl.text.toString().trim()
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
                "Back",
                UiAction.RestoreScreen(standbyState(isPeerOnline = false))
            )
        }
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

    private fun requestResetWithScreenLock() {
        if (pairingManager.hasSaveFailure()) {
            showPairingProblem()
            return
        }
        val previousState = currentUiState
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isSecure = keyguardManager?.isDeviceSecure ?: false
        if (!isSecure) {
            showErrorState(
                "Screen Lock Required",
                "DirectVC requires a device screen lock (PIN, pattern, or password) to reset identity keys. Set a screen lock in Android Settings before resetting.",
                "Back",
                UiAction.RestoreScreen(previousState)
            )
            return
        }

        val confirmIntent = keyguardManager?.createConfirmDeviceCredentialIntent(
            "Reset Identity & Pairing",
            "Confirm screen lock to reset. Both phones must reset their pairing to pair again."
        )

        if (confirmIntent != null) {
            if (!pairingConnectionController.beginReset()) return
            try {
                resetLockLauncher.launch(confirmIntent)
            } catch (e: Exception) {
                pairingConnectionController.completeReset(confirmed = false)
                com.directvc.log.DeviceLog.logError("ScreenLock", e.javaClass.simpleName)
                showErrorState("Screen Lock Unavailable", "Unable to authenticate device screen lock.", "Back", UiAction.RestoreScreen(previousState))
            }
        } else {
            showErrorState(
                "Screen Lock Unavailable",
                "Unable to authenticate device screen lock.",
                "Back",
                UiAction.RestoreScreen(previousState)
            )
        }
    }

    fun executeReset() {
        if (!pairingConnectionController.completeReset(confirmed = true)) {
            showPairingProblem()
            return
        }
        finishIdentityReset()
    }

    private fun toggleScreenShare() {
        if (callController.state.phase != CallPhase.ACTIVE) return
        val id = activeCallAttemptId ?: return
        if (mediaController.state.share != null) {
            stopScreenSharing()
        } else if (graph.pendingShareConsent == null) {
            val request = mediaController.requestShare(id) ?: return
            graph.pendingShareConsent = request
            try { screenShareLauncher.launch(mediaProjectionManager.createScreenCaptureIntent()) }
            catch (e: Exception) {
                graph.pendingShareConsent = null
                mediaController.consent(request, false)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (stopObservingGraph == null) {
            val subscriptions = listOf(
                graph.screen.observe { setUiState(it) },
                graph.debugStatus.observe { views.tvDebugStatus.text = it },
                graph.presence.observe { updatePresenceDots(it.first, it.second) },
                graph.advisory.observe { updateNetworkAdvisoryUI(it) },
                graph.mediaChanges.observe {
                    clampDisplayRefreshRate(if (it.sharing) 60f else 30f)
                    updateSheetAudioRoutingUI()
                    syncProximitySensor()
                },
                graph.uiRequest.observe { request -> if (request != null && graph.consumeUiRequest(request)) {
                    when (request) {
                        com.directvc.app.AppGraph.UiRequest.PERMISSIONS -> checkPermissionsAndStart()
                        com.directvc.app.AppGraph.UiRequest.RESET -> requestResetWithScreenLock()
                        com.directvc.app.AppGraph.UiRequest.SETTINGS -> showServerSettingsDialog()
                        com.directvc.app.AppGraph.UiRequest.BATTERY -> requestBatteryOptimizationExemptionIfNeeded()
                        com.directvc.app.AppGraph.UiRequest.CLOSE -> finish()
                    }
                } }
            )
            stopObservingGraph = { subscriptions.forEach { it() } }
            attachCurrentVideoSinks()
        }
        detachForeground = graph.foregroundUi.attach()
        if (currentUiState is UiState.InCall) startCallTimer()
        if (local.diagnosticsOpen) toggleDiagnosticsOverlay(true)
    }

    override fun onPause() {
        super.onPause()
        val interactive = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
        mediaAction { activeCallAttemptId?.let { mediaController.foreground(it, interactive && isInPictureInPictureMode) } }
        if (currentUiState is UiState.InCall) sendEffectiveVideoState()
    }

    override fun onResume() {
        super.onResume()
        com.directvc.log.DeviceLog.deleteExportedDiagnostics(this)
        refreshMediaPermissions()
        mediaAction { activeCallAttemptId?.let { mediaController.foreground(it, true) } }
        if (currentUiState is UiState.InCall) sendEffectiveVideoState()
    }

    override fun onStop() {
        super.onStop()
        detachUi(isChangingConfigurations)
    }

    private fun detachUi(replacing: Boolean = false) {
        detachForeground?.invoke(replacing)
        detachForeground = null
        stopObservingGraph?.invoke()
        stopObservingGraph = null
        detachVideo?.invoke()
        detachVideo = null
        stopCallTimer()
        diagTicker?.let(mainHandler::removeCallbacks)
        diagTicker = null
        chrome.detach()
        views.btnServerSettings.animate().cancel()
        views.settingsModalSheet.animate().cancel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        views.remoteVideoView.setScalingType(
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

    fun clampDisplayRefreshRate(fps: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                views.remoteVideoView.holder.surface?.let { surface ->
                    if (surface.isValid) {
                        surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                    }
                }
                views.localVideoView.holder.surface?.let { surface ->
                    if (surface.isValid) {
                        surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                    }
                }
            } catch (t: Throwable) {
                com.directvc.log.DeviceLog.logError("MainActivity", t.javaClass.simpleName)
            }
        }
    }

    override fun onDestroy() {
        detachUi()
        mainHandler.removeCallbacksAndMessages(null)
        chrome.detach()
        views.settingsModalSheet.animate().cancel()
        views.localVideoView.release()
        views.remoteVideoView.release()
        com.directvc.log.DeviceLog.flush()
        super.onDestroy()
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
