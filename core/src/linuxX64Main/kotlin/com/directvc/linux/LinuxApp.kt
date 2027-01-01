package com.directvc.linux

import com.directvc.app.AppCoordinator
import com.directvc.app.UiRequest
import com.directvc.call.CallEvent
import com.directvc.call.CallPhase
import com.directvc.common.typeName
import com.directvc.crypto.CryptoUtils
import com.directvc.json.JSONObject
import com.directvc.log.DeviceLog
import com.directvc.media.VideoQualityMode
import com.directvc.net.ServerAddress
import com.directvc.pairing.PeerKey
import com.directvc.ui.UiAction

/** The running app: passes what the user does to the shared logic, and its state to the window. */
class LinuxApp(private val platform: LinuxPlatform, private val door: AppDoor) {
    val coordinator = AppCoordinator(platform).also { platform.owner = it }
    private var shown = ""
    private var detach: ((Boolean) -> Unit)? = null

    fun start() {
        coordinator.uiRequest.observe { it?.let(::onRequest) }
        detach = coordinator.foregroundUi.attach()
        coordinator.onPermissionsReady()
        showState()
    }

    fun stop() {
        val call = coordinator.callController
        call.state.attemptId?.let { id ->
            call.dispatch(when (call.state.phase) {
                CallPhase.OUTGOING -> CallEvent.Cancel(id)
                CallPhase.INCOMING -> CallEvent.Decline(id)
                else -> CallEvent.End(id, notifyPeer = true)
            })
        }
        detach?.invoke(false)
        coordinator.signalingClient?.disconnect()
    }

    private var showsDiagnostics = false

    /** Called after every event, so the window always shows the latest facts. */
    fun showState() {
        val next = UiJson.state(coordinator, showsDiagnostics)
        if (next == shown) return
        shown = next
        door.show("state", next)
    }

    private fun onRequest(request: UiRequest) {
        if (!coordinator.consumeUiRequest(request)) return
        when (request) {
            UiRequest.PERMISSIONS, UiRequest.BATTERY -> Unit // phones only
            UiRequest.RESET -> door.show("ask", JSONObject().put("what", "reset").toString())
            UiRequest.SETTINGS -> door.show("ask", JSONObject().put("what", "settings").toString())
            UiRequest.CLOSE -> door.show("ask", JSONObject().put("what", "close").toString())
        }
    }

    fun onAction(text: String) {
        try {
            val json = JSONObject(text)
            val name = json.getString("do")
            val action = UiJson.action(name, json, coordinator.screen.value)
            if (action != null) perform(action) else other(name, json)
        } catch (e: Exception) {
            DeviceLog.logError("UiAction", e.typeName)
        }
    }

    /** An error's button may itself be one of the actions the window handles. */
    private fun perform(action: UiAction) = when (action) {
        UiAction.ResetPairing -> onAskReset()
        else -> coordinator.dispatchUiAction(action)
    }

    private fun onAskReset() = coordinator.requestUi(UiRequest.RESET)

    private fun other(name: String, json: JSONObject) {
        when (name) {
            "back" -> { coordinator.backToPhoneList() }
            "mic" -> coordinator.toggleMic()
            "camera" -> coordinator.toggleCamera()
            "next_camera" -> coordinator.switchCamera()
            "share" -> platform.toggleScreenSharing()
            "end" -> coordinator.callController.state.attemptId?.let {
                coordinator.callController.dispatch(CallEvent.End(it, notifyPeer = true))
            }
            "quality" -> VideoQualityMode.values().firstOrNull { it.name == json.getString("mode") }?.let(coordinator::setLocalVideoQualityMode)
            "address" -> saveAddress(json.getString("address").trim())
            "remove" -> coordinator.removePhone(PeerKey.of(CryptoUtils.fromBase64Url(json.getString("key"))))
            "reset" -> reset()
            "diagnostics" -> showsDiagnostics = json.optBoolean("open", false)
            "ask_reset" -> onAskReset()
            else -> DeviceLog.logError("UiAction", "Unknown")
        }
    }

    private fun saveAddress(address: String) {
        if (coordinator.callController.state.isLive) return
        if (!ServerAddress.isValid(address)) {
            return coordinator.showErrorState("Check the server address", "It should start with wss://", "Back",
                UiAction.RestoreScreen(coordinator.idleState()))
        }
        coordinator.storage.setServerUrl(address)
        coordinator.signalingClient?.disconnect()
        if (coordinator.pairingManager.isPairedAndLocked()) coordinator.startCallFlow() else coordinator.startPairingFlow()
    }

    /** The window has already asked the user to confirm. */
    private fun reset() {
        val pairing = coordinator.pairingConnectionController
        if (coordinator.callController.state.isLive || !pairing.beginReset()) return
        if (pairing.completeReset(confirmed = true)) coordinator.finishIdentityReset() else coordinator.showPairingProblem()
    }
}
