package com.directvc.app

import com.directvc.call.CallEngine
import com.directvc.call.CallEngineEvents
import com.directvc.call.ShareRequest
import com.directvc.crypto.IdentitySigner
import com.directvc.media.CameraQualityTestControls
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.pairing.AppStorage
import com.directvc.session.SessionScheduler
import com.directvc.ui.UiState.AudioDevice

/** Everything the shared app logic needs from the device it runs on. */
interface AppPlatform {
    val debug: Boolean
    val storage: AppStorage
    val identitySigner: IdentitySigner
    val audio: CallAudio
    val network: CallNetwork
    val heat: CallHeat
    val callService: CallServiceControl

    /** Time that never jumps, in milliseconds. */
    fun elapsedMs(): Long
    /** Runs [action] on the thread that owns the shared logic; at once if already there. */
    fun runOnMain(action: () -> Unit)
    /** Always later, even when already on the owning thread. */
    fun postToMain(action: () -> Unit)
    /** Timers on the owning thread. Each scheduler keeps its own timers. */
    fun newScheduler(): SessionScheduler
    /** Work that must not delay the screen, one piece at a time. */
    fun runOnStatsThread(action: () -> Unit)

    fun hasCapturePermissions(): Boolean
    fun hasCallPermissions(): Boolean
    fun newSignalingClient(address: String, mode: String, listener: SignalingListener): SignalingClient
    fun newEngine(events: CallEngineEvents): CallEngine
    /** The engine whose video is to be shown, or null. */
    fun showVideoOf(engine: CallEngine?)
    fun showNotice(text: String)
    fun clearLogs()
    /** Debug builds only. */
    fun qualityTestControls(): CameraQualityTestControls
}

interface AudioFocusListener {
    fun onAudioFocusLost(attemptId: String)
    fun onAudioFocusGained(attemptId: String)
    fun onAudioRouteChanged(attemptId: String, actual: AudioDevice?, available: Set<AudioDevice>, failed: Boolean)
}

interface CallAudio {
    val currentRoute: AudioDevice?
    fun requestAudioFocus(id: String): Boolean
    fun abandonAudioFocus()
    fun routeAudioAutomatically()
    fun playConnectChime()
}

interface CallNetwork {
    fun acquireWifiLock()
    fun observeHandoverForDiagnostics()
    fun checkCurrentWifiSignal()
    fun releaseAll()
    fun getRecommendedStartingBitrateBps(): Int
}

fun interface ThermalListener {
    fun onThermalLimitChanged(limited: Boolean)
}

interface CallHeat {
    /** 0 is cool, 6 is a shutdown; null if unknown. */
    val lastStatus: Int?
    fun start()
    fun stop()
}

/** Keeps a call alive while its window is hidden, and shows that it is running. */
interface CallServiceControl {
    fun start(callId: String)
    fun transfer(previousCallId: String, callId: String?)
    fun stop(callId: String)
    fun sharing(request: ShareRequest, active: Boolean)
}
