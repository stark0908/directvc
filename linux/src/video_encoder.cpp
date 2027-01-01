#include "video_chip.h"
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <memory>
#include <string>
#include <unistd.h>
#include <va/va.h>
#include <va/va_drm.h>
#include <va/va_enc_h264.h>
#include <va/va_enc_hevc.h>
#include <vector>

// Encoding straight on the chip (VA-API). FFmpeg could do it too, but only with a fixed data rate: every
// change would need a new encoder and a large key picture, and a call changes its rate all the time.

namespace {

/** Writes the headers of a stream bit by bit. */
class Bits
{
public:
    void u(uint32_t value, int count)
    {
        while (count--) {
            if (m_bits % 8 == 0)
                m_bytes.push_back(0);
            m_bytes.back() |= ((value >> count) & 1) << (7 - m_bits++ % 8);
        }
    }
    void ue(uint32_t value)
    {
        const int length = 31 - __builtin_clz(value + 1);
        u(0, length);
        u(value + 1, length + 1);
    }
    void se(int value) { ue(value > 0 ? uint32_t(value) * 2 - 1 : uint32_t(-value) * 2); }
    /** A one, then zeros up to the next whole byte. */
    void finish()
    {
        u(1, 1);
        while (m_bits % 8)
            u(0, 1);
    }

    /** The unit as it goes into the stream. [length] gets the number of bits that count. */
    std::vector<uint8_t> unit(unsigned &length) const
    {
        std::vector<uint8_t> out{0, 0, 0, 1};
        int zeros = 0;
        for (const uint8_t byte : m_bytes) {
            if (zeros == 2 && byte <= 3) {
                out.push_back(3);
                zeros = 0;
            }
            out.push_back(byte);
            zeros = byte ? 0 : zeros + 1;
        }
        length = unsigned(out.size() * 8 - (8 - m_bits % 8) % 8);
        return out;
    }

private:
    std::vector<uint8_t> m_bytes;
    int m_bits = 0;
};

struct Chip {
    VADisplay display = nullptr;
    std::string device;
    bool lowPower[2] = {}; // for H.264 and H.265: which of the chip's two encoders
    bool can[2] = {};
};

constexpr VAProfile profiles[2] = {VAProfileH264ConstrainedBaseline, VAProfileHEVCMain};
constexpr uint32_t wantedHeaders = VA_ENC_PACKED_HEADER_SEQUENCE | VA_ENC_PACKED_HEADER_SLICE;

/** The first graphics chip that can encode. Stays open while the app runs. */
const Chip &chip()
{
    static const Chip it = [] {
        for (int n = 128; n < 136; n++) {
            Chip chip;
            chip.device = "/dev/dri/renderD" + std::to_string(n);
            const int file = open(chip.device.c_str(), O_RDWR | O_CLOEXEC);
            if (file < 0)
                continue;
            chip.display = vaGetDisplayDRM(file);
            vaSetInfoCallback(chip.display, nullptr, nullptr);
            int major, minor;
            if (chip.display && vaInitialize(chip.display, &major, &minor) == VA_STATUS_SUCCESS) {
                for (int h265 = 0; h265 < 2; h265++) {
                    for (const auto entry : {VAEntrypointEncSliceLP, VAEntrypointEncSlice}) {
                        VAConfigAttrib has[3] = {{VAConfigAttribRTFormat, 0}, {VAConfigAttribRateControl, 0}, {VAConfigAttribEncPackedHeaders, 0}};
                        if (chip.can[h265] || vaGetConfigAttributes(chip.display, profiles[h265], entry, has, 3) != VA_STATUS_SUCCESS)
                            continue;
                        const bool usable = !(has[0].value & VA_ATTRIB_NOT_SUPPORTED) && (has[0].value & VA_RT_FORMAT_YUV420)
                            && !(has[1].value & VA_ATTRIB_NOT_SUPPORTED) && (has[1].value & VA_RC_CBR)
                            && !(has[2].value & VA_ATTRIB_NOT_SUPPORTED) && (has[2].value & wantedHeaders) == wantedHeaders;
                        chip.can[h265] = usable;
                        chip.lowPower[h265] = usable && entry == VAEntrypointEncSliceLP;
                    }
                }
                if (chip.can[0] || chip.can[1])
                    return chip;
            }
            if (chip.display)
                vaTerminate(chip.display);
            close(file);
        }
        return Chip{};
    }();
    return it;
}

int align16(int size) { return (size + 15) & ~15; }

class Encoder
{
public:
    Encoder(bool h265, int width, int height, int fps, int bps)
        : m_h265(h265), m_width(width), m_height(height), m_codedWidth(align16(width)), m_codedHeight(align16(height)), m_fps(fps), m_bps(bps)
    {
    }

