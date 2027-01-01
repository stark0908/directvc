package com.directvc.crypto

/** This device's long-term identity. The private key never leaves the platform's key store. */
interface IdentitySigner {
    val publicKeyDer: ByteArray
    fun sign(data: ByteArray): ByteArray
    fun deleteKey()
    fun hasKey(): Boolean
    fun createKeyIfNeeded(): Boolean
}
