package com.directvc.session

import com.directvc.crypto.CryptoUtils
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.spec.X509EncodedKeySpec
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object SessionCrypto {

    const val PROTO_VERSION = 1
    const val APP_VERSION = "2.0.1"

    const val ROLE_OFFERER: Byte = 0x01
    const val ROLE_ANSWERER: Byte = 0x02

    private val TRANSCRIPT_PREFIX = "DirectVC-v1".toByteArray(Charsets.UTF_8)
    private val SESSION_SIG_PREFIX = "DirectVC-session-v1".toByteArray(Charsets.UTF_8)
    private val AAD_PREFIX = "DirectVC-enc-v1".toByteArray(Charsets.UTF_8)
    private val HKDF_OFFERER_INFO = "DirectVC-offerer-to-answerer-v1".toByteArray(Charsets.UTF_8)
    private val HKDF_ANSWERER_INFO = "DirectVC-answerer-to-offerer-v1".toByteArray(Charsets.UTF_8)

    /** Android 13/14 expose X25519 only under its generic JCA name "XDH" (same curve, same keys). */
    private fun <T> x25519(get: (String) -> T): T =
        try { get("X25519") } catch (_: NoSuchAlgorithmException) { get("XDH") }

    fun generateEphemeralX25519(): KeyPair {
        val kpg = x25519 { KeyPairGenerator.getInstance(it) }
        return kpg.generateKeyPair()
    }

    fun computeSharedSecret(localPrivateKey: java.security.PrivateKey, peerPublicKeyDer: ByteArray): ByteArray {
        val keySpec = X509EncodedKeySpec(peerPublicKeyDer)
        val kf = x25519 { KeyFactory.getInstance(it) }
        val peerKey = kf.generatePublic(keySpec)

        val ka = x25519 { KeyAgreement.getInstance(it) }
        ka.init(localPrivateKey)
        ka.doPhase(peerKey, true)
        return ka.generateSecret()
    }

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
        val md = MessageDigest.getInstance("SHA-256")
        md.update(TRANSCRIPT_PREFIX)
        md.update(pkLow)
        md.update(pkHigh)
        md.update(nonceLow)
        md.update(nonceHigh)
        md.update(ephemeralLow)
        md.update(ephemeralHigh)
        return md.digest()
    }

    /**
     * Section 3.2: Signature = Sign(K_private, "DirectVC-session-v1" || Role || Transcript)
     */
    fun computeSessionSignatureData(role: Byte, transcript: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(SESSION_SIG_PREFIX.size + 1 + transcript.size)
        buf.put(SESSION_SIG_PREFIX)
        buf.put(role)
        buf.put(transcript)
        return buf.array()
    }

    /**
     * HKDF-SHA256 (RFC 5869)
     */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val saltKey = if (salt.isNotEmpty()) SecretKeySpec(salt, "HmacSHA256") else SecretKeySpec(ByteArray(32), "HmacSHA256")
        mac.init(saltKey)
        val prk = mac.doFinal(ikm)

        val prkKey = SecretKeySpec(prk, "HmacSHA256")
        mac.init(prkKey)
        mac.update(info)
        mac.update(0x01.toByte())
        val okm = mac.doFinal()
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
    fun encryptAesGcm(key: ByteArray, counter: Long, plaintext: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12)
            .putInt(0)
            .putLong(counter)
            .array()

        val aad = ByteBuffer.allocate(AAD_PREFIX.size + 8)
            .put(AAD_PREFIX)
            .putLong(counter)
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(key, "AES")
        val gcmSpec = GCMParameterSpec(128, nonce)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, gcmSpec)
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun decryptAesGcm(key: ByteArray, counter: Long, ciphertext: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12)
            .putInt(0)
            .putLong(counter)
            .array()

        val aad = ByteBuffer.allocate(AAD_PREFIX.size + 8)
            .put(AAD_PREFIX)
            .putLong(counter)
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(key, "AES")
        val gcmSpec = GCMParameterSpec(128, nonce)
        cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun wipeKey(key: ByteArray) {
        Arrays.fill(key, 0.toByte())
    }
}