    ~Encoder()
    {
        const VADisplay va = chip().display;
        if (m_coded != VA_INVALID_ID)
            vaDestroyBuffer(va, m_coded);
        if (m_image.image_id != VA_INVALID_ID)
            vaDestroyImage(va, m_image.image_id);
        if (m_context != VA_INVALID_ID)
            vaDestroyContext(va, m_context);
        if (m_surfaces[0] != VA_INVALID_ID)
            vaDestroySurfaces(va, m_surfaces, 3);
        if (m_config != VA_INVALID_ID)
            vaDestroyConfig(va, m_config);
    }

    bool open()
    {
        const Chip &c = chip();
        if (!c.can[m_h265] || m_width < 128 || m_height < 128 || m_width % 2 || m_height % 2)
            return false;
        const auto entry = c.lowPower[m_h265] ? VAEntrypointEncSliceLP : VAEntrypointEncSlice;
        VAConfigAttrib extra[3] = {{VAConfigAttribPredictionDirection, 0}, {VAConfigAttribEncHEVCFeatures, 0}, {VAConfigAttribEncHEVCBlockSizes, 0}};
        vaGetConfigAttributes(c.display, profiles[m_h265], entry, extra, 3);
        // Some chips have no simple "P" pictures in H.265, only "B" pictures that may also look back.
        m_onlyB = m_h265 && extra[0].value != VA_ATTRIB_NOT_SUPPORTED && (extra[0].value & VA_PREDICTION_DIRECTION_BI_NOT_EMPTY);
        if (extra[1].value != VA_ATTRIB_NOT_SUPPORTED) {
            VAConfigAttribValEncHEVCFeatures has;
            has.value = extra[1].value;
            m_features = {has.bits.amp != 0, has.bits.sao != 0, has.bits.temporal_mvp != 0, has.bits.transform_skip != 0, has.bits.cu_qp_delta != 0};
        }
        if (extra[2].value != VA_ATTRIB_NOT_SUPPORTED) {
            VAConfigAttribValEncHEVCBlockSizes has;
            has.value = extra[2].value;
            m_blocks = {int(has.bits.log2_max_coding_tree_block_size_minus3 + 3),
                int(has.bits.log2_min_luma_coding_block_size_minus3 + 3), int(has.bits.log2_min_luma_transform_block_size_minus2 + 2),
                int(has.bits.log2_max_luma_transform_block_size_minus2 + 2), int(has.bits.max_max_transform_hierarchy_depth_inter),
                int(has.bits.max_max_transform_hierarchy_depth_intra)};
        }

        VAConfigAttrib wanted[3] = {{VAConfigAttribRTFormat, VA_RT_FORMAT_YUV420}, {VAConfigAttribRateControl, VA_RC_CBR},
            {VAConfigAttribEncPackedHeaders, wantedHeaders}};
        VASurfaceAttrib nv12{};
        nv12.type = VASurfaceAttribPixelFormat;
        nv12.flags = VA_SURFACE_ATTRIB_SETTABLE;
        nv12.value.type = VAGenericValueTypeInteger;
        nv12.value.value.i = VA_FOURCC_NV12;
        VAImageFormat format{};
        format.fourcc = VA_FOURCC_NV12;
        format.byte_order = VA_LSB_FIRST;
        format.bits_per_pixel = 12;
        return ok(vaCreateConfig(c.display, profiles[m_h265], entry, wanted, 3, &m_config))
            && ok(vaCreateSurfaces(c.display, VA_RT_FORMAT_YUV420, unsigned(m_codedWidth), unsigned(m_codedHeight), m_surfaces, 3, &nv12, 1))
            && ok(vaCreateContext(c.display, m_config, m_codedWidth, m_codedHeight, VA_PROGRESSIVE, m_surfaces, 3, &m_context))
            && ok(vaCreateImage(c.display, &format, m_codedWidth, m_codedHeight, &m_image))
            && ok(vaCreateBuffer(c.display, m_context, VAEncCodedBufferType, unsigned(m_codedWidth * m_codedHeight * 3 / 2), 1, nullptr, &m_coded));
    }

