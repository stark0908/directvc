package com.directvc.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSecurityValidatorTest {

    @Test
    fun testAllowsAllowedCiphers() {
        val srtpCipher = "SRTP_AEAD_AES_256_GCM"
        val dtlsCipher = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"

        val result = MediaSecurityValidator.validateNegotiatedCiphers(srtpCipher, dtlsCipher)
        assertTrue(result is CipherValidationResult.Allowed)
    }

    @Test
    fun testRejectsWeakerSrtpCiphers() {
        val weakCiphers = listOf(
            "AES_CM_128_HMAC_SHA1_80",
            "AES_CM_128_HMAC_SHA1_32",
            "SRTP_AES128_CM_SHA1_80",
            "SRTP_AEAD_AES_128_GCM",
            "NULL_MAC",
            ""
        )
        val validDtls = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"

        for (weak in weakCiphers) {
            val result = MediaSecurityValidator.validateNegotiatedCiphers(weak, validDtls)
            assertTrue("Must reject weak SRTP cipher: $weak", result is CipherValidationResult.Rejected)
        }
    }

    @Test
    fun testRejectsWeakerOrNonEcdsaDtlsCiphers() {
        val weakDtlsCiphers = listOf(
            "TLS_RSA_WITH_AES_128_CBC_SHA",
            "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
            "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384", // RSA disallowed, must be ECDSA
            "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256" // AES-128 disallowed, must be AES-256
        )
        val validSrtp = "SRTP_AEAD_AES_256_GCM"

        for (weak in weakDtlsCiphers) {
            val result = MediaSecurityValidator.validateNegotiatedCiphers(validSrtp, weak)
            assertTrue("Must reject weak or non-ECDSA DTLS cipher: $weak", result is CipherValidationResult.Rejected)
        }
    }

    @Test
    fun testSdpSecurityStripping() {
        val sdp = """
            v=0
            o=- 12345 2 IN IP4 127.0.0.1
            s=-
            t=0 0
            m=audio 9 UDP/TLS/RTP/SAVPF 111
            a=crypto:1 AES_CM_128_HMAC_SHA1_80 inline:W3fjd82j...
            a=crypto:2 AEAD_AES_256_GCM inline:AbCdEf12...
        """.trimIndent()

        val filtered = MediaSecurityValidator.enforceSdpSecurity(sdp)
        assertFalse("Must strip weak AES-128 crypto line", filtered.contains("AES_CM_128_HMAC_SHA1_80"))
        assertTrue("Must retain AES-256-GCM crypto line", filtered.contains("AEAD_AES_256_GCM"))
    }
}
