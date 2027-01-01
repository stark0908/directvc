package com.directvc.linux

import com.directvc.common.SecurityException
import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.EcKeyPair
import com.directvc.crypto.IdentitySigner
import com.directvc.crypto.Primitives

/** The system's keyring, holding one text for this app. */
interface SecretStore {
    /** Null if there is none. Throws if the keyring cannot be opened, which is not the same. */
    fun load(): String?
    fun save(text: String): Boolean
    fun delete(): Boolean
}

/** This laptop's identity key. It is kept in the keyring and in memory, never in a file of this app. */
class KeyringSigner(private val store: SecretStore) : IdentitySigner {
    private var loaded: EcKeyPair? = null

    private fun key(): EcKeyPair? = loaded ?: store.load()?.let(::decode)?.also { loaded = it }

    override val publicKeyDer: ByteArray get() = needed().publicKeyDer
    override fun sign(data: ByteArray): ByteArray = Primitives.signEcdsa(needed().privateKeyDer, data)
    override fun hasKey(): Boolean = key() != null

    override fun createKeyIfNeeded(): Boolean {
        if (hasKey()) return false
        val made = Primitives.newEcKey()
        if (!store.save("$VERSION.${CryptoUtils.toBase64Url(made.privateKeyDer)}.${CryptoUtils.toBase64Url(made.publicKeyDer)}"))
            throw IllegalStateException("The keyring did not save the key")
        loaded = made
        return true
    }

    override fun deleteKey() {
        if (!store.delete()) throw IllegalStateException("The keyring did not delete the key")
        loaded = null
    }

    private fun needed(): EcKeyPair = key() ?: throw SecurityException("No identity key")

    private fun decode(text: String): EcKeyPair {
        val parts = text.split('.')
        if (parts.size != 3 || parts[0] != VERSION) throw IllegalStateException("Unknown key format")
        val key = EcKeyPair(CryptoUtils.fromBase64Url(parts[1]), CryptoUtils.fromBase64Url(parts[2]))
        // Halves that do not belong together would fail much later, as a refused login.
        val probe = CryptoUtils.generateRandomNonce(16)
        check(Primitives.verifyEcdsa(key.publicKeyDer, probe, Primitives.signEcdsa(key.privateKeyDer, probe))) { "Damaged key" }
        return key
    }

    private companion object { const val VERSION = "1" }
}
