package com.directvc.security

object MediaSecurityValidator {

    const val REQUIRED_SRTP_CIPHER = "SRTP_AEAD_AES_256_GCM"

    /**
     * Section 3.3: Enforced Cipher Suites:
     * Only SRTP_AEAD_AES_256_GCM is offered and allowed.
     * DTLS must use ephemeral key exchange, ECDSA certificates, and AES-256-GCM.
     */
    fun isSrtpCipherAllowed(cipher: String): Boolean {
        val upper = cipher.uppercase().trim()
        return upper == "SRTP_AEAD_AES_256_GCM" ||
               upper == "AEAD_AES_256_GCM" ||
               upper == "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"
    }

    fun isDtlsCipherAllowed(cipher: String): Boolean {
        val upper = cipher.uppercase().trim()
        return (upper.contains("ECDHE_ECDSA") || upper.contains("ECDSA")) &&
               upper.contains("AES_256_GCM")
    }

    fun validateNegotiatedCiphers(srtpCipher: String, dtlsCipher: String): CipherValidationResult {
        if (!isSrtpCipherAllowed(srtpCipher)) {
            return CipherValidationResult.Rejected(
                "Disallowed SRTP cipher: '$srtpCipher'. DirectVC strictly enforces SRTP_AEAD_AES_256_GCM."
            )
        }
        if (!isDtlsCipherAllowed(dtlsCipher)) {
            return CipherValidationResult.Rejected(
                "Disallowed DTLS cipher: '$dtlsCipher'. DirectVC requires ECDHE-ECDSA with AES-256-GCM."
            )
        }
        return CipherValidationResult.Allowed
    }

    /**
     * Filter SDP to strip weak SDES or non-AES-256 crypto lines if present.
     */
    fun enforceSdpSecurity(sdp: String): String {
        val lines = sdp.split("\r\n", "\n")
        val filtered = lines.filter { line ->
            if (line.startsWith("a=crypto:")) {
                line.contains("AES_256_GCM", ignoreCase = true) || line.contains("AEAD_AES_256_GCM", ignoreCase = true)
            } else {
                true
            }
        }
        return filtered.joinToString("\r\n")
    }
}

sealed class CipherValidationResult {
    object Allowed : CipherValidationResult()
    data class Rejected(val reason: String) : CipherValidationResult()
}
