package com.directvc.pairing

import com.directvc.crypto.CryptoUtils
import com.directvc.common.Observable
import com.directvc.log.DeviceLog
import com.directvc.net.SignalingClient
import com.directvc.net.SignalingListener
import com.directvc.ui.UiState
import org.json.JSONObject

/** Main-thread owner. Each transport listener captures its originating attempt. */
class PairingController(
    private val manager: PairingManager,
    private val clientFactory: (String, SignalingListener) -> SignalingClient,
    private val debug: Boolean = false
) {
    private val model = Observable(PairingModel())
    val state: PairingModel get() = model.value
    private val clients = mutableMapOf<String, SignalingClient>()
    private var protocolId: String? = null
    private val events = ArrayDeque<PairingEvent>()
    private var processing = false

    fun observe(observer: (PairingModel) -> Unit): () -> Unit = model.observe(observer)

    fun start(id: String, address: String): Boolean {
        if (!manager.canStartPairing()) return false
        dispatch(PairingEvent.Start(id, address))
        return true
    }

    fun cancel(mismatch: Boolean = false) {
        state.attemptId?.let { dispatch(PairingEvent.Cancel(it, mismatch)) }
    }

    fun dispatch(event: PairingEvent) {
        events.addLast(event)
        if (processing) return
        processing = true
        try {
            while (events.isNotEmpty()) {
                val nextEvent = events.removeFirst()
                val previous = state
                if (nextEvent is PairingEvent.Start) {
                    if (!manager.canStartPairing()) continue
                    previous.attemptId?.let { cleanup(it) }
                }
                val transition = reducePairing(previous, nextEvent)
                if (transition.state == previous && transition.effects.isEmpty()) continue
                val violation = pairingInvariant(transition.state) ?: when {
                    transition.state.phase == PairingPhase.COMPARE && manager.state != PairingState.COMPARE_CODE -> "P_PROTOCOL"
                    transition.state.phase == PairingPhase.CONFIRMING && manager.state != PairingState.CONFIRMING -> "P_PROTOCOL"
                    transition.state.phase == PairingPhase.APPROVAL && manager.pairedPhone() == null -> "P_RECORD"
                    transition.state.phase == PairingPhase.SAVE_FAILED && !manager.hasSaveFailure() -> "P_SAVE"
                    else -> null
                }
                if (violation != null) {
                    previous.attemptId?.let { cleanup(it) }
                    events.clear()
                    DeviceLog.logError("PairingInvariant", violation)
                    model.set(PairingModel(phase = PairingPhase.INTERNAL_ERROR))
                    if (debug) throw AssertionError(violation)
                    continue
                }
                DeviceLog.logTransition("PAIRING", previous.phase.name, nextEvent.javaClass.simpleName,
                    transition.state.phase.name, nextEvent.id, transition.effects.map { it.javaClass.simpleName })
                model.set(transition.state)
                transition.effects.forEach { execute(nextEvent.id, it) }
            }
        } finally {
            processing = false
        }
    }

    private fun cleanup(id: String) {
        if (protocolId == id) {
            protocolId = null
            manager.abortPairing("Pairing cancelled")
        }
        val client = clients.remove(id)
        try {
            client?.disconnect()
        } catch (e: Exception) {
            DeviceLog.logError("PairingCleanup", e.javaClass.simpleName)
        }
    }

    private fun execute(id: String, effect: PairingEffect) {
        if (effect == PairingEffect.Disconnect) {
            if (state.phase == PairingPhase.APPROVAL && protocolId == id) protocolId = null
            try {
                clients.remove(id)?.disconnect()
            } catch (e: Exception) {
                DeviceLog.logError("PairingDisconnect", e.javaClass.simpleName)
                dispatch(PairingEvent.Failure(id, "Pairing didn’t finish. Close the app, open it and try again."))
            }
            return
        }
        if (effect == PairingEffect.Abort) {
            cleanup(id)
            return
        }
        if (state.attemptId != id) return
        try {
            when (effect) {
                is PairingEffect.Connect -> {
                    val client = clientFactory(effect.address, listener(id))
                    clients[id] = client
                    client.connect()
                }
                PairingEffect.Begin -> {
                    protocolId = id
                    dispatch(PairingEvent.Began(id, manager.startPairing()))
                }
                is PairingEffect.SendCommit -> relay(id, JSONObject().put("t", "commit")
                    .put("c", CryptoUtils.toBase64Url(effect.bytes)))
                is PairingEffect.CheckCommit -> {
                    val reveal = manager.onPeerCommitmentReceived(effect.bytes)
                    dispatch(PairingEvent.LocalReveal(id, reveal.first, reveal.second))
                }
                is PairingEffect.SendReveal -> relay(id, JSONObject().put("t", "reveal")
                    .put("key", CryptoUtils.toBase64Url(effect.key)).put("nonce", CryptoUtils.toBase64Url(effect.nonce)))
                is PairingEffect.CheckReveal -> dispatch(PairingEvent.Code(id,
                    manager.onPeerRevealReceived(effect.key, effect.nonce)))
                PairingEffect.Sign -> dispatch(PairingEvent.Confirmed(id, manager.userConfirmedMatch()))
                is PairingEffect.SendConfirmation -> effect.payload.let {
                    clients[id]?.sendPairConfirm(it.keys, it.nonces, it.sig)
                }
                PairingEffect.Save -> dispatch(PairingEvent.Saved(id, manager.onPairingDone()))
                PairingEffect.Abort, PairingEffect.Disconnect -> Unit
            }
        } catch (e: Exception) {
            DeviceLog.logError("PairingEffect", e.javaClass.simpleName)
            dispatch(PairingEvent.Failure(id, "Pairing couldn’t be verified. Start again on both phones."))
        }
    }

    private fun relay(id: String, json: JSONObject) {
        clients[id]?.sendRelay(CryptoUtils.toBase64Url(json.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun listener(id: String) = object : SignalingListener {
        override fun onConnectedToServer() = Unit
        override fun onAuthOk() = dispatch(PairingEvent.Authenticated(id))
        override fun onPairReady() = dispatch(PairingEvent.Ready(id))
        override fun onPairDone() = dispatch(PairingEvent.Done(id))
        override fun onPairFailed(reason: String) = dispatch(PairingEvent.Failure(id, explain(reason)))
        override fun onServerUnreachable(error: String) = dispatch(PairingEvent.Unreachable(id))
        override fun onAuthFailed(code: Int, reason: String) {
            dispatch(if (code == 4403) PairingEvent.Closed(id) else PairingEvent.Failure(id, explain(reason)))
        }
        override fun onConnectionReplaced() = dispatch(PairingEvent.Failure(id, "Pairing was interrupted. Start again on both phones."))
        override fun onInvalidServerAddress(error: String) = dispatch(PairingEvent.Failure(id, error))
        override fun onRelayMessageReceived(dataBase64: String, from: PeerKey?) {
            if (state.attemptId != id) return
            try {
                val json = JSONObject(String(CryptoUtils.fromBase64Url(dataBase64), Charsets.UTF_8))
                when (json.optString("t")) {
                    "commit" -> dispatch(PairingEvent.Commitment(id, CryptoUtils.fromBase64Url(json.getString("c"))))
                    "reveal" -> dispatch(PairingEvent.Reveal(id, CryptoUtils.fromBase64Url(json.getString("key")),
                        CryptoUtils.fromBase64Url(json.getString("nonce"))))
                }
            } catch (e: Exception) {
                DeviceLog.logError("PairingRelay", e.javaClass.simpleName)
                dispatch(PairingEvent.Failure(id, "Something went wrong while pairing. Start again on both phones."))
            }
        }
    }
}

/** The server's own words are for the log. */
private fun explain(reason: String): String {
    DeviceLog.logError("Pairing", reason.take(80))
    return when (reason) {
        "peer disconnected during pairing" ->
            "The other person stopped pairing, or their connection dropped. Ask them before you try again."
        "another pairing is waiting for approval" ->
            "Someone else is waiting for approval. Approve or cancel that pairing on the server first."
        else -> "Start pairing again on both phones."
    }
}

fun PairingModel.screen(): UiState.Pairing = when {
    retrying -> UiState.Pairing.ServerUnreachable
    else -> when (phase) {
        PairingPhase.IDLE -> UiState.Pairing.EnterAddress
        PairingPhase.CONNECTING -> UiState.Pairing.Connecting
        PairingPhase.WAITING -> UiState.Pairing.WaitingForPeer
        PairingPhase.COMPARE, PairingPhase.SIGNING -> UiState.Pairing.CompareCode(code ?: "", attemptId)
        PairingPhase.CONFIRMING, PairingPhase.SAVING -> UiState.Pairing.Confirming
        PairingPhase.APPROVAL -> UiState.Pairing.AwaitingApproval(code ?: "")
        PairingPhase.SAVE_FAILED -> UiState.Pairing.SaveFailed
        PairingPhase.CLOSED -> UiState.Pairing.WindowClosed
        PairingPhase.FAILED -> UiState.Pairing.Failed(reason ?: "Start pairing again on both phones.")
        PairingPhase.INTERNAL_ERROR -> UiState.Pairing.InternalError
        else -> UiState.Pairing.ExchangingCodes
    }
}