    void setRate(int fps, int bps)
    {
        m_rateChanged = m_rateChanged || fps != m_fps || bps != m_bps;
        m_fps = fps;
        m_bps = bps;
    }

    int encode(const picture_view &in, int *key, const uint8_t **out)
    {
        const VADisplay va = chip().display;
        if (in.width != m_width || in.height != m_height || !upload(in))
            return -1;
        const bool isKey = *key || m_sinceKey < 0;
        m_sinceKey = isKey ? 0 : m_sinceKey + 1;
        m_keyNumber += isKey;

        std::vector<VABufferID> parts;
        bool good = true;
        const auto add = [&](VABufferType type, const void *data, size_t size) {
            VABufferID id;
            good = good && ok(vaCreateBuffer(va, m_context, type, unsigned(size), 1, const_cast<void *>(data), &id));
            if (good)
                parts.push_back(id);
        };
        const auto addHeader = [&](uint32_t type, const Bits &bits) {
            VAEncPackedHeaderParameterBuffer about{};
            about.type = type;
            about.has_emulation_bytes = 1;
            const auto bytes = bits.unit(about.bit_length);
            add(VAEncPackedHeaderParameterBufferType, &about, sizeof about);
            add(VAEncPackedHeaderDataBufferType, bytes.data(), bytes.size());
        };

        if (isKey)
            m_h265 ? addSequence265(add) : addSequence264(add);
        if (isKey || m_rateChanged)
            addRate(add);
        m_rateChanged = false;
        if (isKey) {
            // All of them are one "sequence" header for the chip.
            if (m_h265)
                for (const auto &bits : {video265(), sequence265(), picture265()})
                    addHeader(VAEncPackedHeaderSequence, bits);
            else
                for (const auto &bits : {sequence264(), picture264()})
                    addHeader(VAEncPackedHeaderSequence, bits);
        }
        m_h265 ? addPicture265(add, isKey) : addPicture264(add, isKey);
        addHeader(VAEncPackedHeaderSlice, m_h265 ? slice265(isKey) : slice264(isKey));
        m_h265 ? addSlice265(add, isKey) : addSlice264(add, isKey);

        good = good && ok(vaBeginPicture(va, m_context, m_surfaces[0]));
        if (good) {
            good = ok(vaRenderPicture(va, m_context, parts.data(), int(parts.size())));
            good = ok(vaEndPicture(va, m_context)) && good;
        }
        for (const auto id : parts)
            vaDestroyBuffer(va, id);
        if (!good || !ok(vaSyncSurface(va, m_surfaces[0])))
            return -1;

        m_out.clear();
        VACodedBufferSegment *segment = nullptr;
        if (!ok(vaMapBuffer(va, m_coded, reinterpret_cast<void **>(&segment))))
            return -1;
        bool tooLarge = false;
        for (; segment; segment = static_cast<VACodedBufferSegment *>(segment->next)) {
            tooLarge = tooLarge || (segment->status & VA_CODED_BUF_STATUS_SLICE_OVERFLOW_MASK);
            const auto *bytes = static_cast<const uint8_t *>(segment->buf);
            m_out.insert(m_out.end(), bytes, bytes + segment->size);
        }
        vaUnmapBuffer(va, m_coded);
        if (tooLarge || m_out.empty())
            return -1;
        std::swap(m_surfaces[1], m_surfaces[2]); // this picture is what the next one refers to
        *key = isKey;
        *out = m_out.data();
        return int(m_out.size());
    }

private:
    static bool ok(VAStatus status)
    {
        if (status != VA_STATUS_SUCCESS)
            fprintf(stderr, "Video chip: %s\n", vaErrorStr(status));
        return status == VA_STATUS_SUCCESS;
    }

