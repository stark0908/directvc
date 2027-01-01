package com.directvc.crypto

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

actual typealias EphemeralPrivateKey = java.security.PrivateKey

internal actual object Primitives {
    private val secureRandom = SecureRandom()

    actual fun random(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

    actual fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }

    actual fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach(::update)
        doFinal()
    }

    private fun ecPublicKey(der: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))

    actual fun isEcPublicKey(publicKeyDer: ByteArray): Boolean =
        try { ecPublicKey(publicKeyDer); true } catch (_: GeneralSecurityException) { false }

    actual fun verifyEcdsa(publicKeyDer: ByteArray, data: ByteArray, signatureDer: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(ecPublicKey(publicKeyDer))
            update(data)
            verify(signatureDer)
        }
    } catch (_: Exception) {
        false
    }

    actual fun newEcKey(): EcKeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }.let { EcKeyPair(it.private.encoded, it.public.encoded) }

    actual fun signEcdsa(privateKeyDer: ByteArray, data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateKeyDer)))
        update(data)
        sign()
    }

    /** Android 13/14 expose X25519 only under its generic JCA name "XDH" (same curve, same keys). */
    private fun <T> x25519(get: (String) -> T): T =
        try { get("X25519") } catch (_: NoSuchAlgorithmException) { get("XDH") }

    actual fun newX25519(): EphemeralKeyPair =
        x25519 { KeyPairGenerator.getInstance(it) }.generateKeyPair().let { EphemeralKeyPair(it.private, it.public.encoded) }

    actual fun x25519(privateKey: EphemeralPrivateKey, peerPublicKeyDer: ByteArray): ByteArray {
        val peerKey = x25519 { KeyFactory.getInstance(it) }.generatePublic(X509EncodedKeySpec(peerPublicKeyDer))
        return x25519 { KeyAgreement.getInstance(it) }.run {
            init(privateKey)
            doPhase(peerKey, true)
            generateSecret()
        }
    }

    /** Java keys cannot be overwritten; dropping the last reference is all that is possible. */
    actual fun wipe(privateKey: EphemeralPrivateKey) = Unit

    private fun aesGcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(input)
        }

    actual fun encryptAesGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        aesGcm(Cipher.ENCRYPT_MODE, key, nonce, aad, plaintext)

    actual fun decryptAesGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray =
        aesGcm(Cipher.DECRYPT_MODE, key, nonce, aad, ciphertext)

    actual fun toBase64Url(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    actual fun fromBase64Url(encoded: String): ByteArray = Base64.getUrlDecoder().decode(encoded)
}
