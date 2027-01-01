#pragma once
#include "hw_codecs.h"

/** Encoding and decoding on this laptop's video chip. */
const hw_codecs *videoChip();

// The two halves of videoChip(), one file each.
int chipCanEncode(int h265);
void *chipEncoderOpen(int h265, int width, int height, int fps, int bitsPerSecond);
void chipEncoderRate(void *encoder, int fps, int bitsPerSecond);
int chipEncoderEncode(void *encoder, const picture_view *in, int *key, const uint8_t **out);
void chipEncoderClose(void *encoder);
/** The device the encoder runs on, e.g. /dev/dri/renderD128, or null. */
const char *chipDevice();
