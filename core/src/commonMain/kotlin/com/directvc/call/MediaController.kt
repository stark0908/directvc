package com.directvc.call

import com.directvc.common.Observable
import com.directvc.common.typeName
import com.directvc.crypto.CryptoUtils
import com.directvc.ui.PeerMediaFacts
import com.directvc.ui.UiState

data class ShareRequest(val attemptId: String, val requestId: String)
enum class SharePhase { IDLE, CONSENT, STARTING, ACTIVE }

data class MediaModel(
    val attemptId: String? = null,
    val policy: LocalMediaPolicy = LocalMediaPolicy(hasAudioFocus = false, engineAvailable = false),
    val peer: PeerMediaFacts = PeerMediaFacts(),
    val share: ShareRequest? = null,
    val sharePhase: SharePhase = SharePhase.IDLE,
    val isFrontCamera: Boolean = false,
    val route: UiState.AudioDevice? = null,
    val availableRoutes: Set<UiState.AudioDevice> = emptySet(),
    val error: String? = null,
    val routeError: String? = null
) {
    val micMuted: Boolean get() = policy.isMicMuted
    val cameraOff: Boolean get() = policy.isCameraOff
    val hasFocus: Boolean get() = policy.hasAudioFocus
    val foreground: Boolean get() = policy.cameraForegroundAllowed
    val bandwidthPaused: Boolean get() = policy.bandwidthPaused
    val permissionsGranted: Boolean get() = policy.permissionsGranted
    val engineReady: Boolean get() = policy.engineAvailable
    val sharing: Boolean get() = sharePhase == SharePhase.ACTIVE
    val shareInProgress: Boolean get() = sharePhase == SharePhase.STARTING || sharing
    val audioEnabled: Boolean get() = policy.audioEnabled
    val cameraEnabled: Boolean get() = policy.cameraEnabled
    val screenEnabled: Boolean get() = policy.screenEnabled

    val restrictions: List<String> get() = buildList {
        if (!hasFocus && !micMuted) add("Mic paused – another app is using sound")
        if (!hasFocus && (shareInProgress || !cameraOff)) add("Video paused – another app is using sound")
        if (!foreground && !shareInProgress && !cameraOff) add("Camera paused – app in background")
        if (bandwidthPaused && (shareInProgress || !cameraOff)) add("Video paused – weak network")
        if (!permissionsGranted) add("Camera or microphone access is off")
        if (!engineReady && attemptId != null) add("Connecting sound and video…")
        if (!policy.videoAvailable && (shareInProgress || !cameraOff)) add("Your video can’t be sent")
        error?.let(::add)
        routeError?.let(::add)
    }

    fun applyTo(screen: UiState.InCall): UiState.InCall = peer.applyTo(screen).copy(
        isMicMuted = micMuted, isCameraOff = cameraOff, isScreenSharing = shareInProgress,
        audioDevice = route, isBluetoothAvailable = UiState.AudioDevice.BLUETOOTH in availableRoutes,
        mediaRestrictions = restrictions
    )
}

