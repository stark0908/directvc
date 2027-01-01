package com.directvc.crypto

import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec

internal actual fun x25519PrivateKey(pkcs8: ByteArray): EphemeralPrivateKey =
    KeyFactory.getInstance("X25519").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
