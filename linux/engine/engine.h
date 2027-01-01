/*
 * The call engine: WebRTC with the same security patch as on the phone. It is compiled inside WebRTC's own
 * tree into libreminder-engine.so (see build.sh) and only speaks this plain C language.
 *
 * The functions have the shape that dv_platform in door.h asks for, so they can be put straight into it.
 * They must be called from one thread; only engine_start and engine_stop may block for long.
 */
#pragma once
#include "door.h"
#include "hw_codecs.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    void *ctx;
    const hw_codecs *chip; /* must stay valid */
    /* Both are called from the engine's own threads. event gets what dv_engine_event takes. */
    void (*event)(long long id, int kind, long long request, int number, const char *extra, const char *text);
    /* A picture of the shown engine, from the other side or from this laptop. Valid during the call. */
    void (*picture)(void *ctx, int remote, const picture_view *picture);
    /* For tests: a drawn picture instead of the camera (next_camera turns it upright), and made-up speech instead of the microphone. */
    int fake_devices;
} engine_host;

#define ENGINE_API __attribute__((visibility("default")))

ENGINE_API void engine_start(const engine_host *host);
/* Waits until everything is closed. */
ENGINE_API void engine_stop(void);

ENGINE_API int engine_open(void *, long long id, int offerer, const dv_engine_config *config);
ENGINE_API void engine_close(void *, long long id);
ENGINE_API void engine_show(void *, long long id);
ENGINE_API void engine_create(void *, long long id, long long request, int offer, int ice_restart);
ENGINE_API void engine_describe(void *, long long id, long long request, int local, int offer, const char *sdp);
ENGINE_API void engine_candidate(void *, long long id, const char *mid, int mline, const char *candidate);
ENGINE_API int engine_send(void *, long long id, const char *text);
ENGINE_API void engine_audio(void *, long long id, int on);
ENGINE_API void engine_video(void *, long long id, int on);
ENGINE_API void engine_source(void *, long long id, int source, int width, int height, int fps);
ENGINE_API void engine_next_camera(void *, long long id);
ENGINE_API void engine_pick_screen(void *, long long id, int on);
ENGINE_API void engine_output(void *, long long id, int width, int height, int fps);
ENGINE_API int engine_bitrate(void *, long long id, int min, int start, int max);
ENGINE_API int engine_sender(void *, long long id, int min, int max, int fps);
ENGINE_API void engine_keyframe(void *, long long id);
ENGINE_API void engine_stats(void *, long long id, long long request);

#ifdef __cplusplus
}
#endif
