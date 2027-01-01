package com.directvc.security

import com.directvc.testing.assertFalse
import com.directvc.testing.assertTrue
import kotlin.test.Test

class MediaSecurityValidatorTest {

    @Test
    fun testAllowsAllowedCiphers() {
        val srtpCipher = "SRTP_AEAD_AES_256_GCM"
        val dtlsCipher = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"

        val result = MediaSecurityValidator.validateNegotiatedCiphers(srtpCipher, dtlsCipher)
        assertTrue(result is CipherValidationResult.Allowed)
    }

    @Test
    fun testRejectsDtlsCipherNamePassedAsSrtpCipher() {
        val dtlsCipher = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"
        // Passing the DTLS cipher suite as the SRTP suite must be rejected
        val result = MediaSecurityValidator.validateNegotiatedCiphers(dtlsCipher, dtlsCipher)
        assertTrue("SRTP cipher validator must NOT accept a DTLS cipher suite", result is CipherValidationResult.Rejected)
    }

    @Test
    fun testRejectsMissingOrUnknownStats() {
        val validSrtp = "SRTP_AEAD_AES_256_GCM"
        val validDtls = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"

        // Null SRTP
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers(null, validDtls) is CipherValidationResult.Rejected)
        // Null DTLS
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers(validSrtp, null) is CipherValidationResult.Rejected)
        // Both null
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers(null, null) is CipherValidationResult.Rejected)
        // Blank SRTP
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers("   ", validDtls) is CipherValidationResult.Rejected)
        // Blank DTLS
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers(validSrtp, "   ") is CipherValidationResult.Rejected)
        // Unknown SRTP
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers("unknown", validDtls) is CipherValidationResult.Rejected)
        // Unknown DTLS
        assertTrue(MediaSecurityValidator.validateNegotiatedCiphers(validSrtp, "unknown") is CipherValidationResult.Rejected)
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
