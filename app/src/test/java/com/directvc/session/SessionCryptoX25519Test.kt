package com.directvc.session

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.security.KeyPairGenerator

/** Android 13/14 only know X25519 as "XDH"; both names must yield interoperable X25519 keys. */
class SessionCryptoX25519Test {
    @Test fun xdhKeysAgreeWithX25519Keys() {
        val xdh = KeyPairGenerator.getInstance("XDH").generateKeyPair()
        val x25519 = SessionCrypto.generateEphemeralX25519()
        assertArrayEquals(
            SessionCrypto.computeSharedSecret(xdh.private, x25519.publicKeyDer),
            SessionCrypto.computeSharedSecret(x25519.privateKey, xdh.public.encoded)
        )
    }
}
