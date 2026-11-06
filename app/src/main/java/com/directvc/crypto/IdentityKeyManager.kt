package com.directvc.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec

interface IdentitySigner {
    val publicKeyDer: ByteArray
    fun sign(data: ByteArray): ByteArray
    fun deleteKey()
}

class AndroidKeystoreIdentitySigner(
    private val keyAlias: String = KEY_ALIAS_DEFAULT
) : IdentitySigner {

    companion object {
        const val KEY_ALIAS_DEFAULT = "directvc_identity"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val SIGNATURE_BUDGET_MS = 300L
    }

    override val publicKeyDer: ByteArray
        get() = getOrCreateKeyPair().public.encoded

    init {
        ensureKeyGenerated()
    }

    private fun ensureKeyGenerated() {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!ks.containsAlias(keyAlias)) {
            generateIdentityKey(preferStrongBox = true)
        }
    }

    private fun generateIdentityKey(preferStrongBox: Boolean) {
        val kpg = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEYSTORE
        )

        val specBuilder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)

        if (preferStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                specBuilder.setIsStrongBoxBacked(true)
                kpg.initialize(specBuilder.build())
                kpg.generateKeyPair()

                // Benchmark signing time to ensure it meets < 300ms budget (Section 3.6)
                val testData = "DirectVC-benchmark".toByteArray()
                val startTime = System.currentTimeMillis()
                sign(testData)
                val duration = System.currentTimeMillis() - startTime
                if (duration > SIGNATURE_BUDGET_MS) {
                    // StrongBox too slow on this device; fall back to TEE-backed Keystore
                    deleteKey()
                    generateIdentityKey(preferStrongBox = false)
                }
                return
            } catch (_: Exception) {
                // StrongBox not available; fall through to standard TEE
            }
        }

        // Standard TEE-backed Keystore
        specBuilder.setIsStrongBoxBacked(false)
        kpg.initialize(specBuilder.build())
        kpg.generateKeyPair()
    }

    private fun getOrCreateKeyPair(): java.security.KeyPair {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val cert = ks.getCertificate(keyAlias)
        val privateKey = ks.getKey(keyAlias, null) as java.security.PrivateKey
        return java.security.KeyPair(cert.publicKey, privateKey)
    }

    override fun sign(data: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(keyAlias, null) as KeyStore.PrivateKeyEntry
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(entry.privateKey)
        signer.update(data)
        return signer.sign()
    }

    override fun deleteKey() {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(keyAlias)) {
            ks.deleteEntry(keyAlias)
        }
    }
}

/**
 * Pure JVM software signer for unit tests and local simulations.
 */
class SoftwareIdentitySigner : IdentitySigner {
    private val keyPair: java.security.KeyPair

    init {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        keyPair = kpg.generateKeyPair()
    }

    override val publicKeyDer: ByteArray
        get() = keyPair.public.encoded

    override fun sign(data: ByteArray): ByteArray {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(data)
        return signer.sign()
    }

    override fun deleteKey() {
        // No-op for in-memory signer
    }
}
