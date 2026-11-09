package com.directvc.crypto

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

interface IdentitySigner {
    val publicKeyDer: ByteArray
    fun sign(data: ByteArray): ByteArray
    fun deleteKey()
    fun hasKey(): Boolean
    fun createKeyIfNeeded(): Boolean
}

class AndroidKeystoreIdentitySigner(
    private val keyAlias: String = KEY_ALIAS_DEFAULT,
    private val context: Context? = null
) : IdentitySigner {

    companion object {
        const val KEY_ALIAS_DEFAULT = "directvc_identity"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val SIGNATURE_BUDGET_MS = 300L
    }

    override val publicKeyDer: ByteArray
        get() {
            var kp = getExistingKeyPair()
            if (kp == null) {
                createKeyIfNeeded()
                kp = getExistingKeyPair() ?: throw IllegalStateException("Failed to load or generate identity key")
            }
            return kp.public.encoded
        }

    init {
        createKeyIfNeeded()
    }

    override fun hasKey(): Boolean {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.containsAlias(keyAlias)
    }

    override fun createKeyIfNeeded(): Boolean {
        if (!hasKey()) {
            generateIdentityKey()
            return true
        }
        val kp = getExistingKeyPair()
        if (kp != null) {
            verifyHardwareSecurity(kp.private)
        } else {
            throw IllegalStateException("Identity key exists but could not be loaded")
        }
        return false
    }

    private fun generateIdentityKey() {
        val hasStrongBox = try {
            context?.packageManager?.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE) == true
        } catch (_: Throwable) {
            false
        }
        generateIdentityKeyInternal(preferStrongBox = hasStrongBox)
    }

    private fun generateIdentityKeyInternal(preferStrongBox: Boolean) {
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

                val kp = getExistingKeyPair()
                if (kp != null) {
                    verifyHardwareSecurity(kp.private)
                    // Benchmark signing time to ensure it meets < 300ms budget (Section 3.6)
                    val testData = "DirectVC-benchmark".toByteArray()
                    val startTime = System.currentTimeMillis()
                    val signer = Signature.getInstance("SHA256withECDSA")
                    signer.initSign(kp.private)
                    signer.update(testData)
                    signer.sign()
                    val duration = System.currentTimeMillis() - startTime
                    if (duration > SIGNATURE_BUDGET_MS) {
                        // StrongBox too slow on this device; fall back to TEE-backed Keystore
                        deleteKey()
                        generateIdentityKeyInternal(preferStrongBox = false)
                    }
                    return
                }
            } catch (_: Throwable) {
                // StrongBox not available; fall through to standard TEE
                try { deleteKey() } catch (_: Throwable) {}
            }
        }

        // Standard TEE-backed Keystore
        val teeBuilder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setIsStrongBoxBacked(false)

        kpg.initialize(teeBuilder.build())
        kpg.generateKeyPair()

        val kp = getExistingKeyPair() ?: throw IllegalStateException("Failed to generate TEE identity key")
        verifyHardwareSecurity(kp.private)
    }

    private val isUnitTestEnvironment: Boolean
        get() {
            val fp = Build.FINGERPRINT ?: ""
            return fp.contains("robolectric", ignoreCase = true) ||
                   fp.isEmpty() ||
                   fp == Build.UNKNOWN ||
                   Build.HARDWARE.isNullOrEmpty()
        }

    private val isEmulatorOrTest: Boolean
        get() {
            if (isUnitTestEnvironment) return true
            val hardware = Build.HARDWARE ?: ""
            val fingerprint = Build.FINGERPRINT ?: ""
            val model = Build.MODEL ?: ""
            val product = Build.PRODUCT ?: ""
            val board = Build.BOARD ?: ""
            return hardware.contains("goldfish", ignoreCase = true) ||
                   hardware.contains("ranchu", ignoreCase = true) ||
                   fingerprint.startsWith("generic", ignoreCase = true) ||
                   fingerprint.startsWith("unknown", ignoreCase = true) ||
                   model.contains("google_sdk", ignoreCase = true) ||
                   model.contains("Emulator", ignoreCase = true) ||
                   model.contains("Android SDK built for", ignoreCase = true) ||
                   product.contains("sdk_google", ignoreCase = true) ||
                   product.contains("google_sdk", ignoreCase = true) ||
                   product.contains("sdk_gphone", ignoreCase = true) ||
                   product.contains("vbox86p", ignoreCase = true) ||
                   board.contains("goldfish", ignoreCase = true)
        }

    private fun verifyHardwareSecurity(privateKey: PrivateKey) {
        try {
            val keyFactory = KeyFactory.getInstance(privateKey.algorithm, ANDROID_KEYSTORE)
            val keyInfo = keyFactory.getKeySpec(privateKey, KeyInfo::class.java)
            val isHardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX ||
                keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
            } else {
                keyInfo.isInsideSecureHardware
            }

            if (!isHardware) {
                if (isEmulatorOrTest) {
                    com.directvc.log.DeviceLog.logDeviceSecurity(
                        Build.VERSION.SDK_INT,
                        false,
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "EMULATOR_LVL_${keyInfo.securityLevel}" else "EMULATOR_LEGACY"
                    )
                    return
                }
                throw SecurityException("Software/Unknown Keystore key rejected on physical hardware; StrongBox or TEE required (CLIENT-SEC-03)")
            }
        } catch (se: SecurityException) {
            throw se
        } catch (t: Throwable) {
            if (isEmulatorOrTest) {
                // KeyInfo not available in JVM unit test mocks or certain emulator environments
                return
            }
            throw IllegalStateException("Hardware-backed KeyInfo check failed: ${t.message}", t)
        }
    }

    private fun getExistingKeyPair(): java.security.KeyPair? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val cert = ks.getCertificate(keyAlias) ?: return null
        val privateKey = ks.getKey(keyAlias, null) as? PrivateKey ?: return null
        return java.security.KeyPair(cert.publicKey, privateKey)
    }

    override fun sign(data: ByteArray): ByteArray {
        var kp = getExistingKeyPair()
        if (kp == null) {
            createKeyIfNeeded()
            kp = getExistingKeyPair() ?: throw IllegalStateException("Identity key missing for signing")
        }
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(kp.private)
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
    private var keyPair: java.security.KeyPair? = null

    init {
        createKey()
    }

    private fun createKey() {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        keyPair = kpg.generateKeyPair()
    }

    override val publicKeyDer: ByteArray
        get() {
            createKeyIfNeeded()
            return (keyPair ?: throw IllegalStateException("Key missing")).public.encoded
        }

    override fun sign(data: ByteArray): ByteArray {
        createKeyIfNeeded()
        val kp = keyPair ?: throw IllegalStateException("Key missing")
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(kp.private)
        signer.update(data)
        return signer.sign()
    }

    override fun deleteKey() {
        keyPair = null
    }

    override fun hasKey(): Boolean = keyPair != null

    override fun createKeyIfNeeded(): Boolean {
        if (keyPair == null) {
            createKey()
            return true
        }
        return false
    }
}