/** Main-thread media owner. Every asynchronous fact belongs to a call or a share request. */
class MediaController(
    private val shareStopped: (ShareRequest) -> Unit = {},
    private val permissionRemoved: (String) -> Unit = {},
    private val nextRequestId: () -> String = { CryptoUtils.randomId() }
) {
    val changes = Observable(MediaModel())
    val state: MediaModel get() = changes.value
    private var engine: MediaEngine? = null
    private var captureEngine: MediaEngine? = null
    private var shareCleanup: CallCleanup? = null

    fun begin(id: String, newCall: Boolean) {
        if (state.attemptId == id) return
        state.attemptId?.let(::end)
        changes.set(if (newCall) MediaModel(attemptId = id) else state.copy(
            attemptId = id, policy = state.policy.copy(engineAvailable = false, bandwidthPaused = false),
            share = null, sharePhase = SharePhase.IDLE, isFrontCamera = false, error = null
        ))
    }

    fun attachEngine(id: String, engine: MediaEngine?) {
        if (state.attemptId != id) return
        stopShare(id)
        this.engine = engine
        update(state.copy(isFrontCamera = false, policy = state.policy.copy(
            engineAvailable = engine?.let { !it.isClosed && it.isCipherVerified } == true,
            videoAvailable = engine?.isVideoSupported != false
        )))
    }

    fun refreshEngine(id: String) = change(id) {
        copy(policy = policy.copy(engineAvailable = engine?.let { !it.isClosed && it.isCipherVerified } == true))
    }
    fun mute(id: String, muted: Boolean) = change(id) { copy(policy = policy.copy(isMicMuted = muted)) }
    fun camera(id: String, off: Boolean) = change(id) { copy(policy = policy.copy(isCameraOff = off)) }
    fun cameraFacing(id: String, isFrontCamera: Boolean) {
        if (state.attemptId == id) changes.set(state.copy(isFrontCamera = isFrontCamera))
    }
    fun focus(id: String, granted: Boolean) = change(id) { copy(policy = policy.copy(hasAudioFocus = granted)) }
    fun foreground(id: String, allowed: Boolean) = change(id) { copy(policy = policy.copy(cameraForegroundAllowed = allowed)) }
    fun bandwidth(id: String, paused: Boolean) = change(id) { copy(policy = policy.copy(bandwidthPaused = paused)) }
    fun videoUnavailable(id: String) {
        change(id) { copy(policy = policy.copy(videoAvailable = false)) }
        stopShare(id)
    }
    fun peer(id: String, facts: PeerMediaFacts) {
        if (state.attemptId == id) changes.set(state.copy(peer = facts))
    }
    fun route(id: String, actual: UiState.AudioDevice?, available: Set<UiState.AudioDevice>, failed: Boolean = false) {
        if (state.attemptId == id) changes.set(state.copy(route = actual, availableRoutes = available,
            routeError = if (failed) "Couldn’t switch the sound" else null))
    }

    fun permissions(id: String, granted: Boolean) {
        if (state.attemptId != id) return
        val revoked = state.permissionsGranted && !granted
        // Disable tracks before the call owner begins releasing resources.
        try {
            update(state.copy(policy = state.policy.copy(permissionsGranted = granted)))
        } finally {
            if (revoked) permissionRemoved(id)
        }
    }

    fun requestShare(id: String): ShareRequest? {
        if (state.attemptId != id || !state.engineReady || !state.permissionsGranted || !state.policy.videoAvailable ||
            state.share != null || shareCleanup != null) return null
        val request = ShareRequest(id, nextRequestId())
        changes.set(state.copy(share = request, sharePhase = SharePhase.CONSENT, error = null))
        return request
    }

    fun consent(request: ShareRequest, granted: Boolean): Boolean {
        if (!current(request, SharePhase.CONSENT)) return false
        if (!granted) {
            stopShare(request.attemptId)
            return false
        }
        changes.set(state.copy(sharePhase = SharePhase.STARTING))
        return true
    }

    fun serviceResult(request: ShareRequest, ready: Boolean, startCapture: (MediaEngine) -> Unit) {
        if (!current(request, SharePhase.STARTING)) return
        val target = engine
        if (!ready || target == null || target.isClosed || !target.isCipherVerified) {
            stopShare(request.attemptId)
            changes.set(state.copy(error = "Couldn’t start screen sharing"))
            return
        }
        captureEngine = target
        try {
            startCapture(target)
            if (current(request, SharePhase.STARTING)) update(state.copy(sharePhase = SharePhase.ACTIVE))
            else {
                target.stopScreenShare()
                if (engine === target) apply()
            }
        } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("MediaShare", e.typeName)
            if (state.share == request) {
                stopShare(request.attemptId)
                changes.set(state.copy(error = "Couldn’t start screen sharing"))
            }
        }
    }

    fun projectionStopped(request: ShareRequest) {
        if (state.share == request) stopShare(request.attemptId)
    }

    fun stopShare(id: String) {
        if (state.attemptId != id) return
        val request = state.share
        if (shareCleanup == null && request != null) {
            val captured = captureEngine
            captureEngine = null
            // Invalidate first: projection callbacks may run while native stop is executing.
            changes.set(state.copy(share = null, sharePhase = SharePhase.IDLE))
            shareCleanup = CallCleanup(id, listOf({ captured?.stopScreenShare() }, { shareStopped(request) }))
        }
        shareCleanup?.run()
        shareCleanup = null
        apply()
    }

    fun end(id: String) {
        if (state.attemptId != id) return
        update(state.copy(policy = state.policy.copy(engineAvailable = false)))
        stopShare(id)
        engine = null
        changes.set(state.copy(attemptId = null, policy = state.policy.copy(engineAvailable = false)))
    }

    private fun current(request: ShareRequest, phase: SharePhase) =
        state.attemptId == request.attemptId && state.share == request && state.sharePhase == phase

    private fun change(id: String, transform: MediaModel.() -> MediaModel) {
        if (state.attemptId == id) update(state.transform())
    }
    private fun update(model: MediaModel) {
        changes.set(model)
        apply()
    }
    private fun apply() { state.policy.applyTo(engine, state.sharing) }
}
