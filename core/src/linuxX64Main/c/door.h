/*
 * The door between the shared code and the Linux app.
 *
 * The Linux app fills in dv_platform and calls dv_start once. Except for wake, the shared code calls
 * these functions only from the thread that called dv_start, and never keeps the text it passes.
 */
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

/* How to connect. Valid only during the call that gets it. */
typedef struct {
    const char *stun_servers; /* separated by spaces */
    const char *field_trials;
    int candidate_pool_size, max_ipv6_networks, receiving_timeout_ms, backup_ping_interval_ms;
    int audio_bitrate;
    double audio_priority;
} dv_engine_config;

typedef struct {
    void *ctx;

    /* Call dv_tick soon on the main thread. May be called from any thread. */
    void (*wake)(void *ctx);
    /* Call dv_tick after this many milliseconds. Replaces the previous time; negative cancels it. */
    void (*wake_after)(void *ctx, long long ms);

    /* Connections to the server. Answers come through dv_socket_event with the same id. */
    void (*socket_open)(void *ctx, long long id, const char *url);
    int (*socket_send)(void *ctx, long long id, const char *text);
    void (*socket_close)(void *ctx, long long id, int code, const char *reason);
    void (*socket_cancel)(void *ctx, long long id);

    /* The one secret: this laptop's identity. Load returns its length, 0 if there is none, -1 if it cannot be read. */
    int (*secret_load)(void *ctx, char *out, int size);
    int (*secret_save)(void *ctx, const char *text);
    int (*secret_delete)(void *ctx);

    /* A new value for the screen: one name and its value as JSON. */
    void (*show)(void *ctx, const char *name, const char *json);
    void (*chime)(void *ctx);
    /* A call is running: keep the laptop awake. */
    void (*in_call)(void *ctx, int running);

    /* One direct connection. Answers come through dv_engine_event with the same id. */
    int (*engine_open)(void *ctx, long long id, int offerer, const dv_engine_config *config);
    void (*engine_close)(void *ctx, long long id);
    /* The engine whose pictures are on the screen; 0 for none. */
    void (*engine_show)(void *ctx, long long id);
    void (*engine_create)(void *ctx, long long id, long long request, int offer, int ice_restart);
    void (*engine_describe)(void *ctx, long long id, long long request, int local, int offer, const char *sdp);
    void (*engine_candidate)(void *ctx, long long id, const char *mid, int mline, const char *candidate);
    int (*engine_send)(void *ctx, long long id, const char *text);
    void (*engine_audio)(void *ctx, long long id, int on);
    void (*engine_video)(void *ctx, long long id, int on);
    /* Where the picture comes from: DV_SOURCE_*. */
    void (*engine_source)(void *ctx, long long id, int source, int width, int height, int fps);
    void (*engine_next_camera)(void *ctx, long long id);
    /* 1: ask the user which screen or window to share. 0: stop capturing it, or stop asking. */
    void (*engine_pick_screen)(void *ctx, long long id, int on);
    /* Largest picture size and rate to send. */
    void (*engine_output)(void *ctx, long long id, int width, int height, int fps);
    /* start is 0 when the current estimate must stay. */
    int (*engine_bitrate)(void *ctx, long long id, int min, int start, int max);
    int (*engine_sender)(void *ctx, long long id, int min, int max, int fps);
    void (*engine_keyframe)(void *ctx, long long id);
    void (*engine_stats)(void *ctx, long long id, long long request);
} dv_platform;

#define DV_SOURCE_NONE 0
#define DV_SOURCE_CAMERA 1
#define DV_SOURCE_SCREEN 2

#define DV_SOCKET_OPEN 1
#define DV_SOCKET_TEXT 2   /* text */
#define DV_SOCKET_CLOSED 3 /* number = code, text = reason */
#define DV_SOCKET_FAILED 4 /* text = kind of failure */

#define DV_ENGINE_DONE 1          /* request, text = description or statistics */
#define DV_ENGINE_FAILED 2        /* request */
#define DV_ENGINE_CANDIDATE 3     /* number = line, extra = mid, text = candidate */
#define DV_ENGINE_GATHERED 4
#define DV_ENGINE_ICE 5           /* text = state, as in the WebRTC standard, e.g. "disconnected" */
#define DV_ENGINE_CONNECTION 6    /* text = state */
#define DV_ENGINE_CHANNEL 7       /* number = 1 open, 0 closed */
#define DV_ENGINE_MESSAGE 8       /* text */
#define DV_ENGINE_CAMERA_LOST 9
#define DV_ENGINE_ENCODER_LOST 10
#define DV_ENGINE_DECODER_LOST 11
#define DV_ENGINE_SCREEN_STARTED 12 /* picked, or its size changed: number = width, extra = height */
#define DV_ENGINE_SCREEN_STOPPED 13 /* nothing picked, or the picked window is gone */

#ifndef DV_CINTEROP
/* Written in Kotlin. dv_start returns 0 if the data folder cannot be used. */
int dv_start(const dv_platform *platform, const char *data_folder, const char *version, int debug);
void dv_tick(void);
void dv_stop(void);
/* What the user did, as JSON: {"do": "start_call", ...}. */
void dv_action(const char *json);
/* May be called from any thread. */
void dv_socket_event(long long id, int kind, int number, const char *text);
void dv_engine_event(long long id, int kind, long long request, int number, const char *extra, const char *text);
#endif

#ifdef __cplusplus
}
#endif
