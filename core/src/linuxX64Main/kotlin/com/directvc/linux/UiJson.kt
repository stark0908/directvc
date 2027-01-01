package com.directvc.linux

import com.directvc.app.AppCoordinator
import com.directvc.json.JSONArray
import com.directvc.json.JSONObject
import com.directvc.pairing.PairingRecordStatus
import com.directvc.pairing.PeerKey
import com.directvc.ui.UiAction
import com.directvc.ui.UiState
import com.directvc.ui.CallDiagnosticsCollector
import com.directvc.ui.CallDiagnosticsPage
import com.directvc.ui.UiState.Pairing
import com.directvc.ui.Wording

/** The screens as plain values for Qt, and the user's actions back. Keys travel in the phones' usual spelling. */
internal object UiJson {
    fun text(value: String) = JSONObject().put("text", value).toString()

    /** Everything a window shows. Worked out again after each event; the caller drops repeats. */
    fun state(app: AppCoordinator, showsDiagnostics: Boolean = false): String {
        val media = app.mediaChanges.value
        val model = app.appPresenter.screen(app.screen.value, app.callController.state)
        val live = app.callController.state.isLive
        val phones = app.pairingManager.book()?.peers.orEmpty()
        val canManage = !live && !app.pairingController.state.running
        return JSONObject()
            .put("screen", screen(model.state))
            .put("phone", model.state.shownPhoneName)
            .put("callId", model.callAttemptId)
            .put("canCancel", model.canCancelCall)
            .put("live", live)
            .put("diagnostics", if (showsDiagnostics) diagnostics() else null)
            .put("back", back(app))
            .put("time", if (live) app.getFormattedCallDuration() else null)
            .put("server", app.presence.value.first)
            .put("peer", app.presence.value.second.name)
            .put("advisory", app.advisory.value.name)
            .put("front", media.isFrontCamera)
            .put("share", media.sharePhase.name)
            .put("viewed", app.navigation.viewed?.key?.encoded)
            .put("address", app.storage.getServerUrl())
            .put("quality", app.storage.getVideoQualityMode().name)
            .put("damaged", app.pairingManager.recordStatus() == PairingRecordStatus.DAMAGED)
            .put("canManage", canManage)
            .put("canPair", canManage && phones.isNotEmpty() && app.pairingManager.canStartPairing())
            .put("phones", JSONArray(phones.map { JSONObject().put("key", it.key.encoded).put("name", it.name).put("approved", it.approved) }))
            .toString()
    }

    private fun diagnostics(): JSONObject {
        val snapshot = CallDiagnosticsCollector.latestSnapshot
        val page = CallDiagnosticsPage.of(snapshot)
        return JSONObject().put("intro", CallDiagnosticsPage.INTRO)
            .put("copy", CallDiagnosticsCollector.formatTelemetryText(snapshot))
            .put("chips", JSONArray(page.chips.map { JSONObject().put("text", it.text).put("tone", it.tone.name) }))
            .put("sections", JSONArray(page.sections.map { section ->
                JSONObject().put("title", section.title).put("rows", JSONArray(section.rows.map {
                    JSONObject().put("label", it.label).put("value", it.value).put("tone", it.tone.name)
                }))
            }))
    }

    /** The action of the Back button, or null. The same as the phone's Back gesture. */
    private fun back(app: AppCoordinator): String? {
        val shown = app.screen.value
        return when {
            app.callController.state.isLive -> null
            app.canGoBack -> "back"
            shown is UiState.NamePhone -> "idle"
            shown is Pairing && shown != Pairing.EnterAddress && shown !is Pairing.ServerRejected -> "leave_pairing"
            else -> null
        }
    }

    /** The name of the text in strings.xml, or the text itself. */
    private fun key(said: String) = Wording.of(said)?.name?.lowercase() ?: said