    bool upload(const picture_view &in)
    {
        const VADisplay va = chip().display;
        uint8_t *to;
        if (!ok(vaMapBuffer(va, m_image.buf, reinterpret_cast<void **>(&to))))
            return false;
        const int yStride = int(m_image.pitches[0]), uvStride = int(m_image.pitches[1]);
        uint8_t *y = to + m_image.offsets[0], *uv = to + m_image.offsets[1];
        // The chip works in blocks of 16; the last row and column are repeated up to there.
        for (int row = 0; row < m_codedHeight; row++) {
            const uint8_t *from = in.y + std::min(row, m_height - 1) * in.y_stride;
            memcpy(y + row * yStride, from, size_t(m_width));
            memset(y + row * yStride + m_width, from[m_width - 1], size_t(m_codedWidth - m_width));
        }
        for (int row = 0; row < m_codedHeight / 2; row++) {
            const int source = std::min(row, m_height / 2 - 1);
            const uint8_t *u = in.u + source * in.u_stride;
            uint8_t *line = uv + row * uvStride;
            if (in.v) {
                const uint8_t *v = in.v + source * in.v_stride;
                for (int x = 0; x < m_width / 2; x++) {
                    line[2 * x] = u[x];
                    line[2 * x + 1] = v[x];
                }
            } else {
                memcpy(line, u, size_t(m_width));
            }
            for (int x = m_width; x < m_codedWidth; x++)
                line[x] = line[x - 2];
        }
        vaUnmapBuffer(va, m_image.buf);
        const auto w = unsigned(m_codedWidth), h = unsigned(m_codedHeight);
        return ok(vaPutImage(va, m_surfaces[0], m_image.image_id, 0, 0, w, h, 0, 0, w, h));
    }

    template<class Add> void addRate(const Add &add)
    {
        const auto misc = [&](VAEncMiscParameterType type, const auto &value) {
            std::vector<uint8_t> bytes(sizeof(VAEncMiscParameterBuffer) + sizeof value);
            reinterpret_cast<VAEncMiscParameterBuffer *>(bytes.data())->type = type;
            memcpy(bytes.data() + offsetof(VAEncMiscParameterBuffer, data), &value, sizeof value);
            add(VAEncMiscParameterBufferType, bytes.data(), bytes.size());
        };
        VAEncMiscParameterRateControl rate{};
        rate.bits_per_second = uint32_t(m_bps);
        rate.target_percentage = 100;
        rate.window_size = 1000;
        rate.rc_flags.bits.disable_bit_stuffing = 1;
        rate.rc_flags.bits.disable_frame_skip = 1;
        misc(VAEncMiscParameterTypeRateControl, rate);
        // A key picture may take as much as two normal ones, so it does not hold up the sound and the next pictures.
        VAEncMiscParameterHRD buffer{};
        buffer.buffer_size = uint32_t(m_bps / 15);
        buffer.initial_buffer_fullness = buffer.buffer_size * 3 / 4;
        misc(VAEncMiscParameterTypeHRD, buffer);
        VAEncMiscParameterFrameRate speed{};
        speed.framerate = uint32_t(m_fps);
        misc(VAEncMiscParameterTypeFrameRate, speed);
    }

    bool larger() const { return m_codedWidth * m_codedHeight > 1280 * 720; }
    bool largest() const { return m_codedWidth * m_codedHeight > 1920 * 1088; }

    // ---- H.264 ----

    int level264() const { return largest() ? 51 : larger() ? 40 : 31; }

