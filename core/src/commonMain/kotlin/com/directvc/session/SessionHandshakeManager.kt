package com.directvc.session

import com.directvc.common.Lock
import com.directvc.common.SecurityException
import com.directvc.common.hold
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.EphemeralKeyPair
import com.directvc.crypto.IdentitySigner
import com.directvc.json.JSONObject

enum class HandshakeState {
    IDLE,
    HELLO_SENT,
    HELLO_EXCHANGED,
    SIG_VERIFIED,
    ACTIVE,
    FAILED,
    UPDATE_NEEDED
}

class SessionHandshakeManager(
    val localSigner: IdentitySigner,
    val pinnedPeerPublicKey: ByteArray
) {

    var state: HandshakeState = HandshakeState.IDLE
        private set

    var failureReason: String? = null
        private set

    // Role selection based on public key byte comparison (Section 3.2 & 7.3)
    val isOfferer: Boolean =
        CryptoUtils.compareByteArrays(localSigner.publicKeyDer, pinnedPeerPublicKey) < 0

    val localRole: Byte = if (isOfferer) SessionCrypto.ROLE_OFFERER else SessionCrypto.ROLE_ANSWERER
    val peerRole: Byte = if (isOfferer) SessionCrypto.ROLE_ANSWERER else SessionCrypto.ROLE_OFFERER

    // Ephemeral values generated at launch
    var localNonce: ByteArray = ByteArray(0)
        private set
    var localEphemeralKeyPair: EphemeralKeyPair? = null
        private set

    // Peer ephemeral values
    var peerNonce: ByteArray? = null
        private set
    var peerEphemeralKeyDer: ByteArray? = null
        private set

    // Transcript & directional keys
    var transcript: ByteArray? = null
        private set
    var sendKey: ByteArray? = null
        private set
    var recvKey: ByteArray? = null
        private set

    // Counter nonces (start at 1, per direction)
    private val sendLock = Lock()
    private val recvLock = Lock()

    var sendCounter: Long = 1L
        get() = sendLock.hold { field }
        private set

    var maxReceivedCounter: Long = 0L
        get() = recvLock.hold { field }
        private set

    val lastReceivedCounter: Long
        get() = maxReceivedCounter

    private val acceptedCounters = LinkedHashSet<Long>()

    var lastProcessedOfferSdp: String? = null
        private set

    /** The offer that is being answered now. Its second copy, sent over the other path, must not be answered again. */
    var answeringOfferSdp: String? = null

    /** The last generation whose answer was taken. WebRTC refuses a second answer, which would end the call. */
    var takenAnswerGen: Int = 0

    var lastEncryptedAnswer: JSONObject? = null
        private set

    // Offerer tracks offers by gen and current gen for answer offer_hash & gen validation
    var currentOfferGen: Int = 1
        private set
    private val sentOffersByGen = mutableMapOf<Int, String>()

    // Offerer holds offer SDP for offer_hash check; Answerer holds offer until signature verifies
    var heldOfferPayload: JSONObject? = null
        private set
    var sentOfferSdp: String? = null
        private set

    fun getSentOfferForGen(gen: Int): String? = sendLock.hold {
        sentOffersByGen[gen]
    }

    var peerSignatureVerified: Boolean = false
        private set

    fun getAcceptedCounters(): Set<Long> = recvLock.hold { acceptedCounters.toSet() }

    /**
     * Launch: generate in-memory ephemeral X25519 keypair and 32-byte nonce.
     * Returns the `hello` message payload.
     */
    fun startSession(): JSONObject {
        localNonce = CryptoUtils.generateRandomNonce(32)
        localEphemeralKeyPair = SessionCrypto.generateEphemeralX25519()
        sendLock.hold {
            sendCounter = 1L
            currentOfferGen = 1
            sentOffersByGen.clear()
        }
        recvLock.hold {
            maxReceivedCounter = 0L
            acceptedCounters.clear()
        }
        lastProcessedOfferSdp = null
        answeringOfferSdp = null
        takenAnswerGen = 0
        lastEncryptedAnswer = null
        peerSignatureVerified = false
        heldOfferPayload = null
        sentOfferSdp = null

        state = HandshakeState.HELLO_SENT
        failureReason = null

        val hello = JSONObject()
        hello.put("t", "hello")
        hello.put("n", CryptoUtils.toBase64Url(localNonce))
        hello.put("e", CryptoUtils.toBase64Url(localEphemeralKeyPair!!.publicKeyDer))
        hello.put("proto", SessionCrypto.PROTO_VERSION)
        hello.put("app", SessionCrypto.APP_VERSION)
        return hello
    }

    /**
     * Process peer's `hello` message.
     * Checks `proto` version, derives transcript, derives directional keys, and returns our `sig`.
     */
    fun handlePeerHello(helloJson: JSONObject): JSONObject {
        val proto = helloJson.optInt("proto", 0)
        if (proto != SessionCrypto.PROTO_VERSION) {
            state = HandshakeState.UPDATE_NEEDED
            failureReason = "Protocol version mismatch: peer has $proto, expected ${SessionCrypto.PROTO_VERSION}"
            throw ProtocolException(failureReason)
        }

        val nBase64 = helloJson.getString("n")
        val eBase64 = helloJson.getString("e")
        val pNonce = CryptoUtils.fromBase64Url(nBase64)
        val pEphemeral = CryptoUtils.fromBase64Url(eBase64)

        if (pNonce.size != 32) {
            abortSession("Invalid peer nonce size: ${pNonce.size}")
            throw IllegalArgumentException(failureReason)
        }

        peerNonce = pNonce
        peerEphemeralKeyDer = pEphemeral

        // Order values: low and high ordered by DER identity public keys
        val pkLow = if (isOfferer) localSigner.publicKeyDer else pinnedPeerPublicKey
        val pkHigh = if (isOfferer) pinnedPeerPublicKey else localSigner.publicKeyDer
        val nonceLow = if (isOfferer) localNonce else pNonce
        val nonceHigh = if (isOfferer) pNonce else localNonce
        val ephemLow = if (isOfferer) localEphemeralKeyPair!!.publicKeyDer else pEphemeral
        val ephemHigh = if (isOfferer) pEphemeral else localEphemeralKeyPair!!.publicKeyDer

        // Compute transcript
        val trans = SessionCrypto.computeTranscript(
            pkLow, pkHigh, nonceLow, nonceHigh, ephemLow, ephemHigh
        )
        transcript = trans

        // Compute shared secret and directional keys
        val sharedSecret = SessionCrypto.computeSharedSecret(
            localEphemeralKeyPair!!.privateKey,
            pEphemeral
        )
        val (offererKey, answererKey) = SessionCrypto.deriveSessionKeys(sharedSecret, trans)
        SessionCrypto.wipeKey(sharedSecret)
        eraseEphemeralKey()

        if (isOfferer) {
            sendKey = offererKey
            recvKey = answererKey
        } else {
            sendKey = answererKey
            recvKey = offererKey
        }

        // Generate session signature
        val sigData = SessionCrypto.computeSessionSignatureData(localRole, trans)
        val localSig = localSigner.sign(sigData)

        state = HandshakeState.HELLO_EXCHANGED

        val sigJson = JSONObject()
        sigJson.put("t", "sig")
        sigJson.put("s", CryptoUtils.toBase64Url(localSig))
        return sigJson
    }

    /**
     * Process peer's session signature. Verified against pinned peer key.
     */
    fun handlePeerSig(sigJson: JSONObject): Boolean {
        val sBase64 = sigJson.getString("s")
        val peerSig = CryptoUtils.fromBase64Url(sBase64)
        val trans = transcript ?: throw IllegalStateException("Transcript not computed")

        val expectedData = SessionCrypto.computeSessionSignatureData(peerRole, trans)
        val verified = CryptoUtils.verifyEcdsaSignature(pinnedPeerPublicKey, expectedData, peerSig)
        if (!verified) {
            abortSession("Peer session signature verification failed! Untrusted peer or replay attack.")
            throw SecurityException(failureReason)
        }

        peerSignatureVerified = true
        state = HandshakeState.SIG_VERIFIED
        return true
    }

    /**
     * Offerer creates encrypted `offer`.
     */
    fun createEncryptedOffer(sdp: String, gen: Int = 1): JSONObject {
        if (!isOfferer) {
            throw IllegalStateException("Only the offerer can create an offer")
        }
        sendLock.hold {
            currentOfferGen = gen
            sentOffersByGen[gen] = sdp
            sentOfferSdp = sdp
        }
        val offerMsg = JSONObject().apply {
            put("t", "offer")
            put("gen", gen)
            put("sdp", sdp)
        }
        return encryptPayload(offerMsg)
    }

    /**
     * Answerer receives offer. If signature not yet verified, holds offer.
     */
    fun receiveEncryptedOffer(encJson: JSONObject): JSONObject? {
        if (isOfferer) {
            throw IllegalStateException("Answerer alone receives initial offers")
        }
        if (!peerSignatureVerified) {
            // Section 2.1 & 3.2: Hold offer until signature verifies
            heldOfferPayload = encJson
            return null
        }
        return decryptPayload(encJson)
    }

    /**
     * Answerer processes held offer after signature verifies.
     */
    fun processHeldOffer(): JSONObject? {
        val held = heldOfferPayload ?: return null
        heldOfferPayload = null
        return decryptPayload(held)
    }

    /**
     * Answerer creates encrypted `answer`, binding offer_hash.
     */
    fun createEncryptedAnswer(answerSdp: String, offerSdp: String, gen: Int = 1): JSONObject {
        if (isOfferer) {
            throw IllegalStateException("Only the answerer creates answers")
        }
        lastProcessedOfferSdp = offerSdp
        if (answeringOfferSdp == offerSdp) answeringOfferSdp = null // a newer offer may already be in work
        val offerHash = CryptoUtils.computeSha256(offerSdp.encodeToByteArray())
        val answerMsg = JSONObject().apply {
            put("t", "answer")
            put("gen", gen)
            put("offer_hash", CryptoUtils.toBase64Url(offerHash))
            put("sdp", answerSdp)
        }
        val enc = encryptPayload(answerMsg)
        lastEncryptedAnswer = enc
        state = HandshakeState.ACTIVE
        return enc
    }

    /**
     * If an offer was already processed, returns the existing encrypted answer.
     */
    fun getAnswerForOffer(offerJson: JSONObject): JSONObject? {
        val sdp = offerJson.optString("sdp")
        if (sdp.isNotEmpty() && sdp == lastProcessedOfferSdp) {
            return lastEncryptedAnswer
        }
        return null
    }

    /**
     * Offerer receives encrypted answer. Verifies signature first, then decrypts and checks offer_hash.
     * Section 3.2 & 7.3: Verifies offer_hash and gen on every answer, dropping answers for older gen.
     */
    fun receiveEncryptedAnswer(encJson: JSONObject): JSONObject? {
        if (!isOfferer) {
            return null
        }
        if (!peerSignatureVerified) {
            // Section 2.1: Any enc message arriving on offerer before peer signature verifies is dropped
            // and never ends the session.
            return null
        }
        val decrypted = decryptPayload(encJson) ?: return null
        if (decrypted.optString("t") != "answer") {
            return null
        }

        val answerGen = decrypted.optInt("gen", 1)
        // Drop answers for an older gen
        if (answerGen < currentOfferGen) {
            return null
        }

        val offerHashB64 = decrypted.optString("offer_hash", "")
        if (offerHashB64.isEmpty()) {
            return null
        }
        val receivedHash = CryptoUtils.fromBase64Url(offerHashB64)

        val expectedOfferSdp = sendLock.hold {
            sentOffersByGen[answerGen] ?: sentOfferSdp
        } ?: throw IllegalStateException("No sent offer SDP recorded for gen $answerGen")
        val expectedHash = CryptoUtils.computeSha256(expectedOfferSdp.encodeToByteArray())

        if (!receivedHash.contentEquals(expectedHash)) {
            abortSession("Offer hash mismatch on answer! Handshake binding violated.")
            throw SecurityException(failureReason)
        }

        state = HandshakeState.ACTIVE
        return decrypted
    }

    /**
     * Encrypt ICE candidate.
     */
    fun createEncryptedIceCandidate(mid: String, mline: Int, cand: String, gen: Int = 1): JSONObject {
        val iceMsg = JSONObject().apply {
            put("t", "ice")
            put("gen", gen)
            put("mid", mid)
            put("mline", mline)
            put("cand", cand)
        }
        return encryptPayload(iceMsg)
    }

    /**
     * Decrypt ICE candidate.
     */
    fun receiveEncryptedIceCandidate(encJson: JSONObject): JSONObject? {
        if (!peerSignatureVerified) {
            // Section 2.1: Any enc message arriving before peer signature verifies is dropped
            // and never ends the session.
            return null
        }
        return decryptPayload(encJson)
    }

    /**
     * Encrypt any payload using sendKey with strictly incrementing counter.
     * Thread-safe: holding sendLock guarantees a counter is never reused.
     */
    fun encryptPayload(plaintextJson: JSONObject): JSONObject {
        val key = sendKey ?: throw IllegalStateException("Session send key not initialized")
        val (ctr, ciphertext) = sendLock.hold {
            val c = sendCounter++
            val plaintextBytes = plaintextJson.toString().encodeToByteArray()
            val ct = SessionCrypto.encryptAesGcm(key, c, plaintextBytes)
            Pair(c, ct)
        }

        return JSONObject().apply {
            put("t", "enc")
            put("ctr", ctr)
            put("ct", CryptoUtils.toBase64Url(ciphertext))
        }
    }

    /**
     * Decrypt payload using recvKey.
     * Section 7.3:
     * - The receiver verifies the AES-GCM tag before it looks at or changes any counter state.
     * - Invalid tag: The message is dropped. It never ends the session.
     * - Already accepted counter: The message is a duplicate and is not processed again. A repeated offer gets the same answer again.
     * - New counter: The message is accepted, even if it arrives late. The receiver remembers the last 64 counters.
     * - Older than the 64-counter window: The message is dropped.
     */
    fun decryptPayload(encJson: JSONObject): JSONObject? {
        val key = recvKey ?: throw IllegalStateException("Session recv key not initialized")
        val ctr = encJson.optLong("ctr", -1L)
        if (ctr <= 0L) {
            return null
        }

        val ctBase64 = encJson.optString("ct", "")
        if (ctBase64.isEmpty()) {
            return null
        }

        val ciphertext = try {
            CryptoUtils.fromBase64Url(ctBase64)
        } catch (_: Exception) {
            return null
        }

        // 1. Verify AES-GCM tag BEFORE looking at or modifying counter state
        val plaintextBytes = try {
            SessionCrypto.decryptAesGcm(key, ctr, ciphertext)
        } catch (_: Exception) {
            // Invalid tag: dropped without modifying counter state or aborting session
            return null
        }

        val plaintextJson = try {
            JSONObject(plaintextBytes.decodeToString())
        } catch (_: Exception) {
            return null
        }

        // 2-4. Synchronized counter window and duplicate checks
        recvLock.hold {
            val windowFloor = maxReceivedCounter - 64
            if (ctr <= windowFloor) {
                return null
            }

            if (acceptedCounters.contains(ctr)) {
                // A repeated offer gets the same answer again
                if (plaintextJson.optString("t") == "offer") {
                    return plaintextJson
                }
                return null
            }

            acceptedCounters.add(ctr)
            if (ctr > maxReceivedCounter) {
                maxReceivedCounter = ctr
                val newFloor = maxReceivedCounter - 64
                acceptedCounters.removeAll { it <= newFloor }
            }
        }

        return plaintextJson
    }

    fun abortSession(reason: String) {
        state = HandshakeState.FAILED
        failureReason = reason
        eraseSession()
    }

    /** Without this key, recorded messages can never be decrypted again. */
    private fun eraseEphemeralKey() {
        localEphemeralKeyPair?.privateKey?.let(SessionCrypto::wipeKey)
        localEphemeralKeyPair = null
    }

    fun eraseSession() {
        eraseEphemeralKey()
        sendLock.hold {
            sendKey?.let { SessionCrypto.wipeKey(it) }
            sendKey = null
            sendCounter = 1L
            sentOffersByGen.clear()
            currentOfferGen = 1
        }
        recvLock.hold {
            recvKey?.let { SessionCrypto.wipeKey(it) }
            recvKey = null
            maxReceivedCounter = 0L
            acceptedCounters.clear()
        }
        transcript = null
        localNonce = ByteArray(0)
        peerNonce = null
        peerEphemeralKeyDer = null
        heldOfferPayload = null
        sentOfferSdp = null
        peerSignatureVerified = false
        lastProcessedOfferSdp = null
        answeringOfferSdp = null
        takenAnswerGen = 0
        lastEncryptedAnswer = null
    }
}

class ProtocolException(message: String?) : Exception(message)
