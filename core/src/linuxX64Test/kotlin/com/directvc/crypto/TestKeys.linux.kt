package com.directvc.crypto

internal actual fun x25519PrivateKey(pkcs8: ByteArray): EphemeralPrivateKey = RawPrivateKey(pkcs8.copyOfRange(pkcs8.size - 32, pkcs8.size))