    Bits sequence264() const
    {
        Bits b;
        b.u(0x67, 8);
        b.u(66, 8);
        b.u(0xe0, 8); // constrained baseline
        b.u(uint32_t(level264()), 8);
        b.ue(0);
        b.ue(4); // 8 bits of frame number
        b.ue(2); // shown in the order they are sent
        b.ue(1); // one earlier picture
        b.u(0, 1);
        b.ue(uint32_t(m_codedWidth / 16 - 1));
        b.ue(uint32_t(m_codedHeight / 16 - 1));
        b.u(1, 1);
        b.u(1, 1);
        const int right = m_codedWidth - m_width, bottom = m_codedHeight - m_height;
        b.u(right || bottom, 1);
        if (right || bottom) {
            b.ue(0);
            b.ue(uint32_t(right / 2));
            b.ue(0);
            b.ue(uint32_t(bottom / 2));
        }
        // Tells the decoder that it need not wait for later pictures.
        b.u(1, 1);
        b.u(0, 8); // aspect, overscan, colours, chroma position, timing, two kinds of buffering, picture structure
        b.u(1, 1);
        b.u(1, 1);
        b.ue(0);
        b.ue(0);
        b.ue(15);
        b.ue(15);
        b.ue(0); // none shown later than sent
        b.ue(1);
        b.finish();
        return b;
    }

    Bits picture264() const
    {
        Bits b;
        b.u(0x68, 8);
        b.ue(0);
        b.ue(0);
        b.u(0, 2); // simple coding (CAVLC)
        b.ue(0);
        b.ue(0);
        b.ue(0);
        b.u(0, 3);
        b.se(0);
        b.se(0);
        b.se(0);
        b.u(0, 3);
        b.finish();
        return b;
    }

    Bits slice264(bool key) const
    {
        Bits b;
        b.u(key ? 0x65 : 0x41, 8);
        b.ue(0);
        b.ue(key ? 7 : 5);
        b.ue(0);
        b.u(uint32_t(m_sinceKey) & 255, 8);
        if (key) {
            b.ue(m_keyNumber & 1); // two key pictures in a row must differ
            b.u(0, 2);
        } else {
            b.u(0, 3);
        }
        b.se(0);
        return b;
    }

    template<class Add> void addSequence264(const Add &add)
    {
        VAEncSequenceParameterBufferH264 s{};
        s.level_idc = uint8_t(level264());
        s.intra_period = s.intra_idr_period = 1 << 20;
        s.ip_period = 1;
        s.bits_per_second = uint32_t(m_bps);
        s.max_num_ref_frames = 1;
        s.picture_width_in_mbs = uint16_t(m_codedWidth / 16);
        s.picture_height_in_mbs = uint16_t(m_codedHeight / 16);
        s.seq_fields.bits.chroma_format_idc = 1;
        s.seq_fields.bits.frame_mbs_only_flag = 1;
        s.seq_fields.bits.direct_8x8_inference_flag = 1;
        s.seq_fields.bits.log2_max_frame_num_minus4 = 4;
        s.seq_fields.bits.pic_order_cnt_type = 2;
        add(VAEncSequenceParameterBufferType, &s, sizeof s);
    }

    VAPictureH264 picture(VASurfaceID surface, int back) const
    {
        VAPictureH264 p{};
        p.picture_id = surface;
        p.frame_idx = uint32_t(m_sinceKey - back) & 255;
        p.TopFieldOrderCnt = p.BottomFieldOrderCnt = 2 * (m_sinceKey - back);
        p.flags = back ? VA_PICTURE_H264_SHORT_TERM_REFERENCE : 0;
        return p;
    }

    static VAPictureH264 none264()
    {
        VAPictureH264 p{};
        p.picture_id = VA_INVALID_SURFACE;
        p.flags = VA_PICTURE_H264_INVALID;
        return p;
    }

    template<class Add> void addPicture264(const Add &add, bool key)
    {
        VAEncPictureParameterBufferH264 p{};
        p.CurrPic = picture(m_surfaces[1], 0);
        std::fill(std::begin(p.ReferenceFrames), std::end(p.ReferenceFrames), none264());
        if (!key)
            p.ReferenceFrames[0] = picture(m_surfaces[2], 1);
        p.coded_buf = m_coded;
        p.frame_num = uint16_t(m_sinceKey & 255);
        p.pic_init_qp = 26;
        p.pic_fields.bits.idr_pic_flag = key;
        p.pic_fields.bits.reference_pic_flag = 1;
        add(VAEncPictureParameterBufferType, &p, sizeof p);
    }

