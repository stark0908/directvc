package com.directvc.crypto

/** The private half of a one-session X25519 key. Never stored. */
expect interface EphemeralPrivateKey

class EphemeralKeyPair(val privateKey: EphemeralPrivateKey, val publicKeyDer: ByteArray)

/** A P-256 key. The private half is in a format that only the same platform has to read. */
class EcKeyPair(val privateKeyDer: ByteArray, val publicKeyDer: ByteArray)

/** Standard algorithms from the platform's own library. What is signed or encrypted is decided by the callers. */
internal expect object Primitives {
    fun random(size: Int): ByteArray
    fun sha256(vararg parts: ByteArray): ByteArray
    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray
    fun isEcPublicKey(publicKeyDer: ByteArray): Boolean
    /** SHA-256 with ECDSA. False for any bad key or signature. */
    fun verifyEcdsa(publicKeyDer: ByteArray, data: ByteArray, signatureDer: ByteArray): Boolean
    fun newEcKey(): EcKeyPair
    fun signEcdsa(privateKeyDer: ByteArray, data: ByteArray): ByteArray
    fun newX25519(): EphemeralKeyPair
    fun x25519(privateKey: EphemeralPrivateKey, peerPublicKeyDer: ByteArray): ByteArray
    /** Overwrites the key where the platform allows it. The key must not be used again. */
    fun wipe(privateKey: EphemeralPrivateKey)
    fun encryptAesGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray
    /** Throws if the message was changed in any way. */
    fun decryptAesGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray
    fun toBase64Url(data: ByteArray): String
    /** Throws on any character outside the alphabet. Padding may be missing. */
    fun fromBase64Url(encoded: String): ByteArray
}
