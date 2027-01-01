/*
 * Video chip functions. They are compiled with the app, against this system's libraries, and handed to
 * the call engine, which is compiled inside WebRTC's own tree and cannot see those libraries.
 */
#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    int width, height;
    int rotation;   /* clockwise degrees needed to show it upright */
    int bt709;      /* colours: 0 = BT.601, 1 = BT.709 */
    int full_range; /* 0 = the usual 16-235 */
    const uint8_t *y, *u, *v; /* v is null when u holds both, one after the other (NV12) */
    int y_stride, u_stride, v_stride;
} picture_view;

typedef struct {
    /* 1 if the chip can encode this kind (1 = H.265, 0 = H.264). */
    int (*can_encode)(int h265);
    void *(*encoder_open)(int h265, int width, int height, int fps, int bits_per_second);
    /* Takes effect with the next picture, without a new key picture. */
    void (*encoder_rate)(void *encoder, int fps, int bits_per_second);
    /* Returns the size of the encoded picture, or -1. *key asks for a key picture and tells if it is one. */
    int (*encoder_encode)(void *encoder, const picture_view *in, int *key, const uint8_t **out);
    void (*encoder_close)(void *encoder);

    void *(*decoder_open)(int h265);
    /* 1: *out is valid until the next call. 0: no picture yet. -1: error. */
    int (*decoder_decode)(void *decoder, const uint8_t *data, int size, picture_view *out);
    void (*decoder_close)(void *decoder);
} hw_codecs;

#ifdef __cplusplus
}
#endif