    template<class Add> void addSlice264(const Add &add, bool key)
    {
        VAEncSliceParameterBufferH264 s{};
        s.num_macroblocks = uint32_t(m_codedWidth * m_codedHeight / 256);
        s.macroblock_info = VA_INVALID_ID;
        s.slice_type = key ? 2 : 0;
        s.idr_pic_id = m_keyNumber & 1;
        std::fill(std::begin(s.RefPicList0), std::end(s.RefPicList0), none264());
        std::fill(std::begin(s.RefPicList1), std::end(s.RefPicList1), none264());
        if (!key)
            s.RefPicList0[0] = picture(m_surfaces[2], 1);
        add(VAEncSliceParameterBufferType, &s, sizeof s);
    }

    // ---- H.265 ----

    int level265() const { return largest() ? 153 : larger() ? 120 : 93; }
    static void unit265(Bits &b, int type) { b.u(uint32_t(type) << 1, 8); b.u(1, 8); }

    void profile265(Bits &b) const
    {
        b.u(1, 8); // main profile
        b.u(0x60000000, 32);
        b.u(0b1011, 4); // progressive, non-packed, frames only
        b.u(0, 32);
        b.u(0, 12);
        b.u(uint32_t(level265()), 8);
    }

    Bits video265() const
    {
        Bits b;
        unit265(b, 32);
        b.u(0, 4);
        b.u(3, 2);
        b.u(0, 9);
        b.u(1, 1);
        b.u(0xffff, 16);
        profile265(b);
        b.u(0, 1);
        b.ue(1);
        b.ue(0);
        b.ue(0);
        b.u(0, 6);
        b.ue(0);
        b.u(0, 2);
        b.finish();
        return b;
    }

    Bits sequence265() const
    {
        Bits b;
        unit265(b, 33);
        b.u(0, 7);
        b.u(1, 1);
        profile265(b);
        b.ue(0);
        b.ue(1);
        b.ue(uint32_t(m_codedWidth));
        b.ue(uint32_t(m_codedHeight));
        const int right = m_codedWidth - m_width, bottom = m_codedHeight - m_height;
        b.u(right || bottom, 1);
        if (right || bottom) {
            b.ue(0);
            b.ue(uint32_t(right / 2));
            b.ue(0);
            b.ue(uint32_t(bottom / 2));
        }
        b.ue(0);
        b.ue(0);
        b.ue(8); // 12 bits of picture number
        b.u(0, 1);
        b.ue(1); // one earlier picture, none shown later than sent
        b.ue(0);
        b.ue(0);
        b.ue(uint32_t(m_blocks.minCoding - 3));
        b.ue(uint32_t(m_blocks.maxTree - m_blocks.minCoding));
        b.ue(uint32_t(m_blocks.minTransform - 2));
        b.ue(uint32_t(m_blocks.maxTransform - m_blocks.minTransform));
        b.ue(uint32_t(m_blocks.depthInter));
        b.ue(uint32_t(m_blocks.depthIntra));
        b.u(0, 1);
        b.u(m_features.amp, 1);
        b.u(m_features.sao, 1);
        b.u(0, 1);
        b.ue(0);
        b.u(0, 1);
        b.u(m_features.temporal, 1);
        b.u(0, 1);
        b.u(0, 1);
        b.u(0, 1);
        b.finish();
        return b;
    }

    Bits picture265() const
    {
        Bits b;
        unit265(b, 34);
        b.ue(0);
        b.ue(0);
        b.u(0, 7);
        b.ue(0);
        b.ue(0);
        b.se(startQp - 26);
        b.u(0, 1);
        b.u(m_features.skip, 1);
        b.u(m_features.qpDelta, 1);
        if (m_features.qpDelta)
            b.ue(uint32_t(m_blocks.maxTree - m_blocks.minCoding));
        b.se(0);
        b.se(0);
        b.u(0, 6);
        b.u(1, 1); // the smoothing filter also works across slices
        b.u(0, 3);
        b.ue(0);
        b.u(0, 2);
        b.finish();
        return b;
    }

