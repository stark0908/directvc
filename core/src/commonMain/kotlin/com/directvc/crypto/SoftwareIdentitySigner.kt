package com.directvc.crypto

/** An identity key kept in memory. */
class SoftwareIdentitySigner : IdentitySigner {
    private var key: EcKeyPair? = Primitives.newEcKey()

    private fun key(): EcKeyPair = key ?: Primitives.newEcKey().also { key = it }

    override val publicKeyDer: ByteArray get() = key().publicKeyDer

    override fun sign(data: ByteArray): ByteArray = Primitives.signEcdsa(key().privateKeyDer, data)

    override fun deleteKey() { key = null }

    override fun hasKey(): Boolean = key != null

    override fun createKeyIfNeeded(): Boolean {
        if (hasKey()) return false
        key()
        return true
    }
}