    fun screen(state: UiState): JSONObject {
        fun of(type: String) = JSONObject().put("type", type)
        return when (state) {
            is UiState.PermissionRequired -> of("PermissionRequired")
            is Pairing -> pairing(state)
            is UiState.NamePhone -> of("NamePhone").put("key", state.key.encoded).put("name", state.name).put("earlier", state.isEarlier)
            is UiState.ConnectingToServer -> of("ConnectingToServer").put("retry", state.retryCount > 0)
            is UiState.PhoneList -> of("PhoneList").put("serverLost", state.serverLost).put("phones", JSONArray(state.phones.map {
                JSONObject().put("key", it.key.encoded).put("name", it.name).put("status", it.status.name)
            }))
            is UiState.Standby -> of("Standby").put("title", key(state.peerLabel)).put("message", key(state.substatus))
                .put("presence", state.presence.name).put("action", key(state.actionText)).put("canCall", state.canCall)
                .put("waitsForNamed", state.waitsForNamed).put("name", state.phoneName)
            is UiState.OutgoingCall -> of("OutgoingCall").put("name", state.peerName).put("id", state.attemptId)
            is UiState.IncomingCall -> of("IncomingCall").put("name", state.peerName).put("id", state.attemptId)
            is UiState.Connecting -> of("Connecting").put("message", key(state.stepMessage))
            is UiState.InCall -> of("InCall").put("video", state.isVideo).put("reconnecting", state.isReconnecting)
                .put("micMuted", state.isMicMuted).put("cameraOff", state.isCameraOff).put("sharing", state.isScreenSharing)
                .put("peerCameraOff", state.isRemoteCameraOff).put("peerMicMuted", state.isRemoteMicMuted)
                .put("peerVideoPaused", state.isRemoteVideoPaused).put("peerOnHold", state.isRemoteOnHold)
                .put("notes", JSONArray(state.mediaRestrictions))
            is UiState.CallEnded -> of("CallEnded").put("title", key(state.title)).put("message", key(state.substatus))
                .put("duration", state.durationText).put("id", state.attemptId)
            is UiState.Error -> of("Error").put("title", key(state.title)).put("message", key(state.message)).put("action", key(state.actionText))
        }
    }

    private fun pairing(state: Pairing): JSONObject = JSONObject().put("type", when (state) {
        Pairing.EnterAddress -> "EnterAddress"
        Pairing.Connecting -> "PairingConnecting"
        Pairing.WaitingForPeer -> "WaitingForPeer"
        Pairing.ExchangingCodes -> "ExchangingCodes"
        Pairing.Confirming -> "Confirming"
        Pairing.WindowClosed -> "WindowClosed"
        Pairing.ServerUnreachable -> "PairingServerUnreachable"
        Pairing.SaveFailed -> "SaveFailed"
        Pairing.DamagedRecord -> "DamagedRecord"
        Pairing.InternalError -> "InternalError"
        is Pairing.CompareCode -> "CompareCode"
        is Pairing.AwaitingApproval -> "AwaitingApproval"
        is Pairing.ServerRejected -> "ServerRejected"
        is Pairing.Failed -> "PairingFailed"
    }).apply {
        when (state) {
            is Pairing.CompareCode -> put("code", state.code).put("id", state.attemptId)
            is Pairing.AwaitingApproval -> put("code", state.code).put("checking", state.checking)
            is Pairing.Failed -> put("reason", key(state.reason))
            else -> Unit
        }
    }

    /** Null for what is not a [UiAction], or not for the screen that is shown now. */
    fun action(name: String, json: JSONObject, shown: UiState): UiAction? {
        fun id() = json.getString("id")
        fun key() = PeerKey.of(com.directvc.crypto.CryptoUtils.fromBase64Url(json.getString("key")))
        return when (name) {
            "start_pairing" -> UiAction.StartPairing
            "match" -> UiAction.MatchCode(id())
            "reject" -> UiAction.RejectCode(id())
            "check_approval" -> UiAction.CheckApproval
            "retry_save" -> UiAction.RetryPairingSave
            "show_pairing" -> UiAction.ShowPairing
            "leave_pairing" -> UiAction.LeavePairing
            "pair_again" -> UiAction.PairAgain
            "rename" -> UiAction.RenamePhone(key(), json.getString("name"))
            "edit_name" -> UiAction.EditPhoneName(key())
            "open" -> UiAction.OpenPhone(key())
            "idle" -> UiAction.ShowIdle
            "dismiss" -> UiAction.DismissOutcome
            "call" -> UiAction.StartCall
            "accept" -> UiAction.AcceptCall(id())
            "decline" -> UiAction.DeclineCall(id())
            "cancel" -> UiAction.CancelCall(id())
            "call_again" -> UiAction.CallAgain(id())
            "return" -> UiAction.ReturnToStandby(id())
            "reconnect" -> UiAction.Reconnect
            "error_action" -> (shown as? UiState.Error)?.action
            else -> null
        }
    }
}
