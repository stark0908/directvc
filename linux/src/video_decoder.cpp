#include "video_chip.h"
#include <cstring>
#include <memory>
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/hwcontext.h>
}

// Decoding: FFmpeg reads the stream and the chip does the work. Without a chip FFmpeg does both.

namespace {
struct Decoder {
    AVCodecContext *codec = nullptr;
    AVPacket *packet = av_packet_alloc();
    AVFrame *frame = av_frame_alloc(), *copied = av_frame_alloc();
    ~Decoder()
    {
        avcodec_free_context(&codec);
        av_packet_free(&packet);
        av_frame_free(&frame);
        av_frame_free(&copied);
    }
};

AVPixelFormat pick(AVCodecContext *codec, const AVPixelFormat *offered)
{
    if (codec->hw_device_ctx)
        for (auto *it = offered; *it != AV_PIX_FMT_NONE; it++)
            if (*it == AV_PIX_FMT_VAAPI)
                return *it;
    return avcodec_default_get_format(codec, offered);
}

void *open(int h265)
{
    auto d = std::make_unique<Decoder>();
    const AVCodec *kind = avcodec_find_decoder(h265 ? AV_CODEC_ID_HEVC : AV_CODEC_ID_H264);
    if (!kind || !d->packet || !d->frame || !d->copied || !(d->codec = avcodec_alloc_context3(kind)))
        return nullptr;
    if (chipDevice())
        av_hwdevice_ctx_create(&d->codec->hw_device_ctx, AV_HWDEVICE_TYPE_VAAPI, chipDevice(), nullptr, 0);
    d->codec->get_format = pick;
    d->codec->flags |= AV_CODEC_FLAG_LOW_DELAY;
    d->codec->thread_type = FF_THREAD_SLICE; // other threads would hold pictures back
    d->codec->thread_count = d->codec->hw_device_ctx ? 1 : 4;
    return avcodec_open2(d->codec, kind, nullptr) < 0 ? nullptr : d.release();
}

int decode(void *decoder, const uint8_t *data, int size, picture_view *out)
{
    auto *d = static_cast<Decoder *>(decoder);
    if (av_new_packet(d->packet, size) < 0)
        return -1;
    memcpy(d->packet->data, data, size_t(size));
    const int sent = avcodec_send_packet(d->codec, d->packet);
    av_packet_unref(d->packet);
    if (sent < 0)
        return -1;
    av_frame_unref(d->frame);
    const int got = avcodec_receive_frame(d->codec, d->frame);
    if (got == AVERROR(EAGAIN))
        return 0;
    if (got < 0)
        return -1;
    const AVFrame *frame = d->frame;
    if (frame->format == AV_PIX_FMT_VAAPI) {
        av_frame_unref(d->copied);
        if (av_hwframe_transfer_data(d->copied, d->frame, 0) < 0)
            return -1;
        frame = d->copied;
    }
    const bool nv12 = frame->format == AV_PIX_FMT_NV12;
    if (!nv12 && frame->format != AV_PIX_FMT_YUV420P && frame->format != AV_PIX_FMT_YUVJ420P)
        return -1;
    *out = {d->frame->width, d->frame->height, 0, d->frame->colorspace == AVCOL_SPC_BT709,
        d->frame->color_range == AVCOL_RANGE_JPEG, frame->data[0], frame->data[1], nv12 ? nullptr : frame->data[2],
        frame->linesize[0], frame->linesize[1], nv12 ? 0 : frame->linesize[2]};
    return 1;
}
}

const hw_codecs *videoChip()
{
    static const hw_codecs it = {chipCanEncode, chipEncoderOpen, chipEncoderRate, chipEncoderEncode, chipEncoderClose,
        open, decode, [](void *d) { delete static_cast<Decoder *>(d); }};
    return &it;
}
