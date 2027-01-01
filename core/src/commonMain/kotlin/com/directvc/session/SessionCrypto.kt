package com.directvc.session

import com.directvc.common.bigEndian
import com.directvc.crypto.EphemeralKeyPair
import com.directvc.crypto.EphemeralPrivateKey
import com.directvc.crypto.Primitives

object SessionCrypto {

    const val PROTO_VERSION = 1
    const val APP_VERSION = "2.1.1"

    const val ROLE_OFFERER: Byte = 0x01
    const val ROLE_ANSWERER: Byte = 0x02

    private val TRANSCRIPT_PREFIX = "DirectVC-v1".encodeToByteArray()
    private val SESSION_SIG_PREFIX = "DirectVC-session-v1".encodeToByteArray()
    private val AAD_PREFIX = "DirectVC-enc-v1".encodeToByteArray()
    private val HKDF_OFFERER_INFO = "DirectVC-offerer-to-answerer-v1".encodeToByteArray()
    private val HKDF_ANSWERER_INFO = "DirectVC-answerer-to-offerer-v1".encodeToByteArray()

    fun generateEphemeralX25519(): EphemeralKeyPair = Primitives.newX25519()

    fun computeSharedSecret(localPrivateKey: EphemeralPrivateKey, peerPublicKeyDer: ByteArray): ByteArray =
        Primitives.x25519(localPrivateKey, peerPublicKeyDer)

    /**
     * Section 3.2: Transcript = H("DirectVC-v1" || PK_low || PK_high || N_low || N_high || E_low || E_high)
     */
    fun computeTranscript(
        pkLow: ByteArray,
        pkHigh: ByteArray,
        nonceLow: ByteArray,
        nonceHigh: ByteArray,
        ephemeralLow: ByteArray,
        ephemeralHigh: ByteArray
    ): ByteArray {
        return Primitives.sha256(TRANSCRIPT_PREFIX, pkLow, pkHigh, nonceLow, nonceHigh, ephemeralLow, ephemeralHigh)
    }

    /**
     * Section 3.2: Signature = Sign(K_private, "DirectVC-session-v1" || Role || Transcript)
     */
    fun computeSessionSignatureData(role: Byte, transcript: ByteArray): ByteArray {
        return SESSION_SIG_PREFIX + role + transcript
    }

    /**
     * HKDF-SHA256 (RFC 5869)
     */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val prk = Primitives.hmacSha256(if (salt.isNotEmpty()) salt else ByteArray(32), ikm)
        val okm = Primitives.hmacSha256(prk, info, byteArrayOf(0x01))
        return okm.copyOf(length)
    }

    /**
     * Derives directional AES-256 keys for Offerer->Answerer and Answerer->Offerer.
     */
    fun deriveSessionKeys(sharedSecret: ByteArray, transcript: ByteArray): Pair<ByteArray, ByteArray> {
        val offererToAnswerer = hkdfSha256(sharedSecret, transcript, HKDF_OFFERER_INFO, 32)
        val answererToOfferer = hkdfSha256(sharedSecret, transcript, HKDF_ANSWERER_INFO, 32)
        return Pair(offererToAnswerer, answererToOfferer)
    }

    /**
     * Section 7.3:
     * Nonce: 4 zero bytes followed by 8-byte big-endian counter ctr.
     * AAD: "DirectVC-enc-v1" followed by 8-byte big-endian counter ctr.
     */
    fun encryptAesGcm(key: ByteArray, counter: Long, plaintext: ByteArray): ByteArray =
        Primitives.encryptAesGcm(key, ByteArray(4) + counter.bigEndian(), AAD_PREFIX + counter.bigEndian(), plaintext)

    fun decryptAesGcm(key: ByteArray, counter: Long, ciphertext: ByteArray): ByteArray =
        Primitives.decryptAesGcm(key, ByteArray(4) + counter.bigEndian(), AAD_PREFIX + counter.bigEndian(), ciphertext)

    fun wipeKey(key: EphemeralPrivateKey) = Primitives.wipe(key)

    fun wipeKey(key: ByteArray) {
        key.fill(0)
    }
}
