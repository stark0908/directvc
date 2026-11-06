package main

import (
	"crypto/ecdsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/binary"
	"errors"
	"fmt"
)

// VerifyECDSASignature verifies an ASN.1 DER ECDSA P-256 signature against an X.509 DER public key.
func VerifyECDSASignature(publicKeyDER, data, signatureDER []byte) error {
	pub, err := x509.ParsePKIXPublicKey(publicKeyDER)
	if err != nil {
		return fmt.Errorf("failed to parse PKIX public key: %w", err)
	}

	ecPub, ok := pub.(*ecdsa.PublicKey)
	if !ok {
		return errors.New("public key is not an ECDSA key")
	}

	digest := sha256.Sum256(data)
	if !ecdsa.VerifyASN1(ecPub, digest[:], signatureDER) {
		return errors.New("signature verification failed")
	}
	return nil
}

// ComputeDaemonAuthData returns "DirectVC-daemon-v1" || challenge
func ComputeDaemonAuthData(challenge []byte) []byte {
	prefix := []byte("DirectVC-daemon-v1")
	out := make([]byte, len(prefix)+len(challenge))
	copy(out, prefix)
	copy(out[len(prefix):], challenge)
	return out
}

// ComputePairConfirmData returns "DirectVC-pair-confirm-v1" || PK_low || PK_high || Nonce_low || Nonce_high
func ComputePairConfirmData(pkLow, pkHigh, nonceLow, nonceHigh []byte) []byte {
	prefix := []byte("DirectVC-pair-confirm-v1")
	out := make([]byte, 0, len(prefix)+len(pkLow)+len(pkHigh)+len(nonceLow)+len(nonceHigh))
	out = append(out, prefix...)
	out = append(out, pkLow...)
	out = append(out, pkHigh...)
	out = append(out, nonceLow...)
	out = append(out, nonceHigh...)
	return out
}

// DerivePairingCode derives the 8-digit code modulo 100,000,000 as specified in Section 3.1
func DerivePairingCode(pkLow, pkHigh, nonceLow, nonceHigh []byte) string {
	h := sha256.New()
	h.Write([]byte("DirectVC-code-v1"))
	h.Write(pkLow)
	h.Write(pkHigh)
	h.Write(nonceLow)
	h.Write(nonceHigh)
	sum := h.Sum(nil)

	num := binary.BigEndian.Uint64(sum[:8])
	code := num % 100000000
	return fmt.Sprintf("%08d", code)
}

// CompareByteArrays compares two byte slices lexicographically (unsigned)
func CompareByteArrays(a, b []byte) int {
	minLen := len(a)
	if len(b) < minLen {
		minLen = len(b)
	}
	for i := 0; i < minLen; i++ {
		if a[i] != b[i] {
			return int(a[i]) - int(b[i])
		}
	}
	return len(a) - len(b)
}

// KeyFingerprint returns the first 8 hex bytes of the SHA-256 of the public key DER
func KeyFingerprint(pubKeyDER []byte) string {
	sum := sha256.Sum256(pubKeyDER)
	return fmt.Sprintf("%x", sum[:8])
}