    Bits slice265(bool key) const
    {
        Bits b;
        unit265(b, key ? 19 : 1);
        b.u(1, 1);
        if (key)
            b.u(0, 1);
        b.ue(0);
        b.ue(key ? 2 : m_onlyB ? 0 : 1);
        if (!key) {
            b.u(uint32_t(m_sinceKey) & 4095, 12);
            b.u(0, 1);
            b.ue(1);
            b.ue(0);
            b.ue(0);
            b.u(1, 1);
            if (m_features.temporal)
                b.u(1, 1);
        }
        if (m_features.sao)
            b.u(3, 2);
        if (!key) {
            b.u(0, 1);
            if (m_onlyB)
                b.u(0, 1);
            if (m_features.temporal && m_onlyB)
                b.u(1, 1);
            b.ue(0);
        }
        b.se(0);
        b.u(0, 1);
        b.finish();
        return b;
    }

    template<class Add> void addSequence265(const Add &add)
    {
        VAEncSequenceParameterBufferHEVC s{};
        s.general_profile_idc = 1;
        s.general_level_idc = uint8_t(level265());
        s.intra_period = s.intra_idr_period = 1 << 20;
        s.ip_period = 1;
        s.bits_per_second = uint32_t(m_bps);
        s.pic_width_in_luma_samples = uint16_t(m_codedWidth);
        s.pic_height_in_luma_samples = uint16_t(m_codedHeight);
        s.seq_fields.bits.chroma_format_idc = 1;
        s.seq_fields.bits.amp_enabled_flag = m_features.amp;
        s.seq_fields.bits.sample_adaptive_offset_enabled_flag = m_features.sao;
        s.seq_fields.bits.sps_temporal_mvp_enabled_flag = m_features.temporal;
        s.seq_fields.bits.low_delay_seq = 1;
        s.log2_min_luma_coding_block_size_minus3 = uint8_t(m_blocks.minCoding - 3);
        s.log2_diff_max_min_luma_coding_block_size = uint8_t(m_blocks.maxTree - m_blocks.minCoding);
        s.log2_min_transform_block_size_minus2 = uint8_t(m_blocks.minTransform - 2);
        s.log2_diff_max_min_transform_block_size = uint8_t(m_blocks.maxTransform - m_blocks.minTransform);
        s.max_transform_hierarchy_depth_inter = uint8_t(m_blocks.depthInter);
        s.max_transform_hierarchy_depth_intra = uint8_t(m_blocks.depthIntra);
        add(VAEncSequenceParameterBufferType, &s, sizeof s);
    }

    VAPictureHEVC reference265() const
    {
        VAPictureHEVC p{};
        p.picture_id = m_surfaces[2];
        p.pic_order_cnt = m_sinceKey - 1;
        p.flags = VA_PICTURE_HEVC_RPS_ST_CURR_BEFORE;
        return p;
    }

    static VAPictureHEVC none265()
    {
        VAPictureHEVC p{};
        p.picture_id = VA_INVALID_SURFACE;
        p.flags = VA_PICTURE_HEVC_INVALID;
        return p;
    }

