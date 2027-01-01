#include "crypto.h"

#include <openssl/ec.h>
#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/rand.h>
#include <openssl/x509.h>
#include <string.h>

/* Empty Kotlin arrays arrive as null. */
static const unsigned char *bytes(const unsigned char *data) { return data ? data : (const unsigned char *)""; }

static EVP_PKEY *public_key(const unsigned char *der, int size, int type) {
    const unsigned char *at = der;
    EVP_PKEY *key = der ? d2i_PUBKEY(NULL, &at, size) : NULL;
    if (key && (at != der + size || EVP_PKEY_get_base_id(key) != type)) {
        EVP_PKEY_free(key);
        key = NULL;
    }
    return key;
}

int dv_random(unsigned char *out, int size) { return size == 0 || RAND_bytes(out, size) == 1; }

int dv_sha256(const unsigned char *data, int size, unsigned char *out32) {
    return EVP_Digest(bytes(data), size, out32, NULL, EVP_sha256(), NULL) == 1;
}

int dv_hmac_sha256(const unsigned char *key, int key_size, const unsigned char *data, int size, unsigned char *out32) {
    return HMAC(EVP_sha256(), bytes(key), key_size, bytes(data), size, out32, NULL) != NULL;
}

int dv_is_ec_key(const unsigned char *der, int size) {
    EVP_PKEY *key = public_key(der, size, EVP_PKEY_EC);
    EVP_PKEY_free(key);
    return key != NULL;
}

int dv_ecdsa_verify(const unsigned char *der, int der_size, const unsigned char *data, int size,
                    const unsigned char *signature, int signature_size) {
    EVP_PKEY *key = public_key(der, der_size, EVP_PKEY_EC);
    EVP_MD_CTX *ctx = EVP_MD_CTX_new();
    int ok = key && ctx && EVP_DigestVerifyInit(ctx, NULL, EVP_sha256(), NULL, key) == 1 &&
             EVP_DigestVerify(ctx, bytes(signature), signature_size, bytes(data), size) == 1;
    EVP_MD_CTX_free(ctx);
    EVP_PKEY_free(key);
    return ok;
}

int dv_ec_new(unsigned char *private_der, int *private_size, unsigned char *public_der, int *public_size) {
    EVP_PKEY *key = EVP_EC_gen("P-256");
    *private_size = key ? i2d_PrivateKey(key, NULL) : 0;
    *public_size = key ? i2d_PUBKEY(key, NULL) : 0;
    int ok = *private_size > 0 && *private_size <= DV_EC_MAX && *public_size > 0 && *public_size <= DV_EC_MAX &&
             i2d_PrivateKey(key, &private_der) > 0 && i2d_PUBKEY(key, &public_der) > 0;
    EVP_PKEY_free(key);
    return ok;
}

int dv_ec_sign(const unsigned char *private_der, int private_size, const unsigned char *data, int size,
               unsigned char *signature, int *signature_size) {
    const unsigned char *at = private_der;
    EVP_PKEY *key = private_der ? d2i_AutoPrivateKey(NULL, &at, private_size) : NULL;
    EVP_MD_CTX *ctx = EVP_MD_CTX_new();
    size_t used = DV_EC_MAX;
    int ok = key && ctx && EVP_PKEY_get_base_id(key) == EVP_PKEY_EC &&
             EVP_DigestSignInit(ctx, NULL, EVP_sha256(), NULL, key) == 1 &&
             EVP_DigestSign(ctx, signature, &used, bytes(data), size) == 1;
    *signature_size = ok ? (int)used : 0;
    EVP_MD_CTX_free(ctx);
    EVP_PKEY_free(key);
    return ok;
}

int dv_x25519_new(unsigned char *private32, unsigned char *public_der44) {
    EVP_PKEY *key = EVP_PKEY_Q_keygen(NULL, NULL, "X25519");
    size_t used = 32;
    int ok = key && EVP_PKEY_get_raw_private_key(key, private32, &used) == 1 && used == 32 &&
             i2d_PUBKEY(key, NULL) == DV_X25519_DER && i2d_PUBKEY(key, &public_der44) == DV_X25519_DER;
    EVP_PKEY_free(key);
    return ok;
}

int dv_x25519(const unsigned char *private32, const unsigned char *peer_der, int peer_size, unsigned char *out32) {
    EVP_PKEY *key = EVP_PKEY_new_raw_private_key(EVP_PKEY_X25519, NULL, private32, 32);
    EVP_PKEY *peer = public_key(peer_der, peer_size, EVP_PKEY_X25519);
    EVP_PKEY_CTX *ctx = key ? EVP_PKEY_CTX_new(key, NULL) : NULL;
    size_t used = 32;
    int ok = peer && ctx && EVP_PKEY_derive_init(ctx) == 1 && EVP_PKEY_derive_set_peer(ctx, peer) == 1 &&
             EVP_PKEY_derive(ctx, out32, &used) == 1 && used == 32;
    EVP_PKEY_CTX_free(ctx);
    EVP_PKEY_free(peer);
    EVP_PKEY_free(key);
    return ok;
}

int dv_gcm_encrypt(const unsigned char *key32, const unsigned char *nonce12, const unsigned char *aad, int aad_size,
                   const unsigned char *in, int size, unsigned char *out) {
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    unsigned char rest[16];
    int used = 0;
    int ok = ctx && EVP_EncryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, key32, nonce12) == 1 &&
             EVP_EncryptUpdate(ctx, NULL, &used, bytes(aad), aad_size) == 1 &&
             EVP_EncryptUpdate(ctx, out, &used, bytes(in), size) == 1 && EVP_EncryptFinal_ex(ctx, rest, &used) == 1 &&
             EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_GET_TAG, DV_GCM_TAG, out + size) == 1;
    EVP_CIPHER_CTX_free(ctx);
    return ok;
}

int dv_gcm_decrypt(const unsigned char *key32, const unsigned char *nonce12, const unsigned char *aad, int aad_size,
                   const unsigned char *in, int size, unsigned char *out) {
    if (size < DV_GCM_TAG) return 0;
    size -= DV_GCM_TAG;
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    unsigned char rest[16], tag[DV_GCM_TAG], none[1];
    int used = 0;
    memcpy(tag, in + size, DV_GCM_TAG);
    int ok = ctx && EVP_DecryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, key32, nonce12) == 1 &&
             EVP_DecryptUpdate(ctx, NULL, &used, bytes(aad), aad_size) == 1 &&
             EVP_DecryptUpdate(ctx, out ? out : none, &used, in, size) == 1 &&
             EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_TAG, DV_GCM_TAG, tag) == 1 &&
             EVP_DecryptFinal_ex(ctx, rest, &used) == 1;
    EVP_CIPHER_CTX_free(ctx);
    return ok;
}
