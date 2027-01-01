package com.directvc.session

import com.directvc.common.Lock
import com.directvc.common.hold
import com.directvc.common.typeName
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import com.directvc.json.JSONObject
import com.directvc.log.DeviceLog
import kotlin.concurrent.Volatile

enum class RouterState {
    IDLE,
    HANDSHAKING,
    ACTIVE,
    FAILED
}

interface SessionRouterListener {
    fun sendRelayMessage(json: JSONObject)
    fun sendTerminalMessage(json: JSONObject) = sendRelayMessage(json)
    fun onEndCallReceived() {}
    fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (sdp: String) -> Unit)
    fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (sdp: String) -> Unit)
    fun onAnswerReceived(sdp: String, gen: Int)
    fun onIceCandidateReceived(mid: String, mline: Int, cand: String)
    fun onEndOfCandidates()
    fun onSessionActivated(isOfferer: Boolean)
    fun onSessionReplaced(isOfferer: Boolean)
    fun onProtocolMismatch(error: String)
    fun onHandshakeFailed(reason: String)
    fun onHandshakeTimeout()
    fun onPeerSignatureVerified() {}
}

/**
 * Decoupled Session Router (Section 2.1, 2.2, 3.2, 7.3).
 *
 * Handles:
 * - Deterministic offerer / answerer routing.
 * - End-to-end handshake flow without resending: lost hello / sig recover via 15s timeout.
 * - Rejection of duplicate hello (same nonce).
 * - Restart of unfinished handshake when hello arrives with a new nonce (prevents transcript deadlock).
 * - Forged hello during active session: retains active session keys, only updating when a new signature verifies.
 * - Dropping of pre-sig enc messages on offerer without aborting.
 * - Crash rejoin without pairing.
 * - ICE restart with 5s retry and higher gen until 60s recovery window ends.
 * - Candidate trickle and end-of-candidates signaling (cand == "").
 */
