/* OpenSSL for the shared code. Every function returns 1 on success and 0 on any failure. */
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

#define DV_X25519_DER 44
#define DV_GCM_TAG 16
#define DV_EC_MAX 256

int dv_random(unsigned char *out, int size);
int dv_sha256(const unsigned char *data, int size, unsigned char *out32);
int dv_hmac_sha256(const unsigned char *key, int key_size, const unsigned char *data, int size, unsigned char *out32);

int dv_is_ec_key(const unsigned char *der, int size);
int dv_ecdsa_verify(const unsigned char *der, int der_size, const unsigned char *data, int size,
                    const unsigned char *signature, int signature_size);
/* Out buffers hold DV_EC_MAX bytes; the sizes used are stored in the int pointers. */
int dv_ec_new(unsigned char *private_der, int *private_size, unsigned char *public_der, int *public_size);
int dv_ec_sign(const unsigned char *private_der, int private_size, const unsigned char *data, int size,
               unsigned char *signature, int *signature_size);

int dv_x25519_new(unsigned char *private32, unsigned char *public_der44);
int dv_x25519(const unsigned char *private32, const unsigned char *peer_der, int peer_size, unsigned char *out32);

/* The ciphertext is the message followed by a 16-byte tag. */
int dv_gcm_encrypt(const unsigned char *key32, const unsigned char *nonce12, const unsigned char *aad, int aad_size,
                   const unsigned char *in, int size, unsigned char *out);
int dv_gcm_decrypt(const unsigned char *key32, const unsigned char *nonce12, const unsigned char *aad, int aad_size,
                   const unsigned char *in, int size, unsigned char *out);

#ifdef __cplusplus
}
#endif
