package com.directvc.crypto

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

object CryptoUtils {

    private val secureRandom = SecureRandom()

    fun generateRandomNonce(size: Int = 32): ByteArray {
        val nonce = ByteArray(size)
        secureRandom.nextBytes(nonce)
        return nonce
    }

    fun compareByteArrays(a: ByteArray, b: ByteArray): Int {
        val minLen = minOf(a.size, b.size)
        for (i in 0 until minLen) {
            val byteA = a[i].toInt() and 0xFF
            val byteB = b[i].toInt() and 0xFF
            if (byteA != byteB) {
                return byteA - byteB
            }
        }
        return a.size - b.size
    }

    fun computeSha256(data: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(data)
    }

    /**
     * Section 3.1: Commit = SHA-256("DirectVC-commit-v1" || PublicKey || PairingNonce)
     */
    fun computePairingCommitment(publicKeyDer: ByteArray, nonce: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("DirectVC-commit-v1".toByteArray(Charsets.UTF_8))
        md.update(publicKeyDer)
        md.update(nonce)
        return md.digest()
    }

    /**
     * Section 3.1: SHA-256("DirectVC-code-v1" || PK_low || PK_high || Nonce_low || Nonce_high)
     * First 8 bytes as unsigned big-endian integer modulo 100,000,000 as 8 digits with leading zeros.
     */
    fun derivePairingCode(
        pkLow: ByteArray,
        pkHigh: ByteArray,
        nonceLow: ByteArray,
        nonceHigh: ByteArray
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("DirectVC-code-v1".toByteArray(Charsets.UTF_8))
        md.update(pkLow)
        md.update(pkHigh)
        md.update(nonceLow)
        md.update(nonceHigh)
        val hash = md.digest()

        var num = 0UL
        for (i in 0 until 8) {
            num = (num shl 8) or (hash[i].toLong() and 0xFF).toULong()
        }
        val codeInt = (num % 100_000_000UL).toLong()
        return String.format("%08d", codeInt)
    }

    /**
     * Section 7.3: "DirectVC-pair-confirm-v1" || PK_low || PK_high || Nonce_low || Nonce_high
     */
    fun computePairConfirmBytes(
        pkLow: ByteArray,
        pkHigh: ByteArray,
        nonceLow: ByteArray,
        nonceHigh: ByteArray
    ): ByteArray {
        val label = "DirectVC-pair-confirm-v1".toByteArray(Charsets.UTF_8)
        return label + pkLow + pkHigh + nonceLow + nonceHigh
    }

    /**
     * Section 7.3: "DirectVC-daemon-v1" || Challenge
     */
    fun computeDaemonAuthBytes(challengeNonce: ByteArray): ByteArray {
        val label = "DirectVC-daemon-v1".toByteArray(Charsets.UTF_8)
        return label + challengeNonce
    }

    fun verifyEcdsaSignature(publicKeyDer: ByteArray, data: ByteArray, signatureDer: ByteArray): Boolean {
        return try {
            val keySpec = X509EncodedKeySpec(publicKeyDer)
            val keyFactory = KeyFactory.getInstance("EC")
            val pubKey = keyFactory.generatePublic(keySpec)
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initVerify(pubKey)
            sig.update(data)
            sig.verify(signatureDer)
        } catch (_: Exception) {
            false
        }
    }

    fun decodePublicKey(publicKeyDer: ByteArray): PublicKey {
        val keySpec = X509EncodedKeySpec(publicKeyDer)
        val keyFactory = KeyFactory.getInstance("EC")
        return keyFactory.generatePublic(keySpec)
    }

    fun toBase64Url(data: ByteArray): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    }

    fun fromBase64Url(encoded: String): ByteArray {
        return Base64.getUrlDecoder().decode(encoded)
    }
}
