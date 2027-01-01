#include "codecs.h"

#include <algorithm>
#include <cmath>

#include "absl/strings/match.h"
#include "api/video/color_space.h"
#include "api/video/i420_buffer.h"
#include "api/video/nv12_buffer.h"
#include "api/video_codecs/builtin_video_encoder_factory.h"
#include "modules/video_coding/include/video_codec_interface.h"
#include "modules/video_coding/include/video_error_codes.h"
#include "third_party/libyuv/include/libyuv.h"

using namespace webrtc;

namespace {
bool isH265(const SdpVideoFormat &format) { return absl::EqualsIgnoreCase(format.name, "H265"); }

/** The same as the phone offers. */
std::vector<SdpVideoFormat> formats(bool h265)
{
    std::vector<SdpVideoFormat> out;
    if (h265)
        out.push_back(SdpVideoFormat("H265"));
    out.push_back(SdpVideoFormat("H264", {{"profile-level-id", "42e01f"}, {"level-asymmetry-allowed", "1"}, {"packetization-mode", "1"}}));
    return out;
}

scoped_refptr<VideoFrameBuffer> copyNv12(const picture_view &in)
{
    const auto out = NV12Buffer::Create(in.width, in.height);
    libyuv::CopyPlane(in.y, in.y_stride, out->MutableDataY(), out->StrideY(), in.width, in.height);
    libyuv::CopyPlane(in.u, in.u_stride, out->MutableDataUV(), out->StrideUV(), (in.width + 1) / 2 * 2, (in.height + 1) / 2);
    return out;
}

class ChipEncoder : public VideoEncoder
{
public:
    ChipEncoder(const hw_codecs *chip, bool h265, std::function<void()> lost) : m_chip(chip), m_h265(h265), m_lost(std::move(lost)) {}
    ~ChipEncoder() override { Release(); }

    int InitEncode(const VideoCodec *codec, const Settings &) override
    {
        m_width = codec->width;
        m_height = codec->height;
        m_fps = std::max<int>(1, int(codec->maxFramerate));
        m_bps = std::max<int>(lowestBps, int(codec->startBitrate) * 1000);
        return open() ? WEBRTC_VIDEO_CODEC_OK : failed();
    }

    int32_t RegisterEncodeCompleteCallback(EncodedImageCallback *callback) override { m_callback = callback; return WEBRTC_VIDEO_CODEC_OK; }

    int32_t Release() override
    {
        if (m_encoder)
            m_chip->encoder_close(m_encoder);
        m_encoder = nullptr;
        return WEBRTC_VIDEO_CODEC_OK;
    }

    void SetRates(const RateControlParameters &wanted) override
    {
        if (wanted.bitrate.get_sum_bps() == 0)
            return; // paused: no pictures will come
        m_bps = std::max<int>(lowestBps, int(wanted.bitrate.get_sum_bps()));
        if (wanted.framerate_fps >= 1)
            m_fps = int(std::lround(wanted.framerate_fps));
        if (m_encoder)
            m_chip->encoder_rate(m_encoder, m_fps, m_bps);
    }

    int32_t Encode(const VideoFrame &frame, const std::vector<VideoFrameType> *types) override
    {
        const auto picture = frame.video_frame_buffer()->ToI420();
        if (!picture || !m_callback)
            return WEBRTC_VIDEO_CODEC_ERROR;
        const picture_view in{picture->width(), picture->height(), 0, 0, 0, picture->DataY(), picture->DataU(), picture->DataV(),
            picture->StrideY(), picture->StrideU(), picture->StrideV()};
        int key = types && std::find(types->begin(), types->end(), VideoFrameType::kVideoFrameKey) != types->end();
        const uint8_t *data = nullptr;
        int size = m_encoder ? m_chip->encoder_encode(m_encoder, &in, &key, &data) : -1;
        if (size <= 0) { // the chip may have been reset, for example after sleep
            key = 1;
            size = open() ? m_chip->encoder_encode(m_encoder, &in, &key, &data) : -1;
        }
        if (size <= 0)
            return failed();

        EncodedImage image;
        image.SetEncodedData(EncodedImageBuffer::Create(data, size_t(size)));
        image._encodedWidth = uint32_t(m_width);
        image._encodedHeight = uint32_t(m_height);
        image.SetRtpTimestamp(frame.rtp_timestamp());
        image.capture_time_ms_ = frame.render_time_ms();
        image.ntp_time_ms_ = frame.ntp_time_ms();
        image._frameType = key ? VideoFrameType::kVideoFrameKey : VideoFrameType::kVideoFrameDelta;
        image.rotation_ = frame.rotation();
        CodecSpecificInfo about;
        about.codecType = m_h265 ? kVideoCodecH265 : kVideoCodecH264;
        if (!m_h265) {
            about.codecSpecific.H264.packetization_mode = H264PacketizationMode::NonInterleaved;
            about.codecSpecific.H264.temporal_idx = kNoTemporalIdx;
            about.codecSpecific.H264.idr_frame = key;
        }
        m_callback->OnEncodedImage(image, &about);
        return WEBRTC_VIDEO_CODEC_OK;
    }

    EncoderInfo GetEncoderInfo() const override
    {
        EncoderInfo info;
        info.implementation_name = "video-chip";
        info.is_hardware_accelerated = true;
        info.has_trusted_rate_controller = true;
        info.scaling_settings = ScalingSettings::kOff;
        info.requested_resolution_alignment = 2;
        return info;
    }

private:
    static constexpr int lowestBps = 50'000;

