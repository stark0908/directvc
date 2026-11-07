package com.directvc.session

import android.os.Handler
import android.os.Looper
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.IdentitySigner
import org.json.JSONObject

enum class RouterState {
    IDLE,
    HANDSHAKING,
    ACTIVE,
    FAILED
}

interface SessionScheduler {
    fun postDelayed(delayMs: Long, token: Any, action: () -> Unit)
    fun cancel(token: Any)
    fun currentTimeMillis(): Long
}

class DefaultSessionScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper())
) : SessionScheduler {
    private val runnableMap = mutableMapOf<Any, Runnable>()

    override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) {
        cancel(token)
        val r = Runnable {
            runnableMap.remove(token)
            action()
        }
        runnableMap[token] = r
        handler.postDelayed(r, delayMs)
    }

    override fun cancel(token: Any) {
        runnableMap.remove(token)?.let { handler.removeCallbacks(it) }
    }

    override fun currentTimeMillis(): Long = System.currentTimeMillis()
}

interface SessionRouterListener {
    fun sendRelayMessage(json: JSONObject)
    fun onCreateOffer(gen: Int, isIceRestart: Boolean, onOfferReady: (sdp: String) -> Unit)
    fun onOfferReceived(sdp: String, gen: Int, onAnswerReady: (sdp: String) -> Unit)
    fun onAnswerReceived(sdp: String, gen: Int)
    fun onIceCandidateReceived(mid: String, mline: Int, cand: String)
    fun onEndOfCandidates()
    fun onSessionActivated(isOfferer: Boolean)
    fun onSessionReplaced(isOfferer: Boolean)
    fun onProtocolMismatch(error: String)
    fun onHandshakeFailed(reason: String)
    fun onReconnectRequired(reason: String)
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
    val scheduler: SessionScheduler = DefaultSessionScheduler()
) {
    var state: RouterState = RouterState.IDLE
        private set

    var activeHandshakeManager: SessionHandshakeManager? = null
        private set

    var currentHandshakeManager: SessionHandshakeManager? = null
        private set

    var pendingHandshakeManager: SessionHandshakeManager? = null
        private set

    var lastReceivedHelloNonce: String? = null
        private set

    var iceGeneration: Int = 1
        private set

    private var iceRestartStartTimeMs: Long = 0L

    private val handshakeTimeoutToken = Any()
    private val pendingHandshakeTimeoutToken = Any()
    private val iceRetryToken = Any()

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 15_000L
        const val ICE_RESTART_RETRY_MS = 5_000L
        const val ICE_RECOVERY_WINDOW_MS = 60_000L
    }

    val isOfferer: Boolean =
        CryptoUtils.compareByteArrays(localSigner.publicKeyDer, pinnedPeerPublicKey) < 0

    fun startHandshake() {
        if (state == RouterState.ACTIVE) {
            return
        }
        state = RouterState.HANDSHAKING
        cancelHandshakeTimeout()
        cancelIceRestartRetry()
        lastReceivedHelloNonce = null

        currentHandshakeManager?.eraseSession()
        val hm = SessionHandshakeManager(localSigner, pinnedPeerPublicKey)
        currentHandshakeManager = hm

        val hello = hm.startSession()
        listener.sendRelayMessage(hello)

        scheduler.postDelayed(HANDSHAKE_TIMEOUT_MS, handshakeTimeoutToken) {
            if (state == RouterState.HANDSHAKING) {
                currentHandshakeManager?.abortSession("Handshake timed out after 15 seconds")
                currentHandshakeManager = null
                state = RouterState.FAILED
                listener.onReconnectRequired("Handshake timed out after 15 seconds")
            }
        }
    }

    fun onRelayMessageReceived(base64Data: String) {
        val rawBytes = try {
            CryptoUtils.fromBase64Url(base64Data)
        } catch (_: Exception) {
            return
        }
        val json = try {
            JSONObject(String(rawBytes, Charsets.UTF_8))
        } catch (_: Exception) {
            return
        }
        onRelayMessageReceived(json)
    }

    fun onRelayMessageReceived(json: JSONObject) {
        when (json.optString("t")) {
            "hello" -> handleHello(json)
            "sig" -> handleSig(json)
            "enc" -> handleEnc(json)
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
            } catch (_: Exception) {
                cancelPendingHandshakeTimeout()
                pendingHandshakeManager?.eraseSession()
                pendingHandshakeManager = null
                return
            }
            lastReceivedHelloNonce = peerNonceB64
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
            listener.onHandshakeFailed(e.message ?: "Failed to process hello")
            return
        }

        if (freshHelloToSend != null) {
            listener.sendRelayMessage(freshHelloToSend)
        }
        listener.sendRelayMessage(sigJson)

        if (hm.isOfferer) {
            iceGeneration = 1
            listener.onCreateOffer(iceGeneration, isIceRestart = false) { offerSdp ->
                val encOffer = hm.createEncryptedOffer(offerSdp, iceGeneration)
                listener.sendRelayMessage(encOffer)
            }
        }
    }

    private fun handleSig(json: JSONObject) {
        // Case 1: Pending handshake staged while active session was running (rejoin / re-handshake)
        val pending = pendingHandshakeManager
        if (pending != null) {
            try {
                pending.handlePeerSig(json)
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

                if (activeHandshakeManager!!.isOfferer) {
                    iceGeneration = 1
                    listener.onCreateOffer(iceGeneration, isIceRestart = false) { offerSdp ->
                        val encOffer = activeHandshakeManager!!.createEncryptedOffer(offerSdp, iceGeneration)
                        listener.sendRelayMessage(encOffer)
                    }
                } else {
                    val held = activeHandshakeManager!!.processHeldOffer()
                    if (held != null) {
                        val gen = held.optInt("gen", 1)
                        val sdp = held.getString("sdp")
                        listener.onOfferReceived(sdp, gen) { answerSdp ->
                            val encAns = activeHandshakeManager!!.createEncryptedAnswer(answerSdp, sdp, gen)
                            listener.sendRelayMessage(encAns)
                        }
                    }
                }
                listener.onSessionActivated(activeHandshakeManager!!.isOfferer)
            } catch (_: Exception) {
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
            cancelHandshakeTimeout()

            if (!hm.isOfferer) {
                val held = hm.processHeldOffer()
                if (held != null) {
                    val gen = held.optInt("gen", 1)
                    val sdp = held.getString("sdp")
                    listener.onOfferReceived(sdp, gen) { answerSdp ->
                        val encAns = hm.createEncryptedAnswer(answerSdp, sdp, gen)
                        listener.sendRelayMessage(encAns)
                        activeHandshakeManager = hm
                        currentHandshakeManager = null
                        state = RouterState.ACTIVE
                        listener.onSessionActivated(false)
                    }
                }
            }
        } catch (e: Exception) {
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
            "offer" -> {
                val gen = decrypted.optInt("gen", 1)
                val sdp = decrypted.getString("sdp")
                val existingAnswer = hm.getAnswerForOffer(decrypted)
                if (existingAnswer != null) {
                    listener.sendRelayMessage(existingAnswer)
                } else {
                    listener.onOfferReceived(sdp, gen) { answerSdp ->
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

                val expectedOfferSdp = hm.sentOfferSdp ?: return
                val expectedHash = CryptoUtils.computeSha256(expectedOfferSdp.toByteArray(Charsets.UTF_8))

                if (!receivedHash.contentEquals(expectedHash)) {
                    hm.abortSession("Offer hash mismatch on answer! Handshake binding violated.")
                    throw SecurityException(hm.failureReason)
                }

                val sdp = decrypted.getString("sdp")
                cancelIceRestartRetry()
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

    fun startIceRestart() {
        val hm = activeHandshakeManager ?: return
        if (!hm.isOfferer) return

        cancelIceRestartRetry()
        iceGeneration++
        iceRestartStartTimeMs = scheduler.currentTimeMillis()
        sendIceRestartOfferWithRetry(iceGeneration)
    }

    private fun sendIceRestartOfferWithRetry(gen: Int) {
        val hm = activeHandshakeManager ?: return
        listener.onCreateOffer(gen, isIceRestart = true) { offerSdp ->
            val encOffer = hm.createEncryptedOffer(offerSdp, gen)
            listener.sendRelayMessage(encOffer)

            // Section 2.2: If no answer arrives within 5 seconds, send a new offer with a higher gen
            scheduler.postDelayed(ICE_RESTART_RETRY_MS, iceRetryToken) {
                if (state == RouterState.ACTIVE || state == RouterState.HANDSHAKING) {
                    val elapsed = scheduler.currentTimeMillis() - iceRestartStartTimeMs
                    if (elapsed < ICE_RECOVERY_WINDOW_MS) {
                        iceGeneration++
                        sendIceRestartOfferWithRetry(iceGeneration)
                    } else {
                        listener.onReconnectRequired("ICE restart recovery window (60s) timed out")
                    }
                }
            }
        }
    }

    fun sendIceCandidate(mid: String, mline: Int, cand: String) {
        val hm = activeHandshakeManager ?: currentHandshakeManager ?: return
        val enc = hm.createEncryptedIceCandidate(mid, mline, cand, iceGeneration)
        listener.sendRelayMessage(enc)
    }

    fun sendEndOfCandidates() {
        val hm = activeHandshakeManager ?: currentHandshakeManager ?: return
        val enc = hm.createEncryptedIceCandidate("", 0, "", iceGeneration)
        listener.sendRelayMessage(enc)
    }

    fun cancelHandshakeTimeout() {
        scheduler.cancel(handshakeTimeoutToken)
    }

    private fun schedulePendingHandshakeTimeout() {
        scheduler.postDelayed(HANDSHAKE_TIMEOUT_MS, pendingHandshakeTimeoutToken) {
            pendingHandshakeManager?.eraseSession()
            pendingHandshakeManager = null
        }
    }

    fun cancelPendingHandshakeTimeout() {
        scheduler.cancel(pendingHandshakeTimeoutToken)
    }

    fun cancelIceRestartRetry() {
        scheduler.cancel(iceRetryToken)
    }

    fun reset() {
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
        state = RouterState.IDLE
    }
}