    template<class Add> void addPicture265(const Add &add, bool key)
    {
        VAEncPictureParameterBufferHEVC p{};
        p.decoded_curr_pic.picture_id = m_surfaces[1];
        p.decoded_curr_pic.pic_order_cnt = m_sinceKey;
        std::fill(std::begin(p.reference_frames), std::end(p.reference_frames), none265());
        if (!key)
            p.reference_frames[0] = reference265();
        p.coded_buf = m_coded;
        p.collocated_ref_pic_index = key || !m_features.temporal ? 0xff : 0;
        p.pic_init_qp = startQp;
        p.diff_cu_qp_delta_depth = uint8_t(m_features.qpDelta ? m_blocks.maxTree - m_blocks.minCoding : 0);
        p.nal_unit_type = key ? 19 : 1;
        p.pic_fields.bits.idr_pic_flag = key;
        p.pic_fields.bits.coding_type = key ? 1 : m_onlyB ? 3 : 2;
        p.pic_fields.bits.reference_pic_flag = 1;
        p.pic_fields.bits.transform_skip_enabled_flag = m_features.skip;
        p.pic_fields.bits.cu_qp_delta_enabled_flag = m_features.qpDelta;
        p.pic_fields.bits.pps_loop_filter_across_slices_enabled_flag = 1;
        add(VAEncPictureParameterBufferType, &p, sizeof p);
    }

    template<class Add> void addSlice265(const Add &add, bool key)
    {
        VAEncSliceParameterBufferHEVC s{};
        const int tree = 1 << m_blocks.maxTree;
        s.num_ctu_in_slice = uint32_t(((m_codedWidth + tree - 1) / tree) * ((m_codedHeight + tree - 1) / tree));
        s.slice_type = key ? 2 : m_onlyB ? 0 : 1;
        std::fill(std::begin(s.ref_pic_list0), std::end(s.ref_pic_list0), none265());
        std::fill(std::begin(s.ref_pic_list1), std::end(s.ref_pic_list1), none265());
        if (!key) {
            s.ref_pic_list0[0] = reference265();
            if (m_onlyB)
                s.ref_pic_list1[0] = reference265();
        }
        s.max_num_merge_cand = 5;
        s.slice_fields.bits.last_slice_of_pic_flag = 1;
        s.slice_fields.bits.slice_temporal_mvp_enabled_flag = !key && m_features.temporal;
        s.slice_fields.bits.slice_sao_luma_flag = m_features.sao;
        s.slice_fields.bits.slice_sao_chroma_flag = m_features.sao;
        s.slice_fields.bits.collocated_from_l0_flag = 1;
        add(VAEncSliceParameterBufferType, &s, sizeof s);
    }

    static constexpr int startQp = 30;
    struct Features { bool amp = true, sao = false, temporal = false, skip = false, qpDelta = true; };
    struct Blocks { int maxTree = 5, minCoding = 3, minTransform = 2, maxTransform = 5, depthInter = 3, depthIntra = 2; };

    const bool m_h265;
    const int m_width, m_height, m_codedWidth, m_codedHeight;
    int m_fps, m_bps;
    bool m_rateChanged = false;
    bool m_onlyB = false;
    Features m_features;
    Blocks m_blocks;
    int m_sinceKey = -1; // pictures since the last key picture
    unsigned m_keyNumber = 0;
    VAConfigID m_config = VA_INVALID_ID;
    VAContextID m_context = VA_INVALID_ID;
    VASurfaceID m_surfaces[3] = {VA_INVALID_ID, VA_INVALID_ID, VA_INVALID_ID}; // new picture, as the decoder will see it, and the one before
    VAImage m_image = [] { VAImage none{}; none.image_id = VA_INVALID_ID; return none; }();
    VABufferID m_coded = VA_INVALID_ID;
    std::vector<uint8_t> m_out;
};
}

int chipCanEncode(int h265) { return chip().can[h265 != 0]; }
const char *chipDevice() { return chip().display ? chip().device.c_str() : nullptr; }

void *chipEncoderOpen(int h265, int width, int height, int fps, int bitsPerSecond)
{
    auto encoder = std::make_unique<Encoder>(h265 != 0, width, height, fps, bitsPerSecond);
    return encoder->open() ? encoder.release() : nullptr;
}

void chipEncoderRate(void *encoder, int fps, int bitsPerSecond) { static_cast<Encoder *>(encoder)->setRate(fps, bitsPerSecond); }
int chipEncoderEncode(void *encoder, const picture_view *in, int *key, const uint8_t **out) { return static_cast<Encoder *>(encoder)->encode(*in, key, out); }
void chipEncoderClose(void *encoder) { delete static_cast<Encoder *>(encoder); }