    bool open()
    {
        Release();
        m_encoder = m_chip->encoder_open(m_h265, m_width, m_height, m_fps, m_bps);
        return m_encoder;
    }

    int failed()
    {
        if (!m_reported)
            m_lost();
        m_reported = true;
        return WEBRTC_VIDEO_CODEC_ERROR;
    }

    const hw_codecs *const m_chip;
    const bool m_h265;
    const std::function<void()> m_lost;
    EncodedImageCallback *m_callback = nullptr;
    void *m_encoder = nullptr;
    int m_width = 0, m_height = 0, m_fps = 30, m_bps = 0;
    bool m_reported = false;
};

class ChipDecoder : public VideoDecoder
{
public:
    ChipDecoder(const hw_codecs *chip, bool h265, std::function<void()> lost) : m_chip(chip), m_h265(h265), m_lost(std::move(lost)) {}
    ~ChipDecoder() override { Release(); }

    bool Configure(const Settings &) override
    {
        Release();
        return (m_decoder = m_chip->decoder_open(m_h265));
    }

    int32_t Decode(const EncodedImage &in, int64_t) override
    {
        picture_view out{};
        const int got = m_decoder ? m_chip->decoder_decode(m_decoder, in.data(), int(in.size()), &out) : -1;
        if (got < 0) {
            // Start afresh. WebRTC now asks the other side for a key picture.
            if (++m_failures % failuresUntilLost == 0)
                m_lost();
            Configure({});
            return WEBRTC_VIDEO_CODEC_ERROR;
        }
        if (got == 0)
            return WEBRTC_VIDEO_CODEC_OK;
        m_failures = 0;
        scoped_refptr<VideoFrameBuffer> picture;
        if (out.v)
            picture = I420Buffer::Copy(out.width, out.height, out.y, out.y_stride, out.u, out.u_stride, out.v, out.v_stride);
        else
            picture = copyNv12(out);
        VideoFrame frame = VideoFrame::Builder()
            .set_video_frame_buffer(picture)
            .set_rtp_timestamp(in.RtpTimestamp())
            .set_ntp_time_ms(in.ntp_time_ms_)
            .set_color_space(ColorSpace(ColorSpace::PrimaryID::kUnspecified, ColorSpace::TransferID::kUnspecified,
                out.bt709 ? ColorSpace::MatrixID::kBT709 : ColorSpace::MatrixID::kSMPTE170M,
                out.full_range ? ColorSpace::RangeID::kFull : ColorSpace::RangeID::kLimited))
            .build();
        m_callback->Decoded(frame, std::nullopt, std::nullopt);
        return WEBRTC_VIDEO_CODEC_OK;
    }

    int32_t RegisterDecodeCompleteCallback(DecodedImageCallback *callback) override { m_callback = callback; return WEBRTC_VIDEO_CODEC_OK; }

    int32_t Release() override
    {
        if (m_decoder)
            m_chip->decoder_close(m_decoder);
        m_decoder = nullptr;
        return WEBRTC_VIDEO_CODEC_OK;
    }

    DecoderInfo GetDecoderInfo() const override
    {
        DecoderInfo info;
        info.implementation_name = "video-chip";
        info.is_hardware_accelerated = true;
        return info;
    }

private:
    static constexpr int failuresUntilLost = 3;

    const hw_codecs *const m_chip;
    const bool m_h265;
    const std::function<void()> m_lost;
    DecodedImageCallback *m_callback = nullptr;
    void *m_decoder = nullptr;
    int m_failures = 0;
};

class Encoders : public VideoEncoderFactory
{
public:
    Encoders(const hw_codecs *chip, std::function<void()> lost) : m_chip(chip), m_lost(std::move(lost)) {}
    std::vector<SdpVideoFormat> GetSupportedFormats() const override { return formats(m_chip->can_encode(1)); }
    std::unique_ptr<VideoEncoder> Create(const Environment &env, const SdpVideoFormat &format) override
    {
        if (m_chip->can_encode(isH265(format)))
            return std::make_unique<ChipEncoder>(m_chip, isH265(format), m_lost);
        return CreateBuiltinVideoEncoderFactory()->Create(env, format); // H.264 on the processor
    }

private:
    const hw_codecs *const m_chip;
    const std::function<void()> m_lost;
};

class Decoders : public VideoDecoderFactory
{
public:
    Decoders(const hw_codecs *chip, std::function<void()> lost) : m_chip(chip), m_lost(std::move(lost)) {}
    // Only what can also be sent, so both directions use the same kind.
    std::vector<SdpVideoFormat> GetSupportedFormats() const override { return formats(m_chip->can_encode(1)); }
    std::unique_ptr<VideoDecoder> Create(const Environment &, const SdpVideoFormat &format) override
    {
        return std::make_unique<ChipDecoder>(m_chip, isH265(format), m_lost);
    }

private:
    const hw_codecs *const m_chip;
    const std::function<void()> m_lost;
};
}

std::unique_ptr<VideoEncoderFactory> createEncoders(const hw_codecs *chip, std::function<void()> lost)
{
    return std::make_unique<Encoders>(chip, std::move(lost));
}

std::unique_ptr<VideoDecoderFactory> createDecoders(const hw_codecs *chip, std::function<void()> lost)
{
    return std::make_unique<Decoders>(chip, std::move(lost));
}
