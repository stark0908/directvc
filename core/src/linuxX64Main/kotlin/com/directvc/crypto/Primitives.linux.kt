@file:OptIn(ExperimentalForeignApi::class)

package com.directvc.crypto

import com.directvc.common.SecurityException
import com.directvc.openssl.DV_GCM_TAG
import com.directvc.openssl.DV_X25519_DER
import com.directvc.openssl.DV_EC_MAX
import com.directvc.openssl.dv_ec_new
import com.directvc.openssl.dv_ec_sign
import com.directvc.openssl.dv_ecdsa_verify
import com.directvc.openssl.dv_gcm_decrypt
import com.directvc.openssl.dv_gcm_encrypt
import com.directvc.openssl.dv_hmac_sha256
import com.directvc.openssl.dv_is_ec_key
import com.directvc.openssl.dv_random
import com.directvc.openssl.dv_sha256
import com.directvc.openssl.dv_x25519
import com.directvc.openssl.dv_x25519_new
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value

actual interface EphemeralPrivateKey

internal class RawPrivateKey(val bytes: ByteArray) : EphemeralPrivateKey

internal typealias Bytes = CPointer<UByteVar>?

internal inline fun <R> ByteArray.pass(use: (Bytes) -> R): R =
    if (isEmpty()) use(null) else usePinned { use(it.addressOf(0).reinterpret()) }

/** Fills a new array of [size] bytes, or throws if OpenSSL reports a failure. */
private inline fun result(size: Int, fill: (Bytes) -> Int): ByteArray {
    val out = ByteArray(size)
    if (out.pass(fill) != 1) throw SecurityException("Crypto operation failed")
    return out
}

internal actual object Primitives {
    actual fun random(size: Int): ByteArray = result(size) { dv_random(it, size) }

    actual fun sha256(vararg parts: ByteArray): ByteArray {
        val data = join(parts)
        return result(32) { out -> data.pass { dv_sha256(it, data.size, out) } }
    }

    actual fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val data = join(parts)
        return result(32) { out -> key.pass { k -> data.pass { dv_hmac_sha256(k, key.size, it, data.size, out) } } }
    }

    private fun join(parts: Array<out ByteArray>): ByteArray {
        val all = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) at = part.copyInto(all, at).let { at + part.size }
        return all
    }

    actual fun isEcPublicKey(publicKeyDer: ByteArray): Boolean = publicKeyDer.pass { dv_is_ec_key(it, publicKeyDer.size) } == 1

    actual fun verifyEcdsa(publicKeyDer: ByteArray, data: ByteArray, signatureDer: ByteArray): Boolean =
        publicKeyDer.pass { key ->
            data.pass { message -> signatureDer.pass { dv_ecdsa_verify(key, publicKeyDer.size, message, data.size, it, signatureDer.size) } }
        } == 1

    actual fun newEcKey(): EcKeyPair = memScoped {
        val privateSize = alloc<IntVar>()
        val publicSize = alloc<IntVar>()
        val publicKey = ByteArray(DV_EC_MAX)
        val privateKey = result(DV_EC_MAX) { out -> publicKey.pass { dv_ec_new(out, privateSize.ptr, it, publicSize.ptr) } }
        EcKeyPair(privateKey.copyOf(privateSize.value), publicKey.copyOf(publicSize.value)).also { privateKey.fill(0) }
    }

    actual fun signEcdsa(privateKeyDer: ByteArray, data: ByteArray): ByteArray = memScoped {
        val size = alloc<IntVar>()
        result(DV_EC_MAX) { out ->
            privateKeyDer.pass { key -> data.pass { dv_ec_sign(key, privateKeyDer.size, it, data.size, out, size.ptr) } }
        }.copyOf(size.value)
    }

    actual fun newX25519(): EphemeralKeyPair {
        val publicKey = ByteArray(DV_X25519_DER)
        val privateKey = result(32) { out -> publicKey.pass { dv_x25519_new(out, it) } }
        return EphemeralKeyPair(RawPrivateKey(privateKey), publicKey)
    }

    actual fun x25519(privateKey: EphemeralPrivateKey, peerPublicKeyDer: ByteArray): ByteArray = result(32) { out ->
        (privateKey as RawPrivateKey).bytes.pass { key -> peerPublicKeyDer.pass { dv_x25519(key, it, peerPublicKeyDer.size, out) } }
    }

    actual fun wipe(privateKey: EphemeralPrivateKey) { (privateKey as RawPrivateKey).bytes.fill(0) }

    actual fun encryptAesGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        checkSizes(key, nonce)
        return result(plaintext.size + DV_GCM_TAG) { out ->
            key.pass { k -> nonce.pass { n -> aad.pass { a -> plaintext.pass { dv_gcm_encrypt(k, n, a, aad.size, it, plaintext.size, out) } } } }
        }
    }

    actual fun decryptAesGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray {
        checkSizes(key, nonce)
        if (ciphertext.size < DV_GCM_TAG) throw SecurityException("Message is too short")
        return result(ciphertext.size - DV_GCM_TAG) { out ->
            key.pass { k -> nonce.pass { n -> aad.pass { a -> ciphertext.pass { dv_gcm_decrypt(k, n, a, aad.size, it, ciphertext.size, out) } } } }
        }
    }

    private fun checkSizes(key: ByteArray, nonce: ByteArray) = require(key.size == 32 && nonce.size == 12) { "Wrong key or nonce size" }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    actual fun toBase64Url(data: ByteArray): String = buildString((data.size * 4 + 2) / 3) {
        for (start in data.indices step 3) {
            val count = minOf(3, data.size - start)
            val bits = (0 until 3).fold(0) { all, i -> all shl 8 or if (i < count) data[start + i].toInt() and 0xFF else 0 }
            for (i in 0..count) append(ALPHABET[bits shr (18 - 6 * i) and 63])
        }
    }

    actual fun fromBase64Url(encoded: String): ByteArray {
        val text = if (encoded.length % 4 == 0) encoded.removeSuffix("=").removeSuffix("=") else encoded
        require(text.length % 4 != 1) { "Invalid base64 length" }
        val out = ByteArray(text.length * 3 / 4)
        var bits = 0
        var at = 0
        text.forEachIndexed { i, char ->
            val value = ALPHABET.indexOf(char)
            require(value >= 0) { "Invalid base64 character" }
            bits = bits shl 6 or value
            val spare = (i % 4) * -2 + 6 // bits still waiting after this character
            if (i % 4 != 0) out[at++] = (bits shr spare).toByte()
        }
        return out
    }
}