class SessionRouter(
    val localSigner: IdentitySigner,
    val pinnedPeerPublicKey: ByteArray,
    val listener: SessionRouterListener,
    val scheduler: SessionScheduler
) {
    private val lock = Lock()

    @Volatile
    var state: RouterState = RouterState.IDLE
        private set

    @Volatile
    var activeHandshakeManager: SessionHandshakeManager? = null
        private set

    @Volatile
    var currentHandshakeManager: SessionHandshakeManager? = null
        private set

    @Volatile
    var pendingHandshakeManager: SessionHandshakeManager? = null
        private set

    @Volatile
    var lastReceivedHelloNonce: String? = null
        private set

    @Volatile
    var iceGeneration: Int = 1
        private set

    private val pendingEarlyIceCandidates = mutableListOf<Triple<String, Int, String>>()
    private var pendingEarlyEndOfCandidates = false

    private val handshakeTimeoutToken = Any()
    private val pendingHandshakeTimeoutToken = Any()
    private val iceRetryToken = Any()

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 15_000L
        const val ICE_RESTART_RETRY_MS = 5_000L
    }

    val isOfferer: Boolean =
        CryptoUtils.compareByteArrays(localSigner.publicKeyDer, pinnedPeerPublicKey) < 0

    fun startHandshake() {
        lock.hold {
            if (state == RouterState.ACTIVE) {
                return
            }
            DeviceLog.logHandshake("START_HANDSHAKE")
            state = RouterState.HANDSHAKING
            cancelHandshakeTimeout()
            cancelIceRestartRetry()
            lastReceivedHelloNonce = null
            pendingEarlyIceCandidates.clear()
            pendingEarlyEndOfCandidates = false

            currentHandshakeManager?.eraseSession()
            val hm = SessionHandshakeManager(localSigner, pinnedPeerPublicKey)
            currentHandshakeManager = hm

            val hello = hm.startSession()
            DeviceLog.logHandshake("HELLO_SENT")
            listener.sendRelayMessage(hello)

            scheduler.postDelayed(HANDSHAKE_TIMEOUT_MS, handshakeTimeoutToken) {
                lock.hold {
                    if (state == RouterState.HANDSHAKING) {
                        DeviceLog.logHandshake("HANDSHAKE_TIMEOUT")
                        reset()
                        listener.onHandshakeTimeout()
                    }
                }
            }
        }
    }

    fun onRelayMessageReceived(base64Data: String) {
        lock.hold {
            val rawBytes = try {
                CryptoUtils.fromBase64Url(base64Data)
            } catch (e: Exception) {
                DeviceLog.logError("SessionRouter", e.typeName)
                return
            }
            val json = try {
                JSONObject(rawBytes.decodeToString())
            } catch (e: Exception) {
                DeviceLog.logError("SessionRouter", e.typeName)
                return
            }
            onRelayMessageReceived(json)
        }
    }

    fun onRelayMessageReceived(json: JSONObject) {
        lock.hold {
            when (json.optString("t")) {
                "hello" -> handleHello(json)
                "sig" -> handleSig(json)
                "enc" -> handleEnc(json)
            }
        }
    }

    private fun handleHello(json: JSONObject) {
        val proto = json.optInt("proto", 0)
        if (proto != SessionCrypto.PROTO_VERSION) {
            listener.onProtocolMismatch("Protocol version mismatch: peer has $proto, expected ${SessionCrypto.PROTO_VERSION}")
            return
        }

        val peerNonceB64 = json.optString("n", "")
        if (peerNonceB64.isEmpty()) return

        DeviceLog.logHandshake("HELLO_RECEIVED")

        // 1. Duplicate check: same nonce is ignored completely (Section 2.1 & 7.3)
        if (peerNonceB64 == lastReceivedHelloNonce) {
            return
        }

        // 2. Active session check (crash rejoin or forged hello during active call)
        if (state == RouterState.ACTIVE && activeHandshakeManager != null) {
            // Section 2.1: An active session keeps its keys and is replaced only after the new signature verifies.
            cancelPendingHandshakeTimeout()
            pendingHandshakeManager?.eraseSession()

            val pending = SessionHandshakeManager(localSigner, pinnedPeerPublicKey)
            pendingHandshakeManager = pending
            schedulePendingHandshakeTimeout()

            val myHello = pending.startSession()

            val sigJson = try {
                pending.handlePeerHello(json)
            } catch (e: Exception) {
                DeviceLog.logError("SessionRouter", e.typeName)
                cancelPendingHandshakeTimeout()
                pendingHandshakeManager?.eraseSession()
                pendingHandshakeManager = null
                return
            }
            lastReceivedHelloNonce = peerNonceB64
            DeviceLog.logHandshake("HELLO_SENT")
            DeviceLog.logHandshake("SIG_SENT")
            listener.sendRelayMessage(myHello)
            listener.sendRelayMessage(sigJson)

            // Requirement 6: Until the new signature verifies, the phone creates NO offer
            // and changes NO WebRTC state.
            return
        }

        // 3. Unfinished handshake: peer restarted with new nonce or initial peer hello
        val hm: SessionHandshakeManager
        var freshHelloToSend: JSONObject? = null

        if (lastReceivedHelloNonce != null && peerNonceB64 != lastReceivedHelloNonce) {
            // Discard unfinished handshake and reply with fresh hello (Section 2.1)
            currentHandshakeManager?.eraseSession()
            val fresh = SessionHandshakeManager(localSigner, pinnedPeerPublicKey)
            currentHandshakeManager = fresh
            freshHelloToSend = fresh.startSession()
            hm = fresh
        } else if (currentHandshakeManager == null) {
            val fresh = SessionHandshakeManager(localSigner, pinnedPeerPublicKey)
            currentHandshakeManager = fresh
            freshHelloToSend = fresh.startSession()
            hm = fresh
        } else {
            hm = currentHandshakeManager!!
        }

        lastReceivedHelloNonce = peerNonceB64
        val sigJson = try {
            hm.handlePeerHello(json)
        } catch (e: Exception) {
            DeviceLog.logError("SessionRouter", e.typeName)
            listener.onHandshakeFailed(e.message ?: "Failed to process hello")
            return
        }

        if (freshHelloToSend != null) {
            DeviceLog.logHandshake("HELLO_SENT")
            listener.sendRelayMessage(freshHelloToSend)
        }
        DeviceLog.logHandshake("SIG_SENT")
        listener.sendRelayMessage(sigJson)
        flushPendingEarlyCandidates(hm)

        if (hm.isOfferer) {
            iceGeneration = 1
            listener.onCreateOffer(iceGeneration, isIceRestart = false) { offerSdp ->
                lock.hold {
                    if (currentHandshakeManager !== hm && activeHandshakeManager !== hm) return@hold
                    val encOffer = hm.createEncryptedOffer(offerSdp, iceGeneration)
                    listener.sendRelayMessage(encOffer)
                }
            }
        }
    }

    private fun handleSig(json: JSONObject) {
        DeviceLog.logHandshake("SIG_RECEIVED")
        // Case 1: Pending handshake staged while active session was running (rejoin / re-handshake)
        val pending = pendingHandshakeManager
        if (pending != null) {
            try {
                pending.handlePeerSig(json)
                DeviceLog.logHandshake("SIG_VERIFIED")
                DeviceLog.logHandshake("SESSION_ACTIVE")
                // Peer signature successfully verified! Safe to replace active session keys
                cancelPendingHandshakeTimeout()

                // Requirement 6 & Section 2.1:
                // Once the signature verifies, the old peer connection is closed and a new one is created.
                listener.onSessionReplaced(pending.isOfferer)

                activeHandshakeManager?.eraseSession()
                activeHandshakeManager = pending
                pendingHandshakeManager = null
                state = RouterState.ACTIVE
                cancelHandshakeTimeout()
                flushPendingEarlyCandidates(pending)

                if (activeHandshakeManager!!.isOfferer) {
                    iceGeneration = 1
                    listener.onCreateOffer(iceGeneration, isIceRestart = false) { offerSdp ->
                        lock.hold {
                            if (activeHandshakeManager !== pending) return@hold
                            val encOffer = pending.createEncryptedOffer(offerSdp, iceGeneration)
                            listener.sendRelayMessage(encOffer)
                        }
                    }
                } else {
                    val held = activeHandshakeManager!!.processHeldOffer()
                    if (held != null) {
                        val gen = held.optInt("gen", 1)
                        val sdp = held.getString("sdp")
                        listener.onOfferReceived(sdp, gen) { answerSdp ->
                            lock.hold {
                                if (activeHandshakeManager !== pending) return@hold
                                val encAns = pending.createEncryptedAnswer(answerSdp, sdp, gen)
                                listener.sendRelayMessage(encAns)
                            }
                        }
                    }
                }
                listener.onSessionActivated(activeHandshakeManager!!.isOfferer)
            } catch (e: Exception) {
                DeviceLog.logError("SessionRouter", e.typeName)
                // Forged hello or invalid sig: discard pending without disturbing active session
                cancelPendingHandshakeTimeout()
                pending.eraseSession()
                pendingHandshakeManager = null
            }
            return
        }

        // Case 2: Normal initial handshake
        val hm = currentHandshakeManager ?: return
        try {
            hm.handlePeerSig(json)
            DeviceLog.logHandshake("SIG_VERIFIED")
            cancelHandshakeTimeout()

            if (!hm.isOfferer) {
                val held = hm.processHeldOffer()
                if (held != null) {
                    val gen = held.optInt("gen", 1)
                    val sdp = held.getString("sdp")
                    listener.onOfferReceived(sdp, gen) { answerSdp ->
                        lock.hold {
                            if (currentHandshakeManager !== hm && activeHandshakeManager !== hm) return@hold
                            val encAns = hm.createEncryptedAnswer(answerSdp, sdp, gen)
                            listener.sendRelayMessage(encAns)
                            activeHandshakeManager = hm
                            currentHandshakeManager = null
                            state = RouterState.ACTIVE
                            DeviceLog.logHandshake("SESSION_ACTIVE")
                            listener.onSessionActivated(false)
                        }
                    }
                }
            } else {
                listener.onPeerSignatureVerified()
            }
        } catch (e: Exception) {
            DeviceLog.logError("SessionRouter", e.typeName)
            hm.abortSession("Peer signature verification failed: ${e.message}")
            currentHandshakeManager = null
            state = RouterState.FAILED
            listener.onHandshakeFailed(e.message ?: "Signature verification failed")
        }
    }

    private fun handleEnc(json: JSONObject) {
        // Requirement 6: During an active session, pending handshakes must not block valid enc messages.
        // If an active session is running, first try to decrypt under the active session keys.
        if (state == RouterState.ACTIVE && activeHandshakeManager != null) {
            val activeHm = activeHandshakeManager!!
            val decrypted = activeHm.decryptPayload(json)
            if (decrypted != null) {
                handleDecryptedPayload(activeHm, decrypted)
                return
            }

            // Decryption under active session keys failed.
            // Check if this is an initial offer held for an unverified pending handshake on the answerer.
            val pending = pendingHandshakeManager
            if (pending != null) {
                if (!pending.peerSignatureVerified) {
                    if (!pending.isOfferer) {
                        pending.receiveEncryptedOffer(json)
                    }
                } else {
                    val pendingDecrypted = pending.decryptPayload(json)
                    if (pendingDecrypted != null) {
                        handleDecryptedPayload(pending, pendingDecrypted)
                    }
                }
            }
            return
        }

        // Initial handshake (no active session yet)
        val targetHm = currentHandshakeManager ?: return

        // Section 2.1: Any enc message arriving on offerer before peer signature verifies is dropped
        // and never ends the session.
        if (!targetHm.peerSignatureVerified) {
            if (targetHm.isOfferer) {
                return
            } else {
                // Answerer holds initial offer until peer signature verifies
                targetHm.receiveEncryptedOffer(json)
                return
            }
        }

        val decrypted = targetHm.decryptPayload(json) ?: return
        handleDecryptedPayload(targetHm, decrypted)
    }

    private fun handleDecryptedPayload(hm: SessionHandshakeManager, decrypted: JSONObject) {
        when (decrypted.optString("t")) {
            "end_call" -> listener.onEndCallReceived()
            "offer" -> {
                val gen = decrypted.optInt("gen", 1)
                val sdp = decrypted.getString("sdp")
                val existingAnswer = hm.getAnswerForOffer(decrypted)
                if (existingAnswer != null) {
                    listener.sendRelayMessage(existingAnswer)
                } else if (hm.answeringOfferSdp != sdp) {
                    hm.answeringOfferSdp = sdp
                    listener.onOfferReceived(sdp, gen) { answerSdp ->
                        lock.hold {
                            if (currentHandshakeManager !== hm && activeHandshakeManager !== hm) return@hold
                            val encAns = hm.createEncryptedAnswer(answerSdp, sdp, gen)
                            listener.sendRelayMessage(encAns)
                            if (state != RouterState.ACTIVE) {
                                activeHandshakeManager = hm
                                currentHandshakeManager = null
                                state = RouterState.ACTIVE
                                cancelHandshakeTimeout()
                                listener.onSessionActivated(false)
                            }
                        }
                    }
                }
            }
            "answer" -> {
                if (!hm.isOfferer) return
                // Requirement 8: verify offer_hash and gen on every answer, including ICE restarts.
                // Drop answers for an older gen.
                val answerGen = decrypted.optInt("gen", 1)
                if (answerGen < hm.currentOfferGen) {
                    return
                }

                val offerHashB64 = decrypted.optString("offer_hash", "")
                if (offerHashB64.isEmpty()) return
                val receivedHash = CryptoUtils.fromBase64Url(offerHashB64)

                val expectedOfferSdp = hm.getSentOfferForGen(answerGen) ?: hm.sentOfferSdp ?: return
                val expectedHash = CryptoUtils.computeSha256(expectedOfferSdp.encodeToByteArray())

                if (!receivedHash.contentEquals(expectedHash)) {
                    val errorMsg = "Offer hash mismatch on answer! Handshake binding violated."
                    hm.abortSession(errorMsg)
                    state = RouterState.FAILED
                    DeviceLog.logSecurityRejected(errorMsg)
                    listener.onHandshakeFailed(errorMsg)
                    return
                }

                if (answerGen == hm.takenAnswerGen) return // the other copy of the same answer
                hm.takenAnswerGen = answerGen

                val sdp = decrypted.getString("sdp")
                cancelIceRestartRetry()
                DeviceLog.logHandshake("ICE_RESTART_ANSWER_RECEIVED_GEN_$answerGen")
                if (state != RouterState.ACTIVE) {
                    activeHandshakeManager = hm
                    currentHandshakeManager = null
                    state = RouterState.ACTIVE
                    cancelHandshakeTimeout()
                    listener.onSessionActivated(true)
                }
                listener.onAnswerReceived(sdp, answerGen)
            }
            "ice" -> {
                val cand = decrypted.optString("cand", "")
                val mid = decrypted.optString("mid", "")
                val mline = decrypted.optInt("mline", 0)
                if (cand.isEmpty()) {
                    // Section 2.1: An ice message with an empty cand marks the end of candidates
                    listener.onEndOfCandidates()
                } else {
                    listener.onIceCandidateReceived(mid, mline, cand)
                }
            }
        }
    }

    /** Bind hangup to the verified session; a stale/forged relay cannot end another call. */
    fun sendEndCall(): Boolean {
        return lock.hold {
            val hm = activeHandshakeManager ?: currentHandshakeManager ?: return false
            if (!hm.peerSignatureVerified || hm.sendKey == null) return false
            listener.sendTerminalMessage(hm.encryptPayload(JSONObject().put("t", "end_call")))
            true
        }
    }

    fun startIceRestart() {
        lock.hold {
            val hm = activeHandshakeManager ?: return
            if (!hm.isOfferer) return

            cancelIceRestartRetry()
            iceGeneration++
            val gen = iceGeneration
            DeviceLog.logHandshake("ICE_RESTART_OFFER_SENT_GEN_$gen")
            listener.onCreateOffer(gen, isIceRestart = true) { offerSdp ->
                lock.hold {
                    if (activeHandshakeManager !== hm) return@hold
                    val encOffer = hm.createEncryptedOffer(offerSdp, gen)
                    listener.sendRelayMessage(encOffer)
                    scheduleIceRestartRetransmit(gen, encOffer)
                }
            }
        }
    }

    private fun scheduleIceRestartRetransmit(gen: Int, encOffer: JSONObject) {
        scheduler.postDelayed(ICE_RESTART_RETRY_MS, iceRetryToken) {
            lock.hold {
                if (state == RouterState.ACTIVE && activeHandshakeManager?.isOfferer == true) {
                    DeviceLog.logHandshake("ICE_RESTART_OFFER_RETRANSMIT_GEN_$gen")
                    // Section 4.2 & Phase 15.1: Retransmit identical SDP and gen.
                    // Do NOT increment iceGeneration on retry.
                    listener.sendRelayMessage(encOffer)
                    scheduleIceRestartRetransmit(gen, encOffer)
                }
            }
        }
    }

    fun sendIceCandidate(mid: String, mline: Int, cand: String) {
        lock.hold {
            val hm = activeHandshakeManager ?: currentHandshakeManager ?: return
            if (hm.sendKey == null) {
                pendingEarlyIceCandidates.add(Triple(mid, mline, cand))
                return
            }
            val enc = hm.createEncryptedIceCandidate(mid, mline, cand, iceGeneration)
            listener.sendRelayMessage(enc)
        }
    }

    fun sendEndOfCandidates() {
        lock.hold {
            val hm = activeHandshakeManager ?: currentHandshakeManager ?: return
            if (hm.sendKey == null) {
                pendingEarlyEndOfCandidates = true
                return
            }
            val enc = hm.createEncryptedIceCandidate("", 0, "", iceGeneration)
            listener.sendRelayMessage(enc)
        }
    }

    private fun flushPendingEarlyCandidates(hm: SessionHandshakeManager) {
        if (hm.sendKey == null) return
        while (pendingEarlyIceCandidates.isNotEmpty()) {
            val (mid, mline, cand) = pendingEarlyIceCandidates.removeAt(0)
            val enc = hm.createEncryptedIceCandidate(mid, mline, cand, iceGeneration)
            listener.sendRelayMessage(enc)
        }
        if (pendingEarlyEndOfCandidates) {
            pendingEarlyEndOfCandidates = false
            val enc = hm.createEncryptedIceCandidate("", 0, "", iceGeneration)
            listener.sendRelayMessage(enc)
        }
    }

    fun cancelHandshakeTimeout() {
        lock.hold {
            scheduler.cancel(handshakeTimeoutToken)
        }
    }

    private fun schedulePendingHandshakeTimeout() {
        scheduler.postDelayed(HANDSHAKE_TIMEOUT_MS, pendingHandshakeTimeoutToken) {
            lock.hold {
                pendingHandshakeManager?.eraseSession()
                pendingHandshakeManager = null
            }
        }
    }

    fun cancelPendingHandshakeTimeout() {
        lock.hold {
            scheduler.cancel(pendingHandshakeTimeoutToken)
        }
    }

    fun cancelIceRestartRetry() {
        lock.hold {
            scheduler.cancel(iceRetryToken)
        }
    }

    fun reset() {
        lock.hold {
            cancelHandshakeTimeout()
            cancelPendingHandshakeTimeout()
            cancelIceRestartRetry()
            currentHandshakeManager?.eraseSession()
            currentHandshakeManager = null
            pendingHandshakeManager?.eraseSession()
            pendingHandshakeManager = null
            activeHandshakeManager?.eraseSession()
            activeHandshakeManager = null
            lastReceivedHelloNonce = null
            pendingEarlyIceCandidates.clear()
            pendingEarlyEndOfCandidates = false
            state = RouterState.IDLE
        }
    }
}
