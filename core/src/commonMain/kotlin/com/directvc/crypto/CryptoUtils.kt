package com.directvc.crypto

object CryptoUtils {

    fun generateRandomNonce(size: Int = 32): ByteArray {
        return Primitives.random(size)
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
        return Primitives.sha256(data)
    }

    /**
     * Section 3.1: Commit = SHA-256("DirectVC-commit-v1" || PublicKey || PairingNonce)
     */
    fun computePairingCommitment(publicKeyDer: ByteArray, nonce: ByteArray): ByteArray {
        return Primitives.sha256("DirectVC-commit-v1".encodeToByteArray(), publicKeyDer, nonce)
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
        val hash = Primitives.sha256("DirectVC-code-v1".encodeToByteArray(), pkLow, pkHigh, nonceLow, nonceHigh)

        var num = 0UL
        for (i in 0 until 8) {
            num = (num shl 8) or (hash[i].toLong() and 0xFF).toULong()
        }
        val codeInt = (num % 100_000_000UL).toLong()
        return codeInt.toString().padStart(8, '0')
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
        val label = "DirectVC-pair-confirm-v1".encodeToByteArray()
        return label + pkLow + pkHigh + nonceLow + nonceHigh
    }

    /**
     * Section 7.3: "DirectVC-daemon-v1" || Challenge
     */
    fun computeDaemonAuthBytes(challengeNonce: ByteArray): ByteArray {
        val label = "DirectVC-daemon-v1".encodeToByteArray()
        return label + challengeNonce
    }

    fun verifyEcdsaSignature(publicKeyDer: ByteArray, data: ByteArray, signatureDer: ByteArray): Boolean {
        return Primitives.verifyEcdsa(publicKeyDer, data, signatureDer)
    }

    fun isPublicKey(publicKeyDer: ByteArray): Boolean = Primitives.isEcPublicKey(publicKeyDer)

    /** A random version 4 UUID. */
    fun randomId(): String {
        val bytes = Primitives.random(16)
        bytes[6] = (bytes[6].toInt() and 0x0F or 0x40).toByte()
        bytes[8] = (bytes[8].toInt() and 0x3F or 0x80).toByte()
        val hex = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        return listOf(0..7, 8..11, 12..15, 16..19, 20..31).joinToString("-") { hex.substring(it) }
    }

    fun toBase64Url(data: ByteArray): String {
        return Primitives.toBase64Url(data)
    }

    fun fromBase64Url(encoded: String): ByteArray {
        return Primitives.fromBase64Url(encoded)
    }
}
