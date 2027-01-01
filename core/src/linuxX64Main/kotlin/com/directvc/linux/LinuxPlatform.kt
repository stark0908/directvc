@file:OptIn(ExperimentalForeignApi::class)

package com.directvc.linux

import com.directvc.app.AppCoordinator
import com.directvc.app.AppPlatform
import com.directvc.app.CallAudio
import com.directvc.app.CallHeat
import com.directvc.app.CallNetwork
import com.directvc.app.CallServiceControl
import com.directvc.call.CallEngine
import com.directvc.call.CallEngineEvents
import com.directvc.call.ShareRequest
import com.directvc.door.DV_SOCKET_CLOSED
import com.directvc.door.DV_SOCKET_FAILED
import com.directvc.door.DV_SOCKET_OPEN
import com.directvc.door.DV_SOCKET_TEXT
import com.directvc.log.DeviceLog
import com.directvc.media.CameraQualityTestControls
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.net.Socket
import com.directvc.net.SocketListener
import com.directvc.ui.UiState.AudioDevice
import kotlinx.cinterop.ExperimentalForeignApi

/** The app half of door.h: everything except the engine. */
interface AppDoor {
    fun openSocket(id: Long, url: String)
    fun send(id: Long, text: String): Boolean
    fun closeSocket(id: Long, code: Int, reason: String)
    fun cancelSocket(id: Long)
    fun show(name: String, json: String)
    fun chime()
    fun inCall(running: Boolean)
}

/** This laptop as the shared logic sees it. */
class LinuxPlatform(
    private val door: AppDoor,
    private val engines: EngineDoor,
    private val loop: MainLoop,
    private val log: FileLog?,
    private val clock: () -> Long,
    override val storage: FileStorage,
    override val identitySigner: KeyringSigner,
    override val debug: Boolean
) : AppPlatform {
    /** Set right after the coordinator exists; nothing here reports back before that. */
    lateinit var owner: AppCoordinator

    private var nextId = 1L
    private val sockets = mutableMapOf<Long, ServerSocket>()
    private var engine: Pair<Long, LinuxEngine>? = null

    override fun elapsedMs() = clock()
    override fun runOnMain(action: () -> Unit) = loop.run(action)
    override fun postToMain(action: () -> Unit) = loop.post(action)
    override fun newScheduler() = loop.newScheduler()
    /** Reading one report takes well under a millisecond here, so it needs no thread of its own. */
    override fun runOnStatsThread(action: () -> Unit) = loop.post(action)

    /** Desktop Linux has no such permissions; a missing camera or microphone shows up when it is opened. */
    override fun hasCapturePermissions() = true
    override fun hasCallPermissions() = true

    override fun newSignalingClient(address: String, mode: String, listener: SignalingListener) =
        SignalingClient(address, identitySigner, mode, listener, { url, events -> ServerSocket(url, events) },
            loop.newScheduler(), loop::run)

    private inner class ServerSocket(url: String, private val events: SocketListener) : Socket {
        val id = nextId++
        init {
            sockets[id] = this
            door.openSocket(id, url)
        }
        override fun send(text: String) = id in sockets && door.send(id, text)
        override fun close(code: Int, reason: String) { if (id in sockets) door.closeSocket(id, code, reason) }
        override fun cancel() { if (sockets.remove(id) != null) door.cancelSocket(id) }

        fun onEvent(kind: Int, number: Int, text: String) = when (kind) {
            DV_SOCKET_OPEN -> events.onOpen(this)
            DV_SOCKET_TEXT -> events.onMessage(this, text)
            DV_SOCKET_CLOSED -> { sockets.remove(id); events.onClosed(this, number, text) }
            DV_SOCKET_FAILED -> { sockets.remove(id); events.onFailure(this, SocketFailure(text)) }
            else -> Unit
        }
    }
    private class SocketFailure(kind: String) : Exception(kind)

    fun onSocketEvent(id: Long, kind: Int, number: Int, text: String) { sockets[id]?.onEvent(kind, number, text) }

    override fun newEngine(events: CallEngineEvents): CallEngine {
        val id = nextId++
        return LinuxEngine(id, engines, loop.newScheduler(), events, picker).also { engine = id to it }
    }

    fun onEngineEvent(id: Long, kind: Int, request: Long, number: Int, extra: String, text: String) {
        engine?.takeIf { it.first == id }?.second?.onEvent(kind, request, number, extra, text)
    }

    override fun showVideoOf(engine: CallEngine?) = engines.show(if (engine == null) 0 else this.engine?.first ?: 0)

    /** The share whose screen the user is picking now, and the engine that asks. */
    private var picking: Pair<ShareRequest, LinuxEngine>? = null
    private val picker = object : LinuxEngine.ScreenPicker {
        override fun picked(width: Int, height: Int) {
            val (request, asking) = picking ?: return
            picking = null
            owner.startScreenSharing(request) { (it as LinuxEngine).startScreenShare(width, height) }
            // The share may have ended while the user was picking. Then nothing may go on capturing.
            if (owner.mediaController.state.share != request) asking.cancelPick()
        }
        override fun gone() {
            picking?.let { (request, _) -> owner.mediaController.consent(request, false) }
            picking = null
            owner.mediaController.state.share?.let(owner::onScreenCaptureStopped)
        }
    }

    /** Starts or stops sharing. The user picks the screen in a window of the system. */
    fun toggleScreenSharing() {
        val media = owner.mediaController
        val running = engine?.second ?: return
        if (media.state.share != null) return owner.stopScreenSharing()
        picking = (media.state.attemptId?.let(media::requestShare) ?: return) to running
        running.pickScreen()
    }

    override fun showNotice(text: String) = door.show("notice", UiJson.text(text))
    override fun clearLogs() {
        DeviceLog.clearTransitions()
        log?.clear()
    }
    override fun qualityTestControls() = CameraQualityTestControls()

    override val audio = object : CallAudio {
        override val currentRoute: AudioDevice? = null // the desktop's own sound menu chooses
        override fun requestAudioFocus(id: String) = true
        override fun abandonAudioFocus() {}
        override fun routeAudioAutomatically() {}
        override fun playConnectChime() = door.chime()
    }

    override val network = object : CallNetwork {
        override fun acquireWifiLock() {}
        override fun observeHandoverForDiagnostics() {}
        override fun checkCurrentWifiSignal() {}
        override fun releaseAll() {}
        override fun getRecommendedStartingBitrateBps() = 2_500_000 // as the phones do on Wi-Fi
    }

    override val heat = object : CallHeat {
        override val lastStatus: Int? = null // laptops slow themselves down
        override fun start() {}
        override fun stop() {}
    }

    override val callService = object : CallServiceControl {
        override fun start(callId: String) = door.inCall(true)
        override fun transfer(previousCallId: String, callId: String?) {}
        override fun stop(callId: String) = door.inCall(false)
        override fun sharing(request: ShareRequest, active: Boolean) {
            if (active) owner.sharingRequests.complete(request, true)
            else if (picking?.first == request) {
                picking?.second?.cancelPick()
                picking = null
            }
        }
    }
}
